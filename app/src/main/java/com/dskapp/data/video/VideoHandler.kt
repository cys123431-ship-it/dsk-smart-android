package com.dskapp.data.video

import android.content.Context
import androidx.media3.common.util.UnstableApi
import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.Prompts
import com.dskapp.data.audio.AudioCodec
import com.dskapp.data.audio.AudioEffects
import com.dskapp.data.audio.Cue
import com.dskapp.data.audio.Span
import com.dskapp.data.audio.Speaker
import com.dskapp.data.audio.Subtitles
import com.dskapp.data.audio.Transcriber
import com.dskapp.data.audio.VoiceChoice
import com.dskapp.data.audio.WavReader
import com.dskapp.data.audio.audioJson
import com.dskapp.data.audio.progressOf
import com.dskapp.data.chat.AttachmentCodec
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.document.DocumentOutline
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.media.MediaError
import com.dskapp.data.media.MediaFile
import com.dskapp.data.media.MediaMaker
import com.dskapp.data.media.VideoJob
import com.dskapp.data.media.asAttachment
import com.dskapp.data.work.WorkHandler
import com.dskapp.data.work.WorkJob
import com.dskapp.data.work.WorkPaused
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.io.File

@Serializable
enum class VideoGoal(val label: String) {
    EDIT("자르고 잇기"),
    SOUND("소리 꺼내기"),
    SUBTITLES("자막 만들기"),
    SUMMARY("내용 요약"),
    GENERATE("AI로 영상 만들기"),
    SLIDES("그림과 글로 영상 만들기")
}

@Serializable
data class VideoSpec(
    val goal: VideoGoal,
    /** Library ids of videos, or of pictures for SLIDES and the first picture for GENERATE. */
    val sources: List<Long> = emptyList(),
    /** EDIT: parts of the joined videos to keep, in this order; empty keeps everything. */
    val keep: List<Span> = emptyList(),
    /** EDIT: cut the result into files of its own, one per part of [keep]. */
    val separate: Boolean = false,
    /** EDIT in the user's words; a model turns it into [keep]. */
    val wish: String = "",
    /** Library id of a sound to put on the video. */
    val sound: Long? = null,
    val keepOwnSound: Boolean = true,
    val soundOffset: Double = 0.0,
    val height: Int? = null,
    val rotate: Int = 0,
    val hevc: Boolean = false,
    val language: String? = null,
    val translateTo: String? = null,
    /** Draw the subtitles into the picture, besides the srt file. */
    val burnIn: Boolean = false,
    /** Library id of an srt file to use instead of listening. */
    val subtitleFile: Long? = null,
    /** GENERATE: what happens. SLIDES: one text per picture, read aloud and shown. */
    val prompt: String = "",
    val texts: List<String> = emptyList(),
    val seconds: Int = 4,
    val size: String = "1280x720",
    val voice: VoiceChoice = VoiceChoice(),
    val model: String? = null,
    val title: String = ""
) {
    fun encode(): String = audioJson.encodeToString(serializer(), this)
}

