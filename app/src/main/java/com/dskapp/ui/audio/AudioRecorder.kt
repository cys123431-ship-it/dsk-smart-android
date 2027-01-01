package com.dskapp.ui.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class RecorderState(
    val isRecording: Boolean = false,
    val isPaused: Boolean = false,
    val elapsedMs: Long = 0L,
    val level: Float = 0f,
)

data class RecordedAudio(val file: File, val name: String)

/** Owns one microphone recording. All recorder calls stay on the main dispatcher. */
class AudioRecorder(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(RecorderState())
    val state = _state.asStateFlow()

    private var recorder: MediaRecorder? = null
    private var output: File? = null
    private var outputName = ""
    private var startedAt = 0L
    private var accumulatedMs = 0L

    fun start() {
        check(recorder == null) { "이미 녹음하고 있습니다." }
        val file = File(appContext.cacheDir, "recording-${UUID.randomUUID()}.m4a")
        @Suppress("DEPRECATION")
        val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(appContext) else MediaRecorder()
        try {
            mediaRecorder.prepareFor(file)
        } catch (e: Exception) {
            runCatching { mediaRecorder.release() }
            file.delete()
            throw e
        }
        recorder = mediaRecorder
        output = file
        outputName = "녹음 ${SimpleDateFormat("MM-dd HHmm", Locale.KOREA).format(Date())}.m4a"
        startedAt = SystemClock.elapsedRealtime()
        accumulatedMs = 0L
        _state.value = RecorderState(isRecording = true)
        scope.launch {
            while (isActive && recorder === mediaRecorder) {
                delay(100)
                val current = _state.value
                if (!current.isPaused) {
                    val amplitude = runCatching { mediaRecorder.maxAmplitude }.getOrDefault(0)
                    _state.update {
                        it.copy(
                            elapsedMs = elapsed(),
                            level = (amplitude / 32_767f).coerceIn(0f, 1f),
                        )
                    }
                }
            }
        }
    }

    private fun MediaRecorder.prepareFor(file: File) {
        setAudioSource(MediaRecorder.AudioSource.MIC)
        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        setAudioChannels(1)
        setAudioSamplingRate(44_100)
        setAudioEncodingBitRate(96_000)
        setOutputFile(file)
        prepare()
        start()
    }

    fun pause() {
        val current = recorder ?: return
        if (_state.value.isPaused) return
        accumulatedMs = elapsed()
        current.pause()
        _state.update { it.copy(isPaused = true, elapsedMs = accumulatedMs, level = 0f) }
    }

    fun resume() {
        val current = recorder ?: return
        if (!_state.value.isPaused) return
        current.resume()
        startedAt = SystemClock.elapsedRealtime()
        _state.update { it.copy(isPaused = false) }
    }

    /** Stops and keeps the file. Returns null when the recording was too short to save. */
    fun stop(): RecordedAudio? {
        val current = recorder ?: return null
        val file = output ?: return null
        accumulatedMs = elapsed()
        recorder = null
        output = null
        _state.value = RecorderState()
        val stopped = runCatching {
            current.stop()
            true
        }.getOrDefault(false)
        runCatching { current.reset() }
        runCatching { current.release() }
        if (!stopped || !file.exists() || file.length() == 0L) {
            file.delete()
            return null
        }
        return RecordedAudio(file, outputName)
    }

    fun close() {
        val current = recorder
        recorder = null
        output = null
        _state.value = RecorderState()
        if (current != null) {
            runCatching { current.stop() }
            runCatching { current.reset() }
            runCatching { current.release() }
        }
        scope.cancel()
    }

    private fun elapsed(): Long =
        accumulatedMs + if (_state.value.isPaused) 0L else SystemClock.elapsedRealtime() - startedAt
}
