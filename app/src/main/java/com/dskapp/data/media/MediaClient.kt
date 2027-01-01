package com.dskapp.data.media

import com.dskapp.data.ai.ProviderConfig
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** Why a picture, sound or video could not be made, and what helps. */
enum class MediaProblem(val hint: String) {
    NOT_SUPPORTED("이 서버나 모델은 이 기능을 지원하지 않습니다. 다른 모델을 골라 주세요."),
    REFUSED("모델이 내용 때문에 거절했습니다. 표현을 바꿔 다시 시도해 주세요."),
    KEY("API 키가 맞지 않거나 이 기능을 쓸 권한이 없습니다."),
    CREDIT("서버에 남은 금액이나 사용량이 부족합니다."),
    BUSY("요청이 많아 지금은 만들 수 없습니다. 잠시 뒤 다시 시도해 주세요."),
    TOO_LARGE("파일이 서버가 받는 크기보다 큽니다."),
    BAD_REQUEST("서버가 설정을 받아들이지 않았습니다. 크기나 품질을 바꿔 보세요."),
    SERVER("서버에 문제가 생겼습니다. 잠시 뒤 다시 시도하거나 다른 모델을 골라 주세요."),
    NETWORK("서버에 연결할 수 없습니다. 네트워크를 확인해 주세요.");

    val isTemporary: Boolean get() = this == BUSY || this == SERVER || this == NETWORK
}

class MediaError(val problem: MediaProblem, detail: String = "", val status: Int = 0) :
    IOException(listOf(problem.hint, detail.trim()).filter { it.isNotEmpty() }.joinToString(" ").take(500))

class MediaFile(val bytes: ByteArray, val mime: String) {
    val extension: String get() = Companion.extension(mime)

    companion object {
        fun extension(mime: String): String = when (mime.substringBefore(';').lowercase()) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
            "audio/mp4", "audio/aac", "audio/x-m4a" -> "m4a"
            "audio/ogg", "audio/opus" -> "ogg"
            "audio/flac" -> "flac"
            "video/webm" -> "webm"
            "video/mp4" -> "mp4"
            else -> "bin"
        }

        /** Looks at the first bytes; servers often name the wrong type. */
        fun imageMime(bytes: ByteArray): String? {
            fun at(index: Int, text: String) = text.indices.all { bytes.getOrNull(index + it)?.toInt()?.and(0xFF) == text[it].code }
            return when {
                bytes.size > 8 && bytes[0] == 0x89.toByte() && at(1, "PNG") -> "image/png"
                bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
                at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
                at(0, "GIF8") -> "image/gif"
                else -> null
            }
        }
    }
}

data class ImageRequest(
    val model: String,
    val prompt: String,
    /** "1024x1024"; null leaves it to the model. */
    val size: String? = null,
    /** "low", "medium", "high"; null leaves it to the model. */
    val quality: String? = null,
    val count: Int = 1,
    val transparent: Boolean = false,
    /** Pictures to change or to take as examples. */
    val references: List<MediaFile> = emptyList(),
    /** PNG of the size of the first reference; transparent where it may be painted over. */
    val mask: MediaFile? = null
)

data class ImageResult(val images: List<MediaFile>, val costUsd: Double?, val notes: List<String>)

data class SpokenPart(val start: Double, val end: Double, val text: String, val speaker: String? = null)
data class Transcript(val text: String, val parts: List<SpokenPart>, val language: String?)

data class SpeechRequest(
    val model: String,
    val text: String,
    val voice: String,
    val speed: Double = 1.0,
    /** Mood and intonation in words; only some models follow it. */
    val style: String = "",
    val format: String = "mp3"
)

data class VideoJob(val id: String, val status: Status, val progress: Int?, val problem: String?, val url: String? = null) {
    enum class Status { WAITING, RUNNING, DONE, FAILED }
}

/**
 * Pictures, speech and video over the OpenAI-compatible endpoints most routers share. Chat
 * stays with OpenAiCompatibleClient. Something that costs money is asked for once: only a
 * request the server refused outright (400 for a setting it does not know) is sent again.
 */
