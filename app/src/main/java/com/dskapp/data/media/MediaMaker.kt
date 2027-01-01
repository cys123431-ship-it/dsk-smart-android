package com.dskapp.data.media

import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.AiImage
import com.dskapp.data.ai.AiMessage
import com.dskapp.data.ai.AiResult
import com.dskapp.data.ai.AiRole
import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.ai.RequestOptions
import com.dskapp.data.ai.userMessage
import com.dskapp.data.chat.Attachment
import com.dskapp.data.chat.AttachmentKind
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.usage.UsageEntry
import com.dskapp.data.usage.UsageRepository
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

fun LibraryItem.asAttachment() = Attachment(AttachmentKind.LIBRARY_FILE, path, name, mime, sizeBytes)

/** Drawing styles the user can pick; [words] go into the prompt. */
enum class ImageStyle(val label: String, val words: String) {
    AUTO("자동", ""),
    PHOTO("실사", "photorealistic photograph, natural light, real camera lens"),
    ILLUSTRATION("일러스트", "clean modern digital illustration"),
    CARTOON("만화", "comic style with bold outlines and flat colours"),
    ANIME("애니메이션", "hand-drawn animation style"),
    WATERCOLOR("수채화", "soft watercolor painting on textured paper"),
    OIL("유화", "oil painting with visible brush strokes"),
    SKETCH("연필 스케치", "pencil sketch, monochrome"),
    PIXEL("픽셀 아트", "pixel art, limited palette"),
    RENDER("3D", "3D render, soft studio lighting"),
    FLAT("아이콘·로고", "flat vector icon, simple shapes, plain background"),
    DIAGRAM("설명 그림", "clear explanatory diagram, simple shapes, plain white background")
}

/**
 * Makes pictures, speech and video with whichever model the user chose for it, whatever the
 * chat model is. Every result lands in the library; every request in the usage log.
 */
class MediaMaker(
    private val client: MediaClient,
    private val ai: AiClient,
    private val settings: SettingsRepository,
    private val usage: UsageRepository,
    private val library: LibraryRepository
) {
    /** Models that are listed as able to do [capability], of servers that are ready. */
    fun models(capability: Capability): List<Pair<String, ModelInfo>> {
        val ready = settings.state.value.servers.filter { it.isReady }.map { it.id }
        return ready.flatMap { server ->
            settings.modelInfo.of(server).filter { it.can(capability) }.map { ServerPresets.qualify(server, it.id) to it }
        }
    }

    /** The user's choice for [capability], else the first model that can do it; null when there is none. */
    fun modelFor(capability: Capability): String? {
        val current = settings.state.value
        current.routing.modelFor(capability)?.let { return it }
        return models(capability).map { it.first }.firstOrNull { it !in current.unavailableModels }
    }

    fun require(capability: Capability, chosen: String? = null): String = chosen ?: modelFor(capability)
        ?: throw MediaError(MediaProblem.NOT_SUPPORTED, "등록한 서버에 '${capability.label}' 모델이 없습니다. 설정에서 이 기능을 가진 서버를 추가하거나 모델을 정해 주세요.")

    /** Draws and stores the pictures. [onNote] hears about settings the model did not accept. */
    suspend fun draw(
        request: ImageRequest, conversationId: Long? = null, feature: String = "이미지 만들기", onNote: suspend (String) -> Unit = {}
    ): List<LibraryItem> {
        val result = logged(request.model, feature, { it.costUsd }) { client.draw(request) }
        result.notes.forEach { onNote(it) }
        val stamp = SimpleDateFormat("MMdd-HHmmss", Locale.US).format(Date())
        return result.images.mapIndexed { index, image ->
            library.create(
                name = "그림 $stamp${if (result.images.size > 1) "-${index + 1}" else ""}.${image.extension}",
                mime = image.mime, source = feature, model = request.model, prompt = request.prompt, conversationId = conversationId
            ) { it.writeBytes(image.bytes) }
        }
    }

    suspend fun transcribe(model: String, file: java.io.File, mime: String, language: String?, hint: String = ""): Transcript =
        logged(model, "음성 인식", { null }) { client.transcribe(model, file, mime, language, hint) }

    suspend fun speak(request: SpeechRequest): MediaFile = logged(request.model, "음성 합성", { null }) { client.speak(request) }

    suspend fun startVideo(model: String, prompt: String, seconds: Int, size: String, first: MediaFile?): VideoJob =
        logged(model, "영상 만들기", { null }) { client.startVideo(model, prompt, seconds, size, first) }

    suspend fun video(model: String, id: String): VideoJob = client.video(model, id)
    suspend fun downloadVideo(model: String, job: VideoJob, target: java.io.File) = client.downloadVideo(model, job, target)

    /** Turns a short wish into a detailed description; the wish itself when that fails. */
    suspend fun improvePrompt(wish: String, style: ImageStyle, forEdit: Boolean = false): String {
        val answer = ai.complete(
            systemPrompt = "You write prompts for image models. Keep everything the user asked for, including names, numbers and text " +
                "that must appear in the picture (quote it exactly in its own language). Add only what helps: subject, composition, " +
                "light, colours, mood. " + (if (forEdit) "It is a change to an existing picture: say what changes and that everything else stays the same. " else "") +
                "Answer with the prompt only, in English, at most 120 words.",
            messages = listOf(AiMessage(AiRole.USER, wish + if (style.words.isEmpty()) "" else "\nStyle: ${style.words}")),
            options = RequestOptions(feature = "그림 지시문 다듬기")
        )
        return (answer as? AiResult.Success)?.text?.trim()?.trim('"')?.takeIf { it.length in 10..2_000 } ?: plainPrompt(wish, style)
    }

    fun plainPrompt(wish: String, style: ImageStyle): String =
        if (style.words.isEmpty()) wish else "$wish\n\nStyle: ${style.words}"

    /** What a picture shows, through the model chosen for looking at pictures. */
    suspend fun describe(image: MediaFile, question: String): String {
        val answer = ai.complete(
            systemPrompt = "사진이나 영상 장면을 보고 묻는 것에만 한국어로 답합니다. 보이지 않는 것을 지어내지 않습니다.",
            messages = listOf(AiMessage(AiRole.USER, question, listOf(AiImage(image.mime, Base64.getEncoder().encodeToString(image.bytes))))),
            model = settings.state.value.routing.modelFor(Capability.VISION),
            options = RequestOptions(feature = "이미지 분석")
        )
        return when (answer) {
            is AiResult.Success -> answer.text.trim()
            is AiResult.Failure -> throw MediaError(MediaProblem.SERVER, answer.error.userMessage)
        }
    }

    private suspend fun <T> logged(model: String, feature: String, cost: (T) -> Double?, run: suspend () -> T): T {
        usage.overBudget()?.let { throw MediaError(MediaProblem.CREDIT, it.userMessage) }
        val started = System.currentTimeMillis()
        suspend fun log(ok: Boolean, costUsd: Double?, error: String?) = usage.log(
            UsageEntry(at = started, model = model, feature = feature, costUsd = costUsd, durationMs = System.currentTimeMillis() - started, ok = ok, error = error)
        )
        try {
            val result = run()
            log(true, cost(result), null)
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (e: MediaError) {
            log(false, null, e.problem.name)
            throw e
        }
    }
}
