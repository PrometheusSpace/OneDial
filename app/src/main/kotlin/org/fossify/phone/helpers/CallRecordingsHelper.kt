package org.fossify.phone.helpers

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

data class CallRecordingItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val dateModifiedSec: Long,
    val durationMs: Long
) {
    fun formattedDate(): String {
        return SimpleDateFormat("dd MMM hh:mm a", Locale.getDefault()).format(Date(dateModifiedSec * 1000L))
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

    @Volatile
    private var cachedRecordings: List<CallRecordingItem> = emptyList()

    @Volatile
    private var lastLoadedMs: Long = 0L

    private val ONEPLUS_NAME_TIMESTAMP_REGEX = Regex(".*-(\\d{10,14})$")
    private const val CACHE_TTL_MS = 15_000L

    fun hasAudioPermission(context: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun getCachedRecordings(context: Context, forceRefresh: Boolean = false): List<CallRecordingItem> {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedRecordings.isNotEmpty() && (now - lastLoadedMs) < CACHE_TTL_MS) {
            return cachedRecordings
        }
        if (!hasAudioPermission(context)) {
            return emptyList()
        }
        val loaded = loadCallRecordings(context)
        cachedRecordings = loaded
        lastLoadedMs = now
        return loaded
    }

    fun loadCallRecordings(context: Context): List<CallRecordingItem> {
        val results = mutableListOf<CallRecordingItem>()
        val seenKeys = HashSet<String>()
        fun scanUri(contentUri: Uri, isFilesTable: Boolean) {
            val projection = mutableListOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATE_MODIFIED
            ).apply {
                if (!isFilesTable) {
                    add(MediaStore.Audio.Media.DURATION)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.MediaColumns.RELATIVE_PATH)
                } else {
                    @Suppress("DEPRECATION")
                    add(MediaStore.MediaColumns.DATA)
                }
            }.toTypedArray()

            val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
            val audioExts = setOf("mp3", "m4a", "amr", "aac", "ogg", "wav", "3gp", "opus", "awb")
            try {
                context.contentResolver.query(contentUri, projection, null, null, sortOrder)?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val durCol = if (!isFilesTable) cursor.getColumnIndex(MediaStore.Audio.Media.DURATION) else -1
                    val pathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    } else {
                        @Suppress("DEPRECATION")
                        cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    }

                    while (cursor.moveToNext() && results.size < 2500) {
                        val rawName = cursor.getString(nameCol).orEmpty()
                        if (rawName.isBlank()) continue
                        val ext = rawName.substringAfterLast('.', "").lowercase(Locale.US)
                        if (isFilesTable && ext !in audioExts) continue

                        val path = if (pathCol >= 0) cursor.getString(pathCol).orEmpty().lowercase(Locale.US) else ""
                        val cleanName = rawName.substringBeforeLast('.').ifEmpty { rawName }
                        val lowerName = cleanName.lowercase(Locale.US)

                        val isCallRecording = path.contains("call") ||
                            path.contains("record") ||
                            path.contains("phonerecord") ||
                            path.contains("soundrecorder") ||
                            lowerName.contains("call") ||
                            lowerName.contains("record") ||
                            ONEPLUS_NAME_TIMESTAMP_REGEX.matches(cleanName)
                        if (!isCallRecording) continue

                        val dateSec = cursor.getLong(dateCol)
                        val dedupKey = "${lowerName}_$dateSec"
                        if (!seenKeys.add(dedupKey)) continue

                        val id = cursor.getLong(idCol)
                        val uri = ContentUris.withAppendedId(contentUri, id)
                        val durMs = if (durCol >= 0) cursor.getLong(durCol) else 0L
                        results.add(
                            CallRecordingItem(
                                id = id,
                                uri = uri,
                                displayName = cleanName,
                                dateModifiedSec = dateSec,
                                durationMs = durMs
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        scanUri(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, isFilesTable = false)
        scanUri(MediaStore.Files.getContentUri("external"), isFilesTable = true)
        return results.sortedByDescending { it.dateModifiedSec }
    }

    /**
     * Fast in-memory lookup for Call Log rows (zero disk I/O on UI thread).
     */
    fun findCachedRecordingForCall(
        phoneNumber: String,
        contactName: String,
        callStartTsMs: Long,
        callDurationSec: Int = 0
    ): CallRecordingItem? {
        val all = cachedRecordings
        if (all.isEmpty()) return null
        return matchRecordingInList(all, phoneNumber, contactName, callStartTsMs / 1000L, callDurationSec)
    }

    fun findRecordingForCall(
        context: Context,
        phoneNumber: String,
        contactName: String,
        callStartTsSec: Long,
        callDurationSec: Int = 0
    ): CallRecordingItem? {
        val all = getCachedRecordings(context, forceRefresh = true)
        if (all.isEmpty()) return null
        return matchRecordingInList(all, phoneNumber, contactName, callStartTsSec, callDurationSec)
    }

    private fun matchRecordingInList(
        all: List<CallRecordingItem>,
        phoneNumber: String,
        contactName: String,
        callStartTsSec: Long,
        callDurationSec: Int
    ): CallRecordingItem? {
        if (callDurationSec <= 0) return null
        val targetDigits = phoneNumber.filter { it.isDigit() }.let { if (it.length >= 10) it.takeLast(10) else it }
        val cleanName = contactName.trim().lowercase(Locale.US)
        val callEndTsSec = callStartTsSec + callDurationSec.toLong()

        fun isTimeNearCall(recSec: Long): Boolean {
            // Recording file is finalized near call end (allow 30s before start up to 4 min after end)
            return recSec >= (callStartTsSec - 30L) && recSec <= (callEndTsSec + 240L)
        }

        fun distanceToCall(recSec: Long): Long {
            return minOf(abs(recSec - callEndTsSec), abs(recSec - callStartTsSec))
        }

        val matchedByCaller = all.filter { item ->
            val lower = item.displayName.lowercase(Locale.US)
            val itemDigits = item.displayName.filter { it.isDigit() }
            (targetDigits.length >= 7 && itemDigits.contains(targetDigits)) ||
                (cleanName.length >= 3 && lower.contains(cleanName))
        }

        // 1. Best: caller matches AND timestamp falls inside/near this specific call
        val exactMatch = matchedByCaller
            .filter { isTimeNearCall(it.dateModifiedSec) }
            .minByOrNull { distanceToCall(it.dateModifiedSec) }
        if (exactMatch != null) return exactMatch

        // 2. Fallback: timestamp falls right on this call end (±90s) even if contact was renamed
        return all
            .filter { abs(it.dateModifiedSec - callEndTsSec) <= 90L || abs(it.dateModifiedSec - callStartTsSec) <= 90L }
            .minByOrNull { distanceToCall(it.dateModifiedSec) }
    }

    fun findAllRecordingsForCaller(
        context: Context,
        phoneNumber: String,
        contactName: String,
        extraNumbers: List<String> = emptyList(),
        callWindowsSec: List<Triple<Long, Long, Int>> = emptyList()
    ): List<CallRecordingItem> {
        val all = getCachedRecordings(context, forceRefresh = true)
        if (all.isEmpty()) return emptyList()
        val digitTargets = (listOf(phoneNumber) + extraNumbers)
            .map { it.filter { c -> c.isDigit() } }
            .map { if (it.length >= 10) it.takeLast(10) else it }
            .filter { it.length >= 7 }
            .distinct()
        val cleanName = contactName.trim().lowercase(Locale.US)
        return all.filter { item ->
            val lower = item.displayName.lowercase(Locale.US)
            val itemDigits = item.displayName.filter { it.isDigit() }
            val byDigits = digitTargets.any { itemDigits.contains(it) }
            val byName = cleanName.length >= 3 && lower.contains(cleanName)
            val recDurSec = (item.durationMs / 1000L).toInt()
            val byExactCallWindow = callWindowsSec.any { (_, endSec, callDurSec) ->
                val timeMatch = item.dateModifiedSec in (endSec - 15L)..(endSec + 35L)
                val durMatch = recDurSec <= 0 || abs(recDurSec - callDurSec) <= 20
                timeMatch && durMatch
            }
            byDigits || byName || byExactCallWindow
        }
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