class MediaClient(
    http: OkHttpClient,
    /** Address and key of the server behind a model key. */
    private val config: (String) -> ProviderConfig
) {
    private val client = http.newBuilder()
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(5, TimeUnit.MINUTES)
        .callTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    // ---------------------------------------------------------------- pictures

    suspend fun draw(request: ImageRequest): ImageResult {
        val server = config(request.model)
        return try {
            if (request.references.isEmpty()) generate(server, request) else edit(server, request)
        } catch (e: MediaError) {
            // Routers such as OpenRouter draw through the chat endpoint instead.
            if (e.status !in setOf(404, 405, 501) || request.mask != null) throw e
            drawByChat(server, request, e)
        }
    }

    private suspend fun generate(server: ProviderConfig, request: ImageRequest): ImageResult {
        val options = imageOptions(request)
        val (answer, dropped) = withoutUnknown(options) { kept ->
            val body = buildJsonObject {
                put("model", server.model)
                put("prompt", request.prompt)
                kept.forEach { (name, value) -> value.toIntOrNull()?.let { put(name, it) } ?: put(name, value) }
            }
            parse(post(server, "images/generations", jsonBody(body)))
        }
        return ImageResult(images(answer), cost(answer), dropped)
    }

    private suspend fun edit(server: ProviderConfig, request: ImageRequest): ImageResult {
        val (answer, dropped) = withoutUnknown(imageOptions(request)) { kept ->
            val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", server.model)
                .addFormDataPart("prompt", request.prompt)
            kept.forEach { (name, value) -> form.addFormDataPart(name, value) }
            val field = if (request.references.size == 1) "image" else "image[]"
            request.references.forEachIndexed { index, file ->
                form.addFormDataPart(field, "image$index.${file.extension}", file.bytes.toRequestBody(file.mime.toMediaType()))
            }
            request.mask?.let { form.addFormDataPart("mask", "mask.png", it.bytes.toRequestBody("image/png".toMediaType())) }
            parse(post(server, "images/edits", form.build()))
        }
        return ImageResult(images(answer), cost(answer), dropped)
    }

    private suspend fun drawByChat(server: ProviderConfig, request: ImageRequest, first: MediaError): ImageResult {
        val wishes = listOfNotNull(
            request.size?.let { "Image size: $it." },
            request.quality?.let { "Quality: $it." },
            "Transparent background.".takeIf { request.transparent }
        ).joinToString(" ")
        val body = buildJsonObject {
            put("model", server.model)
            putJsonArray("modalities") { add("image"); add("text") }
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject { put("type", "text"); put("text", "${request.prompt}\n$wishes".trim()) }
                        request.references.forEach { file ->
                            addJsonObject {
                                put("type", "image_url")
                                putJsonObject("image_url") { put("url", "data:${file.mime};base64,${Base64.getEncoder().encodeToString(file.bytes)}") }
                            }
                        }
                    }
                }
            }
        }
        val all = mutableListOf<MediaFile>()
        var spent: Double? = null
        for (round in 1..request.count) {
            val answer = try {
                parse(post(server, "chat/completions", jsonBody(body)))
            } catch (e: MediaError) {
                // What is already drawn (and paid for) is kept.
                if (all.isNotEmpty()) break
                throw if (e.status == 404 || e.status == 400) first else e
            }
            val message = ((answer["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject
            val drawn = (message?.get("images") as? JsonArray).orEmpty().mapNotNull { item ->
                val url = ((item as? JsonObject)?.get("image_url") as? JsonObject)?.str("url")
                url?.let { load(it) }
            }
            if (drawn.isEmpty()) {
                if (all.isNotEmpty()) break
                throw MediaError(MediaProblem.NOT_SUPPORTED, message?.str("content").orEmpty().take(200))
            }
            all += drawn
            cost(answer)?.let { spent = (spent ?: 0.0) + it }
        }
        return ImageResult(all, spent, emptyList())
    }

    private fun imageOptions(request: ImageRequest): Map<String, String> = buildMap {
        if (request.count > 1) put("n", request.count.toString())
        request.size?.let { put("size", it) }
        request.quality?.let { put("quality", it) }
        if (request.transparent) put("background", "transparent")
    }

    /**
     * Sends with [options]; when the server answers 400 and names one of them, that one is left
     * out. Nothing was made then, so nothing is paid twice.
     */
    private suspend fun withoutUnknown(
        options: Map<String, String>, send: suspend (Map<String, String>) -> JsonObject
    ): Pair<JsonObject, List<String>> {
        var kept = options
        val dropped = mutableListOf<String>()
        while (true) {
            try {
                return send(kept) to dropped
            } catch (e: MediaError) {
                val named = kept.keys.firstOrNull { e.problem == MediaProblem.BAD_REQUEST && Regex("\\b$it\\b").containsMatchIn(e.message.orEmpty()) }
                    ?: throw e
                kept = kept - named
                dropped += "이 모델은 '${OPTION_NAMES[named] ?: named}' 설정을 받지 않아 빼고 만들었습니다."
            }
        }
    }

    private suspend fun images(answer: JsonObject): List<MediaFile> {
        val made = (answer["data"] as? JsonArray).orEmpty().mapNotNull { item ->
            val picture = item as? JsonObject ?: return@mapNotNull null
            val encoded = picture.str("b64_json")
            if (encoded.isNotEmpty()) decode(encoded) else picture.str("url").takeIf { it.isNotEmpty() }?.let { load(it) }
        }
        if (made.isEmpty()) throw MediaError(MediaProblem.SERVER, "그림이 들어 있지 않은 답을 받았습니다.")
        return made
    }

    private fun decode(encoded: String): MediaFile {
        val bytes = runCatching { Base64.getMimeDecoder().decode(encoded) }.getOrElse { throw MediaError(MediaProblem.SERVER, "깨진 그림을 받았습니다.") }
        return MediaFile(bytes, MediaFile.imageMime(bytes) ?: throw MediaError(MediaProblem.SERVER, "알 수 없는 그림 형식입니다."))
    }

    /** A picture given as a data: address or a link. The key is never sent along. */
    private suspend fun load(url: String): MediaFile {
        if (url.startsWith("data:")) return decode(url.substringAfter("base64,", ""))
        val address = url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw MediaError(MediaProblem.SERVER, "그림 주소가 올바르지 않습니다.")
        val bytes = call(Request.Builder().url(address).build()) { response -> response.limited(MAX_IMAGE_BYTES) }
        return MediaFile(bytes, MediaFile.imageMime(bytes) ?: throw MediaError(MediaProblem.SERVER, "알 수 없는 그림 형식입니다."))
    }

    // ---------------------------------------------------------------- speech

    /** [file] must be under the server's limit, usually 25 MB. */
    suspend fun transcribe(model: String, file: File, mime: String, language: String?, hint: String = ""): Transcript {
        val server = config(model)
        suspend fun ask(format: String, withTimes: Boolean): JsonObject {
            val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("model", server.model)
                .addFormDataPart("file", "audio.${MediaFile.extension(mime)}", file.asRequestBody(mime.toMediaType()))
                .addFormDataPart("response_format", format)
            if (!language.isNullOrBlank()) form.addFormDataPart("language", language)
            if (hint.isNotBlank()) form.addFormDataPart("prompt", hint.takeLast(800))
            if (withTimes) form.addFormDataPart("timestamp_granularities[]", "segment")
            if (format == "diarized_json") form.addFormDataPart("chunking_strategy", "auto")
            return parse(post(server, "audio/transcriptions", form.build()))
        }
        val formats = if ("diarize" in server.model) listOf("diarized_json" to false, "json" to false) else listOf("verbose_json" to true, "json" to false)
        var last: MediaError? = null
        for ((format, times) in formats) {
            try {
                return transcript(ask(format, times))
            } catch (e: MediaError) {
                if (e.problem != MediaProblem.BAD_REQUEST) throw e
                last = e
            }
        }
        throw last ?: MediaError(MediaProblem.SERVER)
    }

    private fun transcript(answer: JsonObject): Transcript {
        val parts = (answer["segments"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
            SpokenPart(it.number("start") ?: 0.0, it.number("end") ?: 0.0, it.str("text").trim(), it.str("speaker").ifBlank { null })
        }.filter { it.text.isNotEmpty() }
        val text = answer.str("text").trim().ifEmpty { parts.joinToString(" ") { it.text } }
        return Transcript(text, parts, answer.str("language").ifBlank { null })
    }

    /** [SpeechRequest.text] at most about 4,000 characters; longer texts are spoken in pieces. */
    suspend fun speak(request: SpeechRequest): MediaFile {
        val server = config(request.model)
        val body = buildJsonObject {
            put("model", server.model)
            put("input", request.text)
            put("voice", request.voice)
            put("response_format", request.format)
            if (request.speed != 1.0) put("speed", request.speed)
            if (request.style.isNotBlank()) put("instructions", request.style)
        }
        return post(server, "audio/speech", jsonBody(body)) { response ->
            val type = response.body?.contentType()
            if (type?.subtype == "json") throw MediaError(MediaProblem.SERVER, response.body?.string().orEmpty().take(200))
            val bytes = response.limited(MAX_AUDIO_BYTES)
            if (bytes.isEmpty()) throw MediaError(MediaProblem.SERVER, "빈 소리 파일을 받았습니다.")
            MediaFile(bytes, if (request.format == "wav") "audio/wav" else "audio/mpeg")
        }
    }

    // ---------------------------------------------------------------- video

    suspend fun startVideo(model: String, prompt: String, seconds: Int, size: String, first: MediaFile?): VideoJob {
        val server = config(model)
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", server.model)
            .addFormDataPart("prompt", prompt)
            .addFormDataPart("seconds", seconds.toString())
            .addFormDataPart("size", size)
        first?.let { form.addFormDataPart("input_reference", "first.${it.extension}", it.bytes.toRequestBody(it.mime.toMediaType())) }
        return videoJob(parse(post(server, "videos", form.build())))
    }

    suspend fun video(model: String, id: String): VideoJob {
        val server = config(model)
        return videoJob(parse(call(base(server, "videos/${id.safeId()}").build()) { it.limited(1_000_000) }))
    }

    suspend fun downloadVideo(model: String, job: VideoJob, target: File) {
        val server = config(model)
        val request = job.url?.toHttpUrlOrNull()?.takeIf { it.isHttps }?.let { Request.Builder().url(it).build() }
            ?: base(server, "videos/${job.id.safeId()}/content").build()
        call(request) { response ->
            val body = response.body ?: throw MediaError(MediaProblem.SERVER, "빈 영상을 받았습니다.")
            val expected = body.contentLength()
            val written = target.outputStream().use { body.byteStream().copyTo(it) }
            if (expected >= 0 && written != expected) throw MediaError(MediaProblem.NETWORK, "영상을 끝까지 받지 못했습니다.")
        }
    }

    private fun videoJob(answer: JsonObject): VideoJob {
        val status = when (answer.str("status").lowercase()) {
            "queued", "pending", "created" -> VideoJob.Status.WAITING
            "completed", "succeeded", "success" -> VideoJob.Status.DONE
            "failed", "cancelled", "canceled", "expired", "error" -> VideoJob.Status.FAILED
            else -> VideoJob.Status.RUNNING
        }
        val id = answer.str("id").ifBlank { throw MediaError(MediaProblem.NOT_SUPPORTED, "작업 번호를 받지 못했습니다.") }
        return VideoJob(
            id, status, answer.number("progress")?.toInt(),
            (answer["error"] as? JsonObject)?.str("message")?.ifBlank { null },
            answer.str("url").ifBlank { answer.str("video_url") }.ifBlank { null }
        )
    }

    // ---------------------------------------------------------------- transport

    private suspend fun post(server: ProviderConfig, path: String, body: RequestBody): ByteArray =
        post(server, path, body) { it.limited(MAX_JSON_BYTES) }

    private suspend fun <T> post(server: ProviderConfig, path: String, body: RequestBody, read: (Response) -> T): T =
        call(base(server, path).post(body).build(), read)

    private fun base(server: ProviderConfig, path: String): Request.Builder {
        if (!server.isComplete) throw MediaError(MediaProblem.KEY, "설정에서 서버와 모델을 먼저 정해 주세요.")
        return Request.Builder().url(server.endpoint(path)).apply {
            if (server.apiKey.isNotBlank()) header("Authorization", "Bearer ${server.apiKey}")
        }
    }

    /** Cancelling the coroutine ends the request. */
    private suspend fun <T> call(request: Request, read: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
        val call = client.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (waiting.isActive) waiting.resumeWithException(MediaError(MediaProblem.NETWORK))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw explain(it.code, runCatching { it.peekBody(20_000).string() }.getOrDefault(""))
                        read(it)
                    }
                }
                if (!waiting.isActive) return
                result.fold(
                    onSuccess = { waiting.resumeWith(Result.success(it)) },
                    onFailure = { waiting.resumeWithException(it as? MediaError ?: MediaError(MediaProblem.NETWORK, "받는 도중에 끊겼습니다.")) }
                )
            }
        })
    }

    private fun explain(code: Int, body: String): MediaError {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val error = root?.get("error")
        val message = when (error) {
            is JsonObject -> error.str("message")
            is JsonPrimitive -> error.contentOrNull.orEmpty()
            else -> root?.str("message").orEmpty()
        }
        return MediaError(classify(code, message + " " + ((error as? JsonObject)?.str("code").orEmpty())), message.take(300), code)
    }

    private fun parse(bytes: ByteArray): JsonObject =
        runCatching { json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull()
            ?: throw MediaError(MediaProblem.SERVER, "알아볼 수 없는 답을 받았습니다.")

    private fun Response.limited(max: Long): ByteArray {
        val source = body?.source() ?: return ByteArray(0)
        source.request(max + 1)
        if (source.buffer.size > max) throw MediaError(MediaProblem.TOO_LARGE, "받은 파일이 너무 큽니다.")
        return source.readByteArray()
    }

    private fun cost(answer: JsonObject): Double? = (answer["usage"] as? JsonObject)?.number("cost")

    private fun jsonBody(body: JsonElement): RequestBody = body.toString().toRequestBody("application/json".toMediaType())
    private fun JsonObject.str(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.number(name: String): Double? = (this[name] as? JsonPrimitive)?.let { it.doubleOrNull ?: it.longOrNull?.toDouble() }
    private fun String.safeId(): String = also { require(it.matches(Regex("[A-Za-z0-9_.:-]{1,200}"))) { "잘못된 작업 번호입니다." } }

    companion object {
        private const val MAX_IMAGE_BYTES = 60_000_000L
        private const val MAX_AUDIO_BYTES = 120_000_000L
        private const val MAX_JSON_BYTES = 150_000_000L
        private val OPTION_NAMES = mapOf("n" to "개수", "size" to "크기", "quality" to "품질", "background" to "투명 배경")

        fun classify(code: Int, message: String): MediaProblem {
            val text = message.lowercase()
            val refused = listOf("content_policy", "content policy", "safety", "moderation", "not allowed by", "sensitive").any { it in text }
            return when {
                refused -> MediaProblem.REFUSED
                code == 402 || "insufficient" in text || "quota" in text || "billing" in text || "credit" in text -> MediaProblem.CREDIT
                code == 401 || code == 403 -> MediaProblem.KEY
                code == 404 || code == 405 || code == 501 -> MediaProblem.NOT_SUPPORTED
                code == 413 -> MediaProblem.TOO_LARGE
                code == 429 -> MediaProblem.BUSY
                code == 400 || code == 422 -> MediaProblem.BAD_REQUEST
                else -> MediaProblem.SERVER
            }
        }
    }
}
