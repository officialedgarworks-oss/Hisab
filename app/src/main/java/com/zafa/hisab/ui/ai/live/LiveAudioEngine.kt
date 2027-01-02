package com.zafa.hisab.ui.ai.live

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Low-latency full-duplex PCM audio engine for Hisab AI Live Voice.
 * - Captures 16 kHz mono 16-bit PCM with hardware echo cancellation & noise suppression when available.
 * - Plays 24 kHz mono 16-bit PCM streamed directly from Gemini Live API.
 * - Never writes microphone audio to disk or persistent storage.
 * - Releases all hardware audio resources immediately on stop/release.
 */
class LiveAudioEngine(
    context: Context,
    private val onMicChunk: (pcm16k: ByteArray, length: Int, rmsNormalized: Float) -> Unit,
    private val onOutputRms: (Float) -> Unit,
    private val onAudioError: (String) -> Unit,
) {
    private val tag = "LiveAudioEngine"
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val recording = AtomicBoolean(false)
    private val micMuted = AtomicBoolean(false)
    private val speakerMuted = AtomicBoolean(false)
    private val released = AtomicBoolean(false)

    private var audioRecord: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var recordThread: Thread? = null

    private val playbackLock = Any()
    private var audioTrack: AudioTrack? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var priorAudioMode: Int? = null

    private fun requestAudioFocus() {
        val mgr = audioManager ?: return
        if (priorAudioMode == null) {
            priorAudioMode = runCatching { mgr.mode }.getOrNull()
        }
        runCatching { mgr.mode = AudioManager.MODE_IN_COMMUNICATION }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener { /* handled by user mute/stop */ }
                .build()
            audioFocusRequest = req
            runCatching { mgr.requestAudioFocus(req) }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                mgr.requestAudioFocus(
                    null,
                    AudioManager.STREAM_VOICE_CALL,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE,
                )
            }
        }
    }

    private fun abandonAudioFocus() {
        val mgr = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { req ->
                runCatching { mgr.abandonAudioFocusRequest(req) }
            }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            runCatching { mgr.abandonAudioFocus(null) }
        }
        priorAudioMode?.let { mode ->
            runCatching { mgr.mode = mode }
            priorAudioMode = null
        }
    }

    @SuppressLint("MissingPermission")
    fun startRecording(): Boolean {
        if (released.get() || recording.get()) return recording.get()
        requestAudioFocus()
        val minBuf = AudioRecord.getMinBufferSize(
            GeminiLiveProtocol.INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            onAudioError("Microphone audio format is not supported on this device.")
            return false
        }
        val chunkBytes = 3200 // 100ms at 16kHz, 16-bit mono
        val bufferSize = maxOf(minBuf * 2, chunkBytes * 2)
        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                GeminiLiveProtocol.INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        }.getOrElse {
            Log.w(tag, "AudioRecord creation failed", it)
            onAudioError("Could not start microphone capture.")
            return false
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { recorder.release() }
            onAudioError("Microphone failed to initialize.")
            return false
        }
        // Enable hardware echo cancellation & noise suppression when supported by the device.
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply {
                    enabled = true
                }
            }
        }
        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply {
                    enabled = true
                }
            }
        }

        val started = runCatching {
            recorder.startRecording()
            true
        }.getOrElse {
            Log.w(tag, "startRecording failed", it)
            runCatching { recorder.release() }
            onAudioError("Could not begin microphone recording.")
            return false
        }
        if (!started) return false

        audioRecord = recorder
        recording.set(true)
        recordThread = thread(name = "hisab_live_mic", isDaemon = true) {
            val buf = ByteArray(chunkBytes)
            while (recording.get() && !released.get()) {
                val read = runCatching { recorder.read(buf, 0, buf.size) }.getOrDefault(-1)
                if (read > 0) {
                    if (micMuted.get()) {
                        onMicChunk(buf, 0, 0f)
                    } else {
                        val rms = GeminiLiveProtocol.computePcm16RmsNormalized(buf, read)
                        onMicChunk(buf, read, rms)
                    }
                } else if (read == AudioRecord.ERROR_INVALID_OPERATION || read == AudioRecord.ERROR_BAD_VALUE) {
                    Log.w(tag, "AudioRecord read error=$read")
                    if (recording.get() && !released.get()) {
                        onAudioError("Microphone stream interrupted.")
                    }
                    break
                }
            }
        }
        return true
    }

    fun setMicMuted(muted: Boolean) {
        micMuted.set(muted)
    }

    fun setSpeakerMuted(muted: Boolean) {
        speakerMuted.set(muted)
        if (muted) interruptPlayback()
    }

    private fun ensurePlaybackTrackLocked(): AudioTrack? {
        if (released.get()) return null
        audioTrack?.let { if (it.state == AudioTrack.STATE_INITIALIZED) return it }
        val minBuf = AudioTrack.getMinBufferSize(
            GeminiLiveProtocol.OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return null
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(GeminiLiveProtocol.OUTPUT_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf * 2, 16_384))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrElse {
            Log.w(tag, "AudioTrack creation failed", it)
            return null
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            return null
        }
        runCatching { track.play() }
        audioTrack = track
        return track
    }

    fun playPcm24k(pcmBytes: ByteArray) {
        if (released.get() || speakerMuted.get() || pcmBytes.isEmpty()) return
        val rms = GeminiLiveProtocol.computePcm16RmsNormalized(pcmBytes, pcmBytes.size)
        onOutputRms(rms)
        synchronized(playbackLock) {
            val track = ensurePlaybackTrackLocked() ?: return
            runCatching {
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                    track.play()
                }
                track.write(pcmBytes, 0, pcmBytes.size)
            }.onFailure {
                Log.w(tag, "AudioTrack write failed", it)
            }
        }
    }

    /**
     * Immediately drops queued AI audio so user barge-in / interruption feels instantaneous.
     */
    fun interruptPlayback() {
        onOutputRms(0f)
        synchronized(playbackLock) {
            audioTrack?.let { track ->
                runCatching {
                    track.pause()
                    track.flush()
                    if (!released.get() && !speakerMuted.get()) {
                        track.play()
                    }
                }
            }
        }
    }

    fun stopRecording() {
        recording.set(false)
        val t = recordThread
        recordThread = null
        val rec = audioRecord
        audioRecord = null
        runCatching { rec?.stop() }
        runCatching { t?.join(250L) }
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { rec?.release() }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        stopRecording()
        synchronized(playbackLock) {
            audioTrack?.let { track ->
                runCatching {
                    track.pause()
                    track.flush()
                    track.stop()
                    track.release()
                }
            }
            audioTrack = null
        }
        abandonAudioFocus()
    }
}