@UnstableApi
class VideoHandler(
    context: Context,
    private val library: LibraryRepository,
    private val chats: ChatRepository,
    private val maker: MediaMaker,
    private val speaker: Speaker,
    private val transcriber: Transcriber,
    private val tools: VideoTools
) : WorkHandler {

    override val kind = KIND
    private val root = File(context.applicationContext.filesDir, "work")

    override suspend fun run(job: WorkJob): WorkHandler.Outcome {
        val spec = audioJson.decodeFromString(VideoSpec.serializer(), job.payload.spec)
        val dir = File(root, job.item.id.toString()).apply { mkdirs() }
        try {
            val sources = spec.sources.map { library.get(it) ?: throw WorkPaused("원본 파일을 지워서 계속할 수 없습니다.") }
            val title = spec.title.ifBlank { sources.firstOrNull()?.name?.substringBeforeLast('.') ?: spec.prompt.take(30).ifBlank { "영상" } }
            val files = when (spec.goal) {
                VideoGoal.EDIT -> edit(job, spec, sources, title)
                VideoGoal.SOUND -> sound(job, sources, dir)
                VideoGoal.SUBTITLES -> subtitles(job, spec, sources.single(), title, dir)
                VideoGoal.SUMMARY -> summary(job, spec, sources.single(), title, dir)
                VideoGoal.GENERATE -> generate(job, spec, sources.firstOrNull(), title)
                VideoGoal.SLIDES -> slides(job, spec, sources, title, dir)
            }
            job.save(job.payload.copy(files = files.map { it.id }), "파일 ${files.size}개를 만들었습니다")
            job.item.conversationId?.let { conversation ->
                chats.appendMessage(
                    conversation, "assistant", job.payload.result.ifBlank { "영상 작업을 마쳤습니다: ${job.item.title}" },
                    AttachmentCodec.encode(files.map { it.asAttachment() })
                )
            }
        } catch (e: MediaError) {
            throw WorkPaused(e.message.orEmpty())
        } catch (e: IllegalArgumentException) {
            throw WorkPaused(e.message ?: "처리할 수 없는 파일입니다.")
        } catch (e: NoSuchElementException) {
            throw WorkPaused("영상을 하나 골라 주세요.")
        }
        dir.deleteRecursively()
        return WorkHandler.Outcome.DONE
    }

    private suspend fun store(job: WorkJob, name: String, source: String, model: String? = null, write: suspend (File) -> Unit): LibraryItem =
        library.create("$name.mp4", "video/mp4", source, model = model, conversationId = job.item.conversationId, write = write)

    private suspend fun edit(job: WorkJob, spec: VideoSpec, sources: List<LibraryItem>, title: String): List<LibraryItem> {
        require(sources.isNotEmpty()) { "영상을 골라 주세요." }
        val lengths = sources.map { tools.info(library.file(it)).seconds }
        val keep = spec.keep.ifEmpty { if (spec.wish.isBlank()) emptyList() else understand(job, spec, lengths.sum()) }
        val options = VideoTools.Options(
            sound = spec.sound?.let { id -> library.get(id)?.let(library::file) ?: throw WorkPaused("넣을 소리 파일을 찾을 수 없습니다.") },
            keepOwnSound = spec.keepOwnSound, soundOffset = spec.soundOffset, height = spec.height, rotate = spec.rotate, hevc = spec.hevc
        )
        val parts = clips(sources.map(library::file), lengths, keep)
        val outputs = if (spec.separate) parts else listOf(parts.flatten())
        return outputs.mapIndexed { index, clips ->
            val name = title + if (outputs.size > 1) " ${index + 1}" else " (편집)"
            store(job, name, "영상 편집") { target ->
                tools.build(clips, target, options) { job.status("영상을 만드는 중 ${index + 1}/${outputs.size} · $it%") }
            }
        }
    }

    private suspend fun understand(job: WorkJob, spec: VideoSpec, seconds: Double): List<Span> {
        val saved = job.payload.phase
        val answer = saved.ifBlank {
            job.status("어떻게 자를지 정하고 있습니다")
            job.ask(
                "영상 편집 요청을 남길 구간으로 바꿉니다.",
                "요청: ${spec.wish}\n영상 길이: $seconds 초\n남길 구간을 적힌 차례대로 이어 붙입니다. 자르는 것만 할 수 있습니다. " +
                    "JSON 하나로만 답하세요: {\"keep\":[{\"start\":0,\"end\":10}]} 할 수 없는 부탁이면 keep 을 비우세요.",
                spec.model, "영상 편집"
            ).text
        }
        val spans = (DocumentOutline.jsonObject(answer)?.get("keep") as? JsonArray).orEmpty().mapNotNull { entry ->
            fun number(name: String) = ((entry as? JsonObject)?.get(name) as? JsonPrimitive)?.doubleOrNull
            val start = number("start") ?: return@mapNotNull null
            val end = number("end") ?: return@mapNotNull null
            Span(start.coerceIn(0.0, seconds), end.coerceIn(0.0, seconds)).takeIf { it.end - it.start > 0.05 }
        }
        if (spans.isEmpty()) throw WorkPaused("요청을 자를 구간으로 바꾸지 못했습니다. 시간을 넣어 다시 적어 주세요.")
        job.save(job.payload.copy(phase = answer))
        job.log("남길 구간: " + spans.joinToString { "${Subtitles.time(it.start)}~${Subtitles.time(it.end)}" })
        return spans
    }

    private suspend fun sound(job: WorkJob, sources: List<LibraryItem>, dir: File): List<LibraryItem> = sources.map { item ->
        job.status("소리를 꺼내는 중: ${item.name}")
        val progress = progressOf()
        val wav = File(dir, "sound.wav")
        withContext(Dispatchers.IO) { AudioCodec.toWav(library.file(item), wav, progress) }
        library.create("${item.name.substringBeforeLast('.')}.m4a", "audio/mp4", "영상에서 꺼낸 소리", conversationId = job.item.conversationId) {
            AudioCodec.toM4a(wav, it, progress = progress)
        }.also { wav.delete() }
    }

    private suspend fun listen(job: WorkJob, spec: VideoSpec, video: File, dir: File): List<Cue> {
        if (!AudioCodec.hasAudio(video)) return emptyList()
        val wav = File(dir, "sound.wav")
        val progress = progressOf()
        if (!wav.exists()) {
            job.status("소리를 읽는 중")
            val temp = File(dir, "sound.tmp")
            withContext(Dispatchers.IO) { AudioCodec.toWav(video, temp, progress); temp.renameTo(wav) }
        }
        return transcriber.transcribe(job, wav, maker.require(Capability.TRANSCRIBE), spec.language, "", dir)
    }

    private suspend fun subtitles(job: WorkJob, spec: VideoSpec, item: LibraryItem, title: String, dir: File): List<LibraryItem> {
        val video = library.file(item)
        var cues = spec.subtitleFile?.let { id ->
            val file = library.get(id)?.let(library::file) ?: throw WorkPaused("자막 파일을 찾을 수 없습니다.")
            Subtitles.parse(file.readText())
        } ?: Subtitles.tidy(listen(job, spec, video, dir))
        if (cues.isEmpty()) throw WorkPaused("자막으로 만들 말소리가 없습니다.")
        val made = mutableListOf<LibraryItem>()
        suspend fun srt(name: String) {
            made += library.create("$name.srt", "application/x-subrip", "자막", conversationId = job.item.conversationId) { it.writeText(Subtitles.srt(cues)) }
        }
        if (spec.subtitleFile == null) srt(title)
        spec.translateTo?.let { language ->
            cues = transcriber.translate(job, cues, language, spec.model)
            srt("$title ($language)")
        }
        if (spec.burnIn) {
            made += store(job, "$title (자막)", "영상 자막") { target ->
                tools.build(listOf(Clip.Film(video)), target, VideoTools.Options(cues = cues, height = spec.height)) { job.status("자막을 넣는 중 $it%") }
            }
        }
        return made
    }

    /** Looks at still pictures of the video and reads what was said, scene by scene. */
    private suspend fun summary(job: WorkJob, spec: VideoSpec, item: LibraryItem, title: String, dir: File): List<LibraryItem> {
        val video = library.file(item)
        val seconds = tools.info(video).seconds
        val cues = try {
            listen(job, spec, video, dir)
        } catch (e: MediaError) {
            job.log("말소리는 받아쓰지 못해 화면만 봅니다: ${e.message}")
            emptyList()
        }
        val count = (seconds / 10).toInt().coerceIn(4, MAX_FRAMES)
        val times = List(count) { seconds * (it + 0.5) / count }
        val seen = mutableListOf<String>()
        for ((index, at) in times.withIndex()) {
            val saved = File(dir, "frame$index.txt")
            if (!saved.exists()) {
                job.status("장면을 보는 중 ${index + 1}/$count")
                val frame = withContext(Dispatchers.IO) { tools.frames(video, listOf(at)) }.firstOrNull()?.second ?: continue
                saved.writeText(maker.describe(frame, "이 영상 장면에 보이는 사람, 물건, 글자, 행동을 두세 문장으로 적어 주세요."))
            }
            seen += "[${Subtitles.time(at)}] ${saved.readText()}"
        }
        job.status("내용을 정리하고 있습니다")
        val text = job.ask(
            "영상의 장면 설명과 받아쓴 말로 요약을 만듭니다. 주어진 내용에 없는 것은 쓰지 않습니다.",
            "마크다운으로 답하세요: 전체 요약(다섯 문장 안팎), 장면별 정리(시간과 함께), 중요한 말.\n\n장면:\n${Prompts.fenced(seen.joinToString("\n"))}" +
                "\n\n말:\n${Prompts.fenced(Transcriber.script(cues).take(60_000).ifBlank { "(말소리 없음)" })}",
            spec.model, "영상 요약"
        ).text
        job.save(job.payload.copy(result = text))
        return listOf(library.create("$title 요약.md", "text/markdown", "영상 요약", conversationId = job.item.conversationId) { it.writeText(text) })
    }

    /** The server's job number is saved at once: after a restart the same video is waited for, not paid for again. */
    private suspend fun generate(job: WorkJob, spec: VideoSpec, first: LibraryItem?, title: String): List<LibraryItem> {
        val model = maker.require(Capability.VIDEO_GEN, spec.model)
        if (job.payload.phase == ORDERING) {
            // The app died between ordering and noting the number, so nobody knows whether it was bought.
            job.save(job.payload.copy(phase = ""))
            throw WorkPaused("영상을 주문하는 중에 앱이 꺼졌습니다. 이미 주문되어 비용이 들었을 수 있으니 서버의 사용 내역을 확인해 주세요. 계속하면 새로 주문합니다.")
        }
        if (job.payload.phase.isBlank()) {
            job.status("영상을 주문하고 있습니다")
            val picture = first?.let { MediaFile(library.file(it).readBytes(), it.mime) }
            job.save(job.payload.copy(phase = ORDERING))
            val order = try {
                maker.startVideo(model, spec.prompt, spec.seconds, spec.size, picture)
            } catch (e: MediaError) {
                job.save(job.payload.copy(phase = ""))
                throw e
            }
            job.save(job.payload.copy(phase = order.id))
        }
        val id = job.payload.phase
        var failures = 0
        while (true) {
            val state = try {
                maker.video(model, id).also { failures = 0 }
            } catch (e: MediaError) {
                if (!e.problem.isTemporary || ++failures > 10) throw e
                null
            }
            when (state?.status) {
                VideoJob.Status.DONE -> return listOf(
                    store(job, title, "AI 영상", model) { target ->
                        job.status("영상을 받고 있습니다")
                        maker.downloadVideo(model, state, target)
                    }
                )
                VideoJob.Status.FAILED -> {
                    // A new attempt needs a new order.
                    job.save(job.payload.copy(phase = ""))
                    throw WorkPaused("서버가 영상을 만들지 못했습니다. ${state.problem.orEmpty()}")
                }
                else -> job.status("서버가 영상을 만드는 중" + (state?.progress?.let { " $it%" } ?: ""))
            }
            delay(POLL_MS)
        }
    }

    /** Pictures in order, each shown while its text is read aloud. */
    private suspend fun slides(job: WorkJob, spec: VideoSpec, sources: List<LibraryItem>, title: String, dir: File): List<LibraryItem> {
        require(sources.isNotEmpty()) { "그림을 하나 이상 골라 주세요." }
        val clips = mutableListOf<Clip>()
        val cues = mutableListOf<Cue>()
        val voices = mutableListOf<File>()
        var at = 0.0
        for ((index, item) in sources.withIndex()) {
            val text = spec.texts.getOrNull(index).orEmpty().trim()
            var length = spec.seconds.toDouble()
            val voice = File(dir, "voice$index.wav")
            if (text.isNotEmpty()) {
                job.status("글을 읽는 중 ${index + 1}/${sources.size}")
                if (!voice.exists()) {
                    val pieces = Speaker.pieces(text).mapIndexed { n, piece -> File(dir, "voice$index-$n.wav").also { speaker.speak(piece, spec.voice, it) } }
                    withContext(Dispatchers.IO) { AudioEffects.merge(pieces, File(dir, "voice.tmp"), 0.3) }
                    pieces.forEach { it.delete() }
                    check(File(dir, "voice.tmp").renameTo(voice)) { "파일을 저장하지 못했습니다." }
                }
                length = WavReader(voice).use { it.seconds } + PAUSE_SECONDS
                cues += Cue(at, at + length - PAUSE_SECONDS, text)
            } else if (!voice.exists()) {
                silence(voice, length)
            }
            val padded = File(dir, "padded$index.wav")
            withContext(Dispatchers.IO) { pad(voice, padded, length) }
            voices += padded
            clips += Clip.Still(library.file(item), length)
            at += length
        }
        val whole = File(dir, "voices.wav")
        withContext(Dispatchers.IO) { AudioEffects.merge(voices, whole) }
        val sound = File(dir, "sound.wav")
        val music = spec.sound?.let { library.get(it)?.let(library::file) }
        withContext(Dispatchers.IO) {
            if (music == null) {
                whole.copyTo(sound, overwrite = true)
            } else {
                val wav = File(dir, "music.wav")
                AudioCodec.toWav(music, wav)
                AudioEffects.mix(whole, wav, sound)
            }
        }
        return listOf(
            store(job, title, "그림 영상") { target ->
                tools.build(
                    clips, target,
                    VideoTools.Options(sound = sound, keepOwnSound = false, cues = if (spec.burnIn) Subtitles.tidy(cues) else emptyList(), height = spec.height ?: 1080)
                ) { job.status("영상을 만드는 중 $it%") }
            }
        )
    }

    private fun silence(file: File, seconds: Double) = com.dskapp.data.audio.WavWriter(file, 24_000, 1).use { it.write(ShortArray((seconds * 24_000).toInt()), (seconds * 24_000).toInt()) }

    /** Fills up with silence so that picture and voice stay together. */
    private fun pad(input: File, output: File, seconds: Double) = WavReader(input).use { reader ->
        com.dskapp.data.audio.WavWriter(output, reader.sampleRate, reader.channels).use { writer ->
            val buffer = ShortArray(8_192 * reader.channels)
            while (true) {
                val count = reader.read(buffer)
                if (count <= 0) break
                writer.write(buffer, count)
            }
            val missing = ((seconds * reader.sampleRate).toLong() - reader.frames).coerceAtLeast(0).toInt() * reader.channels
            writer.write(ShortArray(missing), missing)
        }
    }

    companion object {
        private const val ORDERING = "ordering"
        const val KIND = "video"
        private const val MAX_FRAMES = 24
        private const val POLL_MS = 10_000L
        private const val PAUSE_SECONDS = 0.5

        /** The pieces of [files] that make up each span of the joined video; all of it when [keep] is empty. */
        fun clips(files: List<File>, lengths: List<Double>, keep: List<Span>): List<List<Clip>> {
            if (keep.isEmpty()) return files.map { listOf(Clip.Film(it)) }
            return keep.map { span ->
                var offset = 0.0
                files.indices.mapNotNull { index ->
                    val start = (span.start - offset).coerceAtLeast(0.0)
                    val end = (span.end - offset).coerceAtMost(lengths[index])
                    offset += lengths[index]
                    if (end - start > 0.02) Clip.Film(files[index], start, end) else null
                }
            }.filter { it.isNotEmpty() }
        }
    }
}
