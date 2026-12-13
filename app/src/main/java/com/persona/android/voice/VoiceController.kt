package com.persona.android.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private const val VOICE_TAG = "PersonaVoice"

/**
 * Handles native Android microphone capture (M4A/AAC, accepted by ElevenLabs Scribe STT as audio/mp4)
 * and authenticated streaming TTS playback via Media3 ExoPlayer + Persona's OkHttp CookieJar.
 */
class VoiceController(
    context: Context,
    private val httpClient: OkHttpClient
) {
    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recorderLock = Any()
    private val released = AtomicBoolean(false)
    private val playbackGen = AtomicLong(0L)

    @Volatile
    private var recorder: MediaRecorder? = null
    @Volatile
    private var recordingFile: File? = null
    private var player: ExoPlayer? = null
    private var playbackTempFile: File? = null

    init {
        // Sweep any orphaned temp files left behind by a prior process crash
        cleanupStaleCacheFiles()
    }

    val isRecording: Boolean
        get() = synchronized(recorderLock) { recorder != null }

    fun startRecording(): Result<Unit> = runCatching {
        if (released.get()) error("VoiceController already released")
        // Always interrupt any active TTS playback before opening the mic so speech never bleeds into STT
        stopPlayback()
        synchronized(recorderLock) {
            stopRecordingInternal(deleteFile = true)
            val outFile = File(appContext.cacheDir, "persona_voice_${System.currentTimeMillis()}.m4a")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(appContext)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            try {
                mr.setAudioSource(MediaRecorder.AudioSource.MIC)
                mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                mr.setAudioEncodingBitRate(96_000)
                mr.setAudioSamplingRate(44_100)
                mr.setOutputFile(outFile.absolutePath)
                mr.prepare()
                mr.start()
                recorder = mr
                recordingFile = outFile
            } catch (t: Throwable) {
                runCatching { mr.reset() }
                runCatching { mr.release() }
                runCatching { outFile.delete() }
                recorder = null
                recordingFile = null
                throw t
            }
        }
    }

    /**
     * Stops recording and returns Pair(base64Audio, mimeType).
     * Always releases MediaRecorder and deletes the temp file even on failure (e.g. very short tap).
     */
    fun stopRecording(): Result<Pair<String, String>> = runCatching {
        val file: File
        synchronized(recorderLock) {
            val mr = recorder ?: error("Not recording")
            file = recordingFile ?: error("Missing recording file")
            recorder = null
            recordingFile = null
            try {
                mr.stop()
            } catch (t: Throwable) {
                runCatching { file.delete() }
                throw IllegalStateException("Recording too short or interrupted", t)
            } finally {
                runCatching { mr.reset() }
                runCatching { mr.release() }
            }
        }
        try {
            val bytes = file.readBytes()
            if (bytes.isEmpty()) error("Empty audio recording")
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            b64 to "audio/mp4"
        } finally {
            runCatching { file.delete() }
        }
    }

    fun cancelRecording() {
        synchronized(recorderLock) {
            stopRecordingInternal(deleteFile = true)
        }
    }

    private fun stopRecordingInternal(deleteFile: Boolean) {
        val mr = recorder
        val file = recordingFile
        recorder = null
        if (deleteFile) recordingFile = null
        if (mr != null) {
            runCatching { mr.stop() }
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }
        if (deleteFile && file != null) {
            runCatching { file.delete() }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun playStreamUrl(absoluteUrl: String) {
        if (released.get() || absoluteUrl.isBlank()) return
        val gen = playbackGen.incrementAndGet()
        runOnMain {
            if (released.get() || playbackGen.get() != gen) return@runOnMain
            stopPlaybackInternal()
            runCatching {
                val dataSourceFactory = OkHttpDataSource.Factory(httpClient)
                val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
                val exo = ExoPlayer.Builder(appContext)
                    .setMediaSourceFactory(mediaSourceFactory)
                    .setAudioAttributes(speechAudioAttributes(), /* handleAudioFocus = */ true)
                    .setHandleAudioBecomingNoisy(true)
                    .build()
                attachAutoReleaseListener(exo, null)
                exo.setMediaItem(MediaItem.fromUri(absoluteUrl))
                exo.prepare()
                exo.playWhenReady = true
                player = exo
            }.onFailure { err ->
                Log.w(VOICE_TAG, "playStreamUrl failed: ${err.message}")
            }
        }
    }

    fun playBase64Audio(base64Data: String, mimeType: String = "audio/mpeg") {
        if (released.get() || base64Data.isBlank()) return
        val bytes = runCatching { Base64.decode(base64Data, Base64.DEFAULT) }.getOrNull() ?: return
        if (bytes.isEmpty()) return
        val ext = when {
            mimeType.contains("wav", ignoreCase = true) -> "wav"
            mimeType.contains("ogg", ignoreCase = true) || mimeType.contains("opus", ignoreCase = true) -> "ogg"
            mimeType.contains("mp4", ignoreCase = true) || mimeType.contains("m4a", ignoreCase = true) -> "m4a"
            else -> "mp3"
        }
        val tmp = runCatching {
            File(appContext.cacheDir, "persona_tts_${System.currentTimeMillis()}.$ext").also {
                it.writeBytes(bytes)
            }
        }.getOrNull() ?: return

        val gen = playbackGen.incrementAndGet()
        runOnMain {
            // If release() or another play/stop arrived while this post was queued, clean up tmp immediately
            if (released.get() || playbackGen.get() != gen) {
                runCatching { tmp.delete() }
                return@runOnMain
            }
            stopPlaybackInternal()
            runCatching {
                val exo = ExoPlayer.Builder(appContext)
                    .setAudioAttributes(speechAudioAttributes(), /* handleAudioFocus = */ true)
                    .setHandleAudioBecomingNoisy(true)
                    .build()
                playbackTempFile = tmp
                attachAutoReleaseListener(exo, tmp)
                exo.setMediaItem(MediaItem.fromUri(tmp.toURI().toString()))
                exo.prepare()
                exo.playWhenReady = true
                player = exo
            }.onFailure { err ->
                Log.w(VOICE_TAG, "playBase64Audio failed: ${err.message}")
                runCatching { tmp.delete() }
                if (playbackTempFile == tmp) playbackTempFile = null
            }
        }
    }

    fun stopPlayback() {
        playbackGen.incrementAndGet()
        runOnMain { stopPlaybackInternal() }
    }

    fun release() {
        released.set(true)
        playbackGen.incrementAndGet()
        cancelRecording()
        runOnMain { stopPlaybackInternal() }
    }

    private fun speechAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()

    private fun attachAutoReleaseListener(exo: ExoPlayer, tempFile: File?) {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    if (player === exo) {
                        stopPlaybackInternal()
                    } else {
                        runCatching { exo.release() }
                        runCatching { tempFile?.delete() }
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(VOICE_TAG, "ExoPlayer error (${error.errorCodeName}): ${error.message}")
                if (player === exo) {
                    stopPlaybackInternal()
                } else {
                    runCatching { exo.release() }
                    runCatching { tempFile?.delete() }
                }
            }
        })
    }

    private fun stopPlaybackInternal() {
        val current = player
        val tmp = playbackTempFile
        player = null
        playbackTempFile = null
        if (current != null) {
            runCatching { current.stop() }
            runCatching { current.release() }
        }
        if (tmp != null) {
            runCatching { tmp.delete() }
        }
    }

    private fun cleanupStaleCacheFiles() {
        runCatching {
            val cutoff = System.currentTimeMillis() - 60L * 60L * 1000L // >1h old
            appContext.cacheDir.listFiles()?.forEach { f ->
                if ((f.name.startsWith("persona_voice_") || f.name.startsWith("persona_tts_")) &&
                    f.lastModified() < cutoff
                ) {
                    runCatching { f.delete() }
                }
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
