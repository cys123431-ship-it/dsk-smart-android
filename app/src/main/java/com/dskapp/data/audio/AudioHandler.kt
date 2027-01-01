package com.dskapp.data.audio

import android.content.Context
import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.Prompts
import com.dskapp.data.chat.AttachmentCodec
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.document.DocumentOutline
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.media.MediaError
import com.dskapp.data.media.MediaMaker
import com.dskapp.data.media.asAttachment
import com.dskapp.data.work.StepState
import com.dskapp.data.work.WorkHandler
import com.dskapp.data.work.WorkJob
import com.dskapp.data.work.WorkPaused
import com.dskapp.data.work.WorkStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import java.io.File

@Serializable
data class Span(val start: Double, val end: Double) {
    fun range() = TimeRange(start, end)
}

/** One change to a recording. Made on the phone; the original file always stays. */
@Serializable
sealed interface AudioEdit {
    val label: String

    @Serializable @SerialName("keep")
    data class Keep(val spans: List<Span>) : AudioEdit { override val label get() = "자르기" }

    @Serializable @SerialName("remove")
    data class Remove(val spans: List<Span>) : AudioEdit { override val label get() = "구간 지우기" }

    @Serializable @SerialName("remove_silence")
    data class RemoveSilence(val silenceDb: Double = -40.0, val minSeconds: Double = 0.7) : AudioEdit { override val label get() = "무음 지우기" }

    @Serializable @SerialName("gain")
    data class Gain(val decibels: Double) : AudioEdit { override val label get() = "음량 바꾸기" }

    @Serializable @SerialName("normalize")
    data object Normalize : AudioEdit { override val label get() = "음량 맞추기" }

    @Serializable @SerialName("level")
    data object Level : AudioEdit { override val label get() = "작은 소리 키우기" }

    @Serializable @SerialName("speed")
    data class Speed(val factor: Double) : AudioEdit { override val label get() = "속도 바꾸기" }

    @Serializable @SerialName("pitch")
    data class Pitch(val semitones: Double) : AudioEdit { override val label get() = "높낮이 바꾸기" }

    @Serializable @SerialName("denoise")
    data class Denoise(val strength: Double = 0.7) : AudioEdit { override val label get() = "잡음 줄이기" }

    @Serializable @SerialName("vocals")
    data object Vocals : AudioEdit { override val label get() = "목소리만 남기기" }

    @Serializable @SerialName("music")
    data object Music : AudioEdit { override val label get() = "반주만 남기기" }

    @Serializable @SerialName("fade")
    data class Fade(val inSeconds: Double = 0.0, val outSeconds: Double = 0.0) : AudioEdit { override val label get() = "서서히 켜고 끄기" }

    /** Puts another library file underneath as background music. */
    @Serializable @SerialName("mix")
    data class Mix(val musicId: Long, val musicDb: Double = -18.0) : AudioEdit { override val label get() = "배경음 넣기" }
}

@Serializable
data class AudioSpec(
    /** Library ids. Several files are joined in this order before editing. */
    val sources: List<Long> = emptyList(),
    val edits: List<AudioEdit> = emptyList(),
    /** Edits in the user's own words; a model turns them into [edits]. */
    val wish: String = "",
    /** "m4a", "wav" or null for no sound file. */
    val output: String? = "m4a",
    val bitRate: Int = 128_000,
    /** Seconds at which the result is cut into files. */
    val splitAt: List<Double> = emptyList(),
    val transcribe: Boolean = false,
    /** Speech model; null uses the one the app chose. */
    val transcribeModel: String? = null,
    val language: String? = null,
    /** Names and terms the speech model should expect. */
    val hint: String = "",
    val speakers: Boolean = false,
    val translateTo: String? = null,
    val subtitles: Boolean = false,
    val notes: NoteKind? = null,
    /** Text to read aloud; then there are no sources. */
    val speakText: String = "",
    val voice: VoiceChoice = VoiceChoice(),
    /** Chat model for translation and notes; null uses the default. */
    val model: String? = null,
    val title: String = ""
) {
    fun encode(): String = audioJson.encodeToString(serializer(), this)
}

internal val audioJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true; classDiscriminator = "type" }

