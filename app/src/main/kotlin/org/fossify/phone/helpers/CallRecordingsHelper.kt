package org.fossify.phone.helpers

import android.content.ContentUris
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CallRecordingItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val dateModifiedSec: Long,
    val durationMs: Long
) {
    fun formattedDate(): String {
        return SimpleDateFormat("dd MMM, hh:mm a", Locale.getDefault()).format(Date(dateModifiedSec * 1000L))
    }

    fun formattedDuration(): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}

object CallRecordingsHelper {
    private var mediaPlayer: MediaPlayer? = null
    var playingUri: Uri? = null
        private set

    fun loadCallRecordings(context: Context): List<CallRecordingItem> {
        val results = mutableListOf<CallRecordingItem>()
        val projection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.DURATION
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Audio.Media.DATA)
            }
        }.toTypedArray()

        val sortOrder = "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
        try {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                }

                while (cursor.moveToNext() && results.size < 200) {
                    val path = if (pathCol >= 0) cursor.getString(pathCol).orEmpty().lowercase(Locale.US) else ""
                    val rawName = cursor.getString(nameCol).orEmpty()
                    val lowerName = rawName.lowercase(Locale.US)
                    val isCallRecording = path.contains("call") ||
                        path.contains("record") ||
                        lowerName.contains("call") ||
                        lowerName.contains("record")
                    if (!isCallRecording) continue

                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val cleanName = rawName.substringBeforeLast('.')
                    results.add(
                        CallRecordingItem(
                            id = id,
                            uri = uri,
                            displayName = cleanName.ifEmpty { rawName },
                            dateModifiedSec = cursor.getLong(dateCol),
                            durationMs = cursor.getLong(durCol)
                        )
                    )
                }
            }
        } catch (_: Exception) {
        }
        return results
    }

    fun findRecordingForCall(
        context: Context,
        phoneNumber: String,
        contactName: String,
        callStartTsSec: Long
    ): CallRecordingItem? {
        val all = loadCallRecordings(context)
        if (all.isEmpty()) return null
        val targetDigits = phoneNumber.filter { it.isDigit() }.let { if (it.length >= 10) it.takeLast(10) else it }
        val cleanName = contactName.trim().lowercase(Locale.US)

        // 1. Prefer recording matching caller name or digits AND close to call timestamp (±20 min)
        val matchedByCaller = all.filter { item ->
            val lower = item.displayName.lowercase(Locale.US)
            val itemDigits = item.displayName.filter { it.isDigit() }
            (targetDigits.length >= 7 && itemDigits.contains(targetDigits)) ||
                (cleanName.length >= 2 && lower.contains(cleanName))
        }

        if (matchedByCaller.isNotEmpty()) {
            return matchedByCaller.minByOrNull { kotlin.math.abs(it.dateModifiedSec - callStartTsSec) }
        }

        // 2. Fallback: recording saved within 3 minutes of the call timestamp
        return all.firstOrNull { kotlin.math.abs(it.dateModifiedSec - callStartTsSec) <= 180L }
    }

    fun isPlaying(): Boolean = try {
        mediaPlayer?.isPlaying == true
    } catch (_: Exception) {
        false
    }

    fun currentPositionMs(): Int = try {
        mediaPlayer?.currentPosition ?: 0
    } catch (_: Exception) {
        0
    }

    fun durationMs(): Int = try {
        mediaPlayer?.duration ?: 0
    } catch (_: Exception) {
        0
    }

    fun seekTo(ms: Int) {
        try {
            mediaPlayer?.seekTo(ms)
        } catch (_: Exception) {
        }
    }

    fun togglePauseResume(onStateChanged: () -> Unit) {
        val player = mediaPlayer ?: return
        try {
            if (player.isPlaying) {
                player.pause()
            } else {
                player.start()
            }
        } catch (_: Exception) {
        }
        onStateChanged()
    }

    fun formatMs(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }

    fun findAllRecordingsForCaller(
        context: Context,
        phoneNumber: String,
        contactName: String
    ): List<CallRecordingItem> {
        val all = loadCallRecordings(context)
        if (all.isEmpty()) return emptyList()
        val targetDigits = phoneNumber.filter { it.isDigit() }.let { if (it.length >= 10) it.takeLast(10) else it }
        val cleanName = contactName.trim().lowercase(Locale.US)
        return all.filter { item ->
            val lower = item.displayName.lowercase(Locale.US)
            val itemDigits = item.displayName.filter { it.isDigit() }
            (targetDigits.length >= 7 && itemDigits.contains(targetDigits)) ||
                (cleanName.length >= 2 && lower.contains(cleanName))
        }
    }

    fun togglePlayback(context: Context, uri: Uri, onStateChanged: () -> Unit) {
        if (playingUri == uri && mediaPlayer?.isPlaying == true) {
            stopPlayback()
            onStateChanged()
            return
        }

        stopPlayback()
        try {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(context.applicationContext, uri)
                setOnCompletionListener {
                    stopPlayback()
                    onStateChanged()
                }
                prepare()
                start()
            }
            mediaPlayer = player
            playingUri = uri
        } catch (_: Exception) {
            stopPlayback()
        }
        onStateChanged()
    }

    fun stopPlayback() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
        playingUri = null
    }
}
