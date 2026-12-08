package org.fossify.phone.helpers

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CallRecorderHelper {
    private var mediaRecorder: MediaRecorder? = null
    private var outputPfd: ParcelFileDescriptor? = null
    private var outputUri: Uri? = null
    private var appContext: Context? = null
    private var startTimeMs: Long = 0L

    var isRecording: Boolean = false
        private set

    fun getRecordingDurationSeconds(): Int {
        if (!isRecording || startTimeMs == 0L) return 0
        return ((System.currentTimeMillis() - startTimeMs) / 1000L).toInt().coerceAtLeast(0)
    }

    fun startRecording(context: Context, callerLabel: String): Boolean {
        if (isRecording) return true
        val ctx = context.applicationContext
        appContext = ctx

        val sanitizedCaller = callerLabel
            .replace(Regex("[^a-zA-Z0-9_+\\- ]"), "")
            .trim()
            .replace(Regex("\\s+"), "_")
            .take(32)
            .ifEmpty { "Call" }
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "${sanitizedCaller}_$timestamp.m4a"

        val audioSources = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC
        )

        for (source in audioSources) {
            if (tryStartWithSource(ctx, fileName, source)) {
                isRecording = true
                startTimeMs = System.currentTimeMillis()
                return true
            }
        }
        return false
    }

    private fun tryStartWithSource(context: Context, fileName: String, audioSource: Int): Boolean {
        cleanupFailedStart()
        return try {
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.setAudioSource(audioSource)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioSamplingRate(44100)
            recorder.setAudioEncodingBitRate(128000)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val baseDir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Environment.DIRECTORY_RECORDINGS
                } else {
                    Environment.DIRECTORY_MUSIC
                }
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "$baseDir/OneDial")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                val pfd = context.contentResolver.openFileDescriptor(uri, "w") ?: return false
                outputUri = uri
                outputPfd = pfd
                recorder.setOutputFile(pfd.fileDescriptor)
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "OneDial")
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                val outFile = File(dir, fileName)
                recorder.setOutputFile(outFile.absolutePath)
            }

            recorder.prepare()
            recorder.start()
            mediaRecorder = recorder
            true
        } catch (_: Exception) {
            cleanupFailedStart()
            false
        }
    }

    fun stopRecording(): Boolean {
        if (!isRecording) return false
        isRecording = false
        startTimeMs = 0L

        var saved = false
        try {
            mediaRecorder?.stop()
            saved = true
        } catch (_: Exception) {
            saved = false
        } finally {
            try {
                mediaRecorder?.reset()
                mediaRecorder?.release()
            } catch (_: Exception) {
            }
            mediaRecorder = null

            try {
                outputPfd?.close()
            } catch (_: Exception) {
            }
            outputPfd = null

            val uri = outputUri
            val ctx = appContext
            if (uri != null && ctx != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    if (saved) {
                        val values = ContentValues().apply {
                            put(MediaStore.Audio.Media.IS_PENDING, 0)
                        }
                        ctx.contentResolver.update(uri, values, null, null)
                    } else {
                        ctx.contentResolver.delete(uri, null, null)
                    }
                } catch (_: Exception) {
                }
            }
            outputUri = null
        }
        return saved
    }

    private fun cleanupFailedStart() {
        try {
            mediaRecorder?.reset()
            mediaRecorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null

        try {
            outputPfd?.close()
        } catch (_: Exception) {
        }
        outputPfd = null

        val uri = outputUri
        val ctx = appContext
        if (uri != null && ctx != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ctx.contentResolver.delete(uri, null, null)
            } catch (_: Exception) {
            }
        }
        outputUri = null
    }
}
