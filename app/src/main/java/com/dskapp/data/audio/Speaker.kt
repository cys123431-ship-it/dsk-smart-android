package com.dskapp.data.audio

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.dskapp.data.media.MediaMaker
import com.dskapp.data.media.SpeechRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import java.io.File
import java.util.Locale

/** How a text is read. [model] null uses the phone's own voice: free and without a server. */
@Serializable
data class VoiceChoice(
    val model: String? = null,
    val voice: String = "",
    val speed: Double = 1.0,
    /** -12..12 semitones, changed on the phone. */
    val pitch: Double = 0.0,
    /** Mood in words, e.g. "차분하고 따뜻하게"; only server voices follow it. */
    val style: String = ""
)

/** Turns text into a wav file with the phone's voice or a speech model. */
class Speaker(context: Context, private val maker: MediaMaker) {

    private val app = context.applicationContext
    private val lock = Mutex()

    /** [text] should be one of the pieces from [pieces]. */
    suspend fun speak(text: String, choice: VoiceChoice, output: File) {
        val raw = File(output.path + ".raw")
        val source = File(output.path + ".src")
        try {
            if (choice.model == null) {
                onPhone(text, choice, raw)
            } else {
                val made = maker.speak(SpeechRequest(choice.model, text, choice.voice.ifBlank { DEFAULT_VOICE }, choice.speed, choice.style))
                withContext(Dispatchers.IO) {
                    source.writeBytes(made.bytes)
                    AudioCodec.toWav(source, raw)
                }
            }
            withContext(Dispatchers.IO) {
                if (choice.pitch != 0.0 && choice.model != null) {
                    TimeStretch.pitch(raw, output, choice.pitch)
                } else {
                    check(raw.renameTo(output) || raw.copyTo(output, overwrite = true).exists()) { "소리 파일을 저장하지 못했습니다." }
                }
            }
        } finally {
            raw.delete()
            source.delete()
        }
    }

    private suspend fun onPhone(text: String, choice: VoiceChoice, output: File) = lock.withLock {
        val ready = CompletableDeferred<Int>()
        val engine = withContext(Dispatchers.Main) { TextToSpeech(app) { ready.complete(it) } }
        try {
            val status = withTimeoutOrNull(START_TIMEOUT_MS) { ready.await() }
            check(status == TextToSpeech.SUCCESS) { "휴대폰의 음성 읽기를 쓸 수 없습니다. 휴대폰 설정에서 텍스트 음성 변환을 확인해 주세요." }
            val korean = text.any { it in '가'..'힣' }
            val language = engine.setLanguage(if (korean) Locale.KOREAN else Locale.ENGLISH)
            check(language != TextToSpeech.LANG_MISSING_DATA && language != TextToSpeech.LANG_NOT_SUPPORTED) { "이 언어의 음성이 휴대폰에 없습니다. 휴대폰 설정에서 설치해 주세요." }
            engine.voices?.firstOrNull { it.name == choice.voice }?.let { engine.voice = it }
            engine.setSpeechRate(choice.speed.toFloat())
            engine.setPitch(Math.pow(2.0, choice.pitch / 12).toFloat())
            val done = CompletableDeferred<Boolean>()
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) { done.complete(true) }

                @Deprecated("Required override of the abstract base class")
                override fun onError(id: String?) { done.complete(false) }
                override fun onError(id: String?, code: Int) { done.complete(false) }
            })
            check(engine.synthesizeToFile(text, Bundle(), output, "dsk") == TextToSpeech.SUCCESS) { "음성을 만들지 못했습니다." }
            val spoken = withTimeoutOrNull(SPEAK_TIMEOUT_MS) { done.await() }
            check(spoken == true && output.length() > 44) { "음성을 만들지 못했습니다." }
        } finally {
            engine.shutdown()
        }
    }

    /** Voices of the phone that work without a network, for the language of the app's users. */
    suspend fun phoneVoices(): List<String> = lock.withLock {
        val ready = CompletableDeferred<Int>()
        val engine = withContext(Dispatchers.Main) { TextToSpeech(app) { ready.complete(it) } }
        try {
            if (withTimeoutOrNull(START_TIMEOUT_MS) { ready.await() } != TextToSpeech.SUCCESS) return@withLock emptyList()
            engine.voices.orEmpty().filter { it.locale.language == "ko" && !it.isNetworkConnectionRequired }.map { it.name }.sorted()
        } finally {
            engine.shutdown()
        }
    }

    companion object {
        const val DEFAULT_VOICE = "alloy"
        val SERVER_VOICES = listOf("alloy", "ash", "ballad", "coral", "echo", "fable", "nova", "onyx", "sage", "shimmer", "verse")
        private const val START_TIMEOUT_MS = 15_000L
        private const val SPEAK_TIMEOUT_MS = 180_000L
        private const val MAX_PIECE = 1_500

        /** Cuts a long text at paragraphs, then sentences, into pieces a voice can read at once. */
        fun pieces(text: String, max: Int = MAX_PIECE): List<String> {
            val pieces = mutableListOf<String>()
            val current = StringBuilder()
            fun flush() {
                if (current.isNotBlank()) pieces += current.toString().trim()
                current.setLength(0)
            }
            for (paragraph in text.split(Regex("\\n\\s*\\n"))) {
                for (sentence in paragraph.trim().split(Regex("(?<=[.!?。…])\\s+"))) {
                    for (part in sentence.chunked(max)) {
                        if (current.length + part.length + 1 > max) flush()
                        current.append(part).append(' ')
                    }
                }
                if (current.length > max / 2) flush() else if (current.isNotEmpty()) current.append('\n')
            }
            flush()
            return pieces
        }
    }
}