/** Edits, transcribes and reads aloud. Everything except speech models runs on the phone. */
class AudioHandler(
    context: Context,
    private val library: LibraryRepository,
    private val chats: ChatRepository,
    private val maker: MediaMaker,
    private val speaker: Speaker,
    private val transcriber: Transcriber
) : WorkHandler {

    override val kind = KIND
    private val root = File(context.applicationContext.filesDir, "work")

    override suspend fun run(job: WorkJob): WorkHandler.Outcome {
        val spec = audioJson.decodeFromString(AudioSpec.serializer(), job.payload.spec)
        val dir = File(root, job.item.id.toString()).apply { mkdirs() }
        try {
            val files = if (spec.speakText.isNotBlank()) read(job, spec, dir) else process(job, spec, dir)
            job.save(job.payload.copy(files = files.map { it.id }), "파일 ${files.size}개를 만들었습니다")
            job.item.conversationId?.let { conversation ->
                val text = job.payload.result.ifBlank { "음성 작업을 마쳤습니다: ${job.item.title}" }
                chats.appendMessage(conversation, "assistant", text, AttachmentCodec.encode(files.map { it.asAttachment() }))
            }
        } catch (e: MediaError) {
            throw WorkPaused(e.message.orEmpty())
        } catch (e: IllegalArgumentException) {
            throw WorkPaused(e.message ?: "처리할 수 없는 파일입니다.")
        }
        // Kept until here so that a paused job does not start over.
        dir.deleteRecursively()
        return WorkHandler.Outcome.DONE
    }

    private suspend fun process(job: WorkJob, spec: AudioSpec, dir: File): List<LibraryItem> {
        val sources = spec.sources.map { library.get(it) ?: throw WorkPaused("원본 파일을 지워서 계속할 수 없습니다.") }
        require(sources.isNotEmpty()) { "파일을 골라 주세요." }
        val title = spec.title.ifBlank { sources[0].name.substringBeforeLast('.') }
        val whole = File(dir, "whole.wav")
        if (!whole.exists()) {
            val parts = sources.mapIndexed { index, item ->
                job.status("소리를 읽는 중 ${index + 1}/${sources.size}")
                val progress = progressOf()
                File(dir, "source$index.wav").also { withContext(Dispatchers.IO) { AudioCodec.toWav(library.file(item), it, progress) } }
            }
            val progress = progressOf()
            withContext(Dispatchers.IO) {
                val temp = File(dir, "whole.tmp")
                if (parts.size == 1) check(parts[0].renameTo(temp)) else AudioEffects.merge(parts, temp, progress = progress)
                parts.forEach { it.delete() }
                check(temp.renameTo(whole)) { "파일을 저장하지 못했습니다." }
            }
        }
        val edits = spec.edits + if (spec.wish.isBlank()) emptyList() else understand(job, spec, whole)
        val edited = edit(job, edits, whole, dir)
        val made = mutableListOf<LibraryItem>()
        if (spec.output != null && (edits.isNotEmpty() || sources.size > 1 || spec.splitAt.isNotEmpty() || !spec.transcribe)) {
            made += export(job, spec, edited, title, dir)
        }
        if (spec.transcribe) made += write(job, spec, edited, title, File(dir, "text").apply { mkdirs() })
        return made
    }

    /** Turns a wish such as "앞 10초를 자르고 잡음을 줄여 줘" into edits. */
    private suspend fun understand(job: WorkJob, spec: AudioSpec, wav: File): List<AudioEdit> {
        job.payload.steps.firstOrNull { it.title == STEP_PLAN }?.let { return parseEdits(it.result) }
        job.status("어떻게 고칠지 정하고 있습니다")
        val (seconds, silent) = withContext(Dispatchers.IO) { WavReader(wav).use { it.seconds } to AudioEffects.analyse(wav).silentRanges }
        val answer = job.ask(
            system = "소리 편집 요청을 편집 목록으로 바꿉니다. 정해진 편집만 쓰고, 할 수 없는 부탁이면 edits 를 비우고 problem 에 까닭을 씁니다.",
            prompt = """
                |요청: ${spec.wish}
                |녹음 길이: $seconds 초. 조용한 구간(초): ${silent.take(60).joinToString { "%.1f-%.1f".format(it.start, it.end) }}
                |
                |쓸 수 있는 편집:
                |{"type":"keep","spans":[{"start":0,"end":10}]} 이 구간만 남김(적힌 차례대로)
                |{"type":"remove","spans":[{"start":0,"end":10}]} 구간 지우기
                |{"type":"remove_silence","silenceDb":-40,"minSeconds":0.7} 무음 지우기
                |{"type":"gain","decibels":6} 음량, {"type":"normalize"} 전체 음량 맞추기, {"type":"level"} 작은 목소리 키우기
                |{"type":"speed","factor":1.5} 0.5~3, {"type":"pitch","semitones":2} -12~12
                |{"type":"denoise","strength":0.7} 잡음, {"type":"vocals"} 목소리만, {"type":"music"} 반주만
                |{"type":"fade","inSeconds":1,"outSeconds":2}
                |
                |JSON 하나로만 답하세요: {"edits":[…],"problem":""}
            """.trimMargin(),
            model = spec.model, feature = "음성 편집"
        ).text
        val edits = parseEdits(answer)
        if (edits.isEmpty()) {
            val problem = DocumentOutline.jsonObject(answer)?.get("problem")?.toString()?.trim('"').orEmpty()
            throw WorkPaused(problem.ifBlank { "요청을 편집으로 바꾸지 못했습니다. 더 자세히 적어 주세요." })
        }
        job.save(job.payload.copy(steps = listOf(WorkStep(STEP_PLAN, edits.joinToString(" → ") { it.label }, state = StepState.DONE, result = answer)) + job.payload.steps))
        job.log("편집: " + edits.joinToString(" → ") { it.label })
        return edits
    }

    private suspend fun edit(job: WorkJob, edits: List<AudioEdit>, whole: File, dir: File): File {
        var current = whole
        for ((index, edit) in edits.withIndex()) {
            val next = File(dir, "edit$index.wav")
            if (!next.exists()) {
                job.status("${edit.label} (${index + 1}/${edits.size})")
                val progress = progressOf()
                val temp = File(dir, "edit$index.tmp")
                val music = (edit as? AudioEdit.Mix)?.let { mix ->
                    val item = library.get(mix.musicId) ?: throw WorkPaused("배경음 파일을 찾을 수 없습니다.")
                    File(dir, "music$index.wav").also { withContext(Dispatchers.IO) { AudioCodec.toWav(library.file(item), it, progress) } }
                }
                withContext(Dispatchers.Default) { apply(edit, current, temp, music, progress) }
                music?.delete()
                check(temp.renameTo(next)) { "파일을 저장하지 못했습니다." }
            }
            if (current != whole) current.delete()
            current = next
        }
        return current
    }

    private fun apply(edit: AudioEdit, input: File, output: File, music: File?, progress: Progress) = when (edit) {
        is AudioEdit.Keep -> AudioEffects.keep(input, output, edit.spans.map { it.range() }, progress = progress)
        is AudioEdit.Remove -> AudioEffects.remove(input, output, edit.spans.map { it.range() }, progress)
        is AudioEdit.RemoveSilence -> AudioEffects.removeSilence(input, output, edit.silenceDb, edit.minSeconds, progress = progress)
        is AudioEdit.Gain -> AudioEffects.gain(input, output, edit.decibels.coerceIn(-40.0, 40.0), progress)
        AudioEdit.Normalize -> AudioEffects.normalize(input, output, progress = progress)
        AudioEdit.Level -> AudioEffects.level(input, output, progress = progress)
        is AudioEdit.Speed -> TimeStretch.speed(input, output, edit.factor.coerceIn(0.5, 3.0), progress)
        is AudioEdit.Pitch -> TimeStretch.pitch(input, output, edit.semitones.coerceIn(-12.0, 12.0), progress)
        is AudioEdit.Denoise -> SpectralTools.reduceNoise(input, output, edit.strength.coerceIn(0.0, 1.0), progress)
        AudioEdit.Vocals -> SpectralTools.separate(input, output, SpectralTools.Part.VOCALS, progress)
        AudioEdit.Music -> SpectralTools.separate(input, output, SpectralTools.Part.MUSIC, progress)
        is AudioEdit.Fade -> AudioEffects.fade(input, output, edit.inSeconds, edit.outSeconds, progress)
        is AudioEdit.Mix -> AudioEffects.mix(input, requireNotNull(music), output, edit.musicDb, progress = progress)
    }

    private suspend fun export(job: WorkJob, spec: AudioSpec, wav: File, title: String, dir: File): List<LibraryItem> {
        val progress = progressOf()
        val parts = if (spec.splitAt.isEmpty()) listOf(wav) else withContext(Dispatchers.IO) {
            AudioEffects.split(wav, spec.splitAt.sorted(), { File(dir, "split$it.wav") }, progress)
        }
        // Files that were stored before a pause are not stored again.
        val stored = job.payload.files.mapNotNull { library.get(it) }
        return parts.mapIndexed { index, part ->
            stored.getOrNull(index)?.let { return@mapIndexed it }
            job.status("파일로 저장하는 중 ${index + 1}/${parts.size}")
            val name = title + if (parts.size > 1) " ${index + 1}" else " (편집)"
            save(job, part, name, spec, "음성 편집").also { job.save(job.payload.copy(files = job.payload.files + it.id)) }
        }
    }

    private suspend fun save(job: WorkJob, wav: File, name: String, spec: AudioSpec, source: String): LibraryItem {
        val asWav = spec.output == "wav"
        val progress = progressOf()
        return library.create(
            "$name.${if (asWav) "wav" else "m4a"}", if (asWav) "audio/wav" else "audio/mp4", source,
            prompt = spec.wish.ifBlank { null }, conversationId = job.item.conversationId
        ) { target -> if (asWav) wav.copyTo(target, overwrite = true) else AudioCodec.toM4a(wav, target, spec.bitRate, progress) }
    }

    private suspend fun write(job: WorkJob, spec: AudioSpec, wav: File, title: String, cache: File): List<LibraryItem> {
        val model = spec.transcribeModel ?: maker.require(Capability.TRANSCRIBE)
        var cues = transcriber.transcribe(job, wav, model, spec.language, spec.hint, cache)
        if (cues.isEmpty()) throw WorkPaused("말소리를 찾지 못했습니다.")
        if (spec.speakers && cues.none { it.speaker != null }) {
            cues = transcriber.guessSpeakers(job, cues, spec.model)
            job.log("말한 사람은 글의 흐름으로 짐작한 것이라 틀릴 수 있습니다.")
        }
        val made = mutableListOf<LibraryItem>()
        suspend fun text(name: String, mime: String, content: String) {
            made += library.create(name, mime, "받아쓰기", model = model, conversationId = job.item.conversationId) { it.writeText(content) }
        }
        val script = Transcriber.script(cues)
        text("$title 받아쓰기.md", "text/markdown", "# $title\n\n$script\n")
        if (spec.subtitles) text("$title.srt", "application/x-subrip", Subtitles.srt(Subtitles.tidy(cues)))
        spec.translateTo?.let { language ->
            val translated = transcriber.translate(job, if (spec.subtitles) Subtitles.tidy(cues) else cues, language, spec.model)
            if (spec.subtitles) text("$title ($language).srt", "application/x-subrip", Subtitles.srt(translated))
            text("$title 번역($language).md", "text/markdown", "# $title ($language)\n\n${Transcriber.script(translated)}\n")
        }
        var shown = if (script.length < 3_000) script else ""
        spec.notes?.let { kind ->
            val notes = transcriber.notes(job, cues, kind, spec.model)
            text("$title ${kind.label}.md", "text/markdown", notes)
            shown = notes
        }
        job.save(job.payload.copy(result = shown))
        return made
    }

    /** Reads a text of any length aloud; each finished piece is kept. */
    private suspend fun read(job: WorkJob, spec: AudioSpec, dir: File): List<LibraryItem> {
        val pieces = Speaker.pieces(spec.speakText)
        require(pieces.isNotEmpty()) { "읽을 글이 없습니다." }
        if (job.payload.steps.isEmpty()) job.save(job.payload.copy(steps = pieces.map { WorkStep(it.take(40)) }))
        for ((index, piece) in pieces.withIndex()) {
            val file = File(dir, "say$index.wav")
            if (!file.exists()) {
                job.status("읽는 중 ${index + 1}/${pieces.size}")
                try {
                    // Renamed only when it is whole, so a resumed job never uses half a sentence.
                    val temp = File(dir, "say.tmp")
                    speaker.speak(piece, spec.voice, temp)
                    check(temp.renameTo(file)) { "파일을 저장하지 못했습니다." }
                } catch (e: IllegalStateException) {
                    throw WorkPaused(e.message ?: "음성을 만들지 못했습니다.")
                }
            }
            job.payload.steps.getOrNull(index)?.let { job.save(job.payload.withStep(index, it.copy(state = StepState.DONE))) }
        }
        val whole = File(dir, "whole.wav")
        val progress = progressOf()
        withContext(Dispatchers.IO) { AudioEffects.merge(pieces.indices.map { File(dir, "say$it.wav") }, whole, 0.35, progress) }
        return listOf(save(job, whole, spec.title.ifBlank { pieces[0].take(30) }, spec, "음성 합성"))
    }

    companion object {
        const val KIND = "audio"
        private const val STEP_PLAN = "편집 계획"

        /** Entries a model made up are left out instead of failing the whole plan. */
        fun parseEdits(answer: String): List<AudioEdit> =
            (DocumentOutline.jsonObject(answer)?.get("edits") as? JsonArray).orEmpty()
                .mapNotNull { runCatching { audioJson.decodeFromJsonElement(AudioEdit.serializer(), it) }.getOrNull() }
                .filterNot { it is AudioEdit.Mix }
    }
}
