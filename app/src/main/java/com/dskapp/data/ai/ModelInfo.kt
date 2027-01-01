package com.dskapp.data.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** What a model can do. Inputs and outputs are kept apart: seeing a picture is not drawing one. */
@Serializable
enum class Capability(val label: String) {
    CHAT("대화"),
    REASONING("추론"),
    TOOLS("도구 호출"),
    VISION("이미지 보기"),
    AUDIO_IN("소리 듣기"),
    VIDEO_IN("영상 보기"),
    FILE_IN("문서 받기"),
    OCR("문서 글자 읽기"),
    IMAGE_GEN("이미지 만들기"),
    IMAGE_EDIT("이미지 고치기"),
    TRANSCRIBE("음성을 글로"),
    SPEECH("글을 음성으로"),
    VIDEO_GEN("영상 만들기"),
    MUSIC("음악 만들기"),
    EMBEDDING("검색용 벡터")
}

/** Where a capability or limit was learned, weakest first. */
@Serializable
enum class InfoSource(val label: String) {
    NAME("이름으로 추정"),
    PUBLIC("공개 모델 정보"),
    SERVER("서버가 알려 줌"),
    TESTED("직접 시험함")
}

@Serializable
data class ModelInfo(
    val id: String,
    val caps: Set<Capability> = emptySet(),
    val source: InfoSource = InfoSource.NAME,
    val contextTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    /** USD per one million tokens, as the server itself states it. */
    val priceIn: Double? = null,
    val priceOut: Double? = null,
    /** Results of tests the user started; they win over every other source. */
    val tested: Map<Capability, Boolean> = emptyMap(),
    /** 0-100 from the public catalogue, for choosing by quality. */
    val quality: Int? = null
) {
    val isFree: Boolean get() = (priceIn == 0.0 && priceOut == 0.0) || id.endsWith(":free")

    fun can(capability: Capability): Boolean = tested[capability] ?: (capability in caps)

    fun sourceOf(capability: Capability): InfoSource =
        if (capability in tested) InfoSource.TESTED else source

    val allCaps: List<Capability> get() = Capability.entries.filter(::can)
}

/** Works out a [ModelInfo] from whatever a provider's /models entry contains. */
object ModelInspector {

    fun inspect(entry: ModelEntry): ModelInfo {
        val meta = entry.meta
        val declared = meta?.let(::declaredCaps).orEmpty()
        val caps = if (declared.isEmpty()) capsFromName(entry.id) else declared
        return ModelInfo(
            id = entry.id,
            caps = caps,
            source = if (declared.isEmpty()) InfoSource.NAME else InfoSource.SERVER,
            contextTokens = meta?.let(::contextOf),
            maxOutputTokens = meta?.let(::outputOf),
            priceIn = meta?.let { price(it, INPUT_PRICES) },
            priceOut = meta?.let { price(it, OUTPUT_PRICES) },
            quality = meta?.let(::qualityOf)
        )
    }

    /**
     * Fills what the server left open from the same model in a public catalogue. Prices are
     * never taken over: another provider's price says nothing about this one.
     */
    fun enrich(info: ModelInfo, catalogue: Map<String, ModelInfo>): ModelInfo {
        val known = publicKeys(info.id).firstNotNullOfOrNull { catalogue[it] } ?: return info
        val fromServer = info.source == InfoSource.SERVER
        // A chat-only model stays one: a picture model must not be hidden by a namesake.
        val mismatch = Capability.CHAT in known.caps && Capability.CHAT !in info.caps
        return info.copy(
            caps = if (fromServer || mismatch) info.caps else known.caps,
            source = if (fromServer || mismatch) info.source else InfoSource.PUBLIC,
            contextTokens = info.contextTokens ?: known.contextTokens.takeUnless { mismatch },
            maxOutputTokens = info.maxOutputTokens ?: known.maxOutputTokens.takeUnless { mismatch },
            quality = info.quality ?: known.quality
        )
    }

    fun catalogue(entries: List<ModelEntry>): Map<String, ModelInfo> = buildMap {
        for (entry in entries) {
            if (':' in entry.id) continue // ":free", ":batch"... repeat the plain entry
            val info = inspect(entry).copy(source = InfoSource.PUBLIC, priceIn = null, priceOut = null)
            put(normalize(entry.id), info)
        }
    }

    /** "zai-org/GLM-5.4:relay" and "z-ai/glm-5.4" are the same model. */
    fun normalize(id: String): String =
        id.substringAfterLast('/').substringBefore(':').lowercase().replace('_', '-')

    /** The exact name first, then without the build suffixes providers add. */
    private fun publicKeys(id: String): List<String> {
        val name = normalize(id)
        return listOf(name, name.replace(BUILD_SUFFIX, "")).distinct()
    }

    // ---------------------------------------------------------------- provider metadata

    private fun declaredCaps(meta: JsonObject): Set<Capability> {
        val inputs = mutableSetOf<String>()
        val outputs = mutableSetOf<String>()
        listOfNotNull(meta, meta["architecture"] as? JsonObject).forEach { part ->
            inputs += words(part["input_modalities"])
            outputs += words(part["output_modalities"])
        }
        ((meta["architecture"] as? JsonObject)?.get("modality") as? JsonPrimitive)?.content
            ?.takeIf { "->" in it && inputs.isEmpty() }?.let {
                inputs += it.substringBefore("->").split('+').map(String::trim)
                outputs += it.substringAfter("->").split('+').map(String::trim)
            }
        val tags = KIND_KEYS.flatMap { words(meta[it]) }.toSet()
        val parameters = words(meta["supported_parameters"]) + words(meta["supported_features"])

        val found = mutableSetOf<Capability>()
        if ("text" in outputs) {
            found += if (inputs.isNotEmpty() && "text" !in inputs && "audio" in inputs) {
                Capability.TRANSCRIBE
            } else {
                Capability.CHAT
            }
        }
        if ("image" in outputs) found += Capability.IMAGE_GEN
        if ("image" in outputs && "image" in inputs) found += Capability.IMAGE_EDIT
        if ("video" in outputs) found += Capability.VIDEO_GEN
        if ("audio" in outputs || "speech" in outputs) found += Capability.SPEECH
        if ("transcription" in outputs) found += Capability.TRANSCRIBE
        if ("embeddings" in outputs) found += Capability.EMBEDDING
        for ((capability, markers) in TAGS) {
            if (tags.any { tag -> markers.any { it in tag } }) found += capability
        }
        if (Capability.CHAT in found) {
            if ("image" in inputs) found += Capability.VISION
            if ("audio" in inputs) found += Capability.AUDIO_IN
            if ("video" in inputs) found += Capability.VIDEO_IN
            if ("file" in inputs) found += Capability.FILE_IN
            if (parameters.any { "reasoning" in it || "thinking" in it }) found += Capability.REASONING
            if (parameters.any { it == "tools" || "function" in it }) found += Capability.TOOLS
        }
        // "vision" alone describes an input of a chat model, not a kind of model.
        if (found.isNotEmpty() && found.all { it in CHAT_TRAITS }) found += Capability.CHAT
        return found
    }

    /** Strings of a value: a plain string, a list, or the keys set to true. */
    private fun words(value: JsonElement?): Set<String> = when (value) {
        is JsonPrimitive -> if (value.isString) setOf(value.content.lowercase()) else emptySet()
        is JsonArray -> value.flatMap { words(it) }.toSet()
        is JsonObject -> value.filterValues { (it as? JsonPrimitive)?.booleanOrNull == true }
            .keys.map { it.lowercase() }.toSet()
        null -> emptySet()
    }

    private fun contextOf(meta: JsonObject): Int? = CONTEXT_KEYS.firstNotNullOfOrNull { number(meta[it])?.toInt() }

    private fun outputOf(meta: JsonObject): Int? =
        OUTPUT_KEYS.firstNotNullOfOrNull { number(meta[it])?.toInt() }
            ?: number((meta["top_provider"] as? JsonObject)?.get("max_completion_tokens"))?.toInt()

    private fun qualityOf(meta: JsonObject): Int? {
        val scores = (meta["benchmarks"] as? JsonObject)?.get("artificial_analysis") as? JsonObject
        return number(scores?.get("intelligence_index"))?.toInt()?.coerceIn(0, 100)
    }

    /** Providers quote per token ("0.0000003"), per million (0.3) or under LiteLLM's names. */
    private fun price(meta: JsonObject, names: List<String>): Double? {
        val pricing = meta["pricing"] as? JsonObject
        val raw = names.firstNotNullOfOrNull { number(pricing?.get(it)) }
        if (raw != null) {
            // Nobody sells a million tokens for less than a hundredth of a cent.
            return if (raw > 0 && raw < PER_TOKEN_BELOW) raw * 1_000_000 else raw.takeIf { it >= 0 }
        }
        return names.firstNotNullOfOrNull { number(meta["${it}_cost_per_token"]) }
            ?.takeIf { it >= 0 }?.times(1_000_000)
    }

    private fun number(value: JsonElement?): Double? =
        (value as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }

    // ---------------------------------------------------------------- names

    /** A guess for servers that only list ids. Shown to the user as a guess. */
    fun capsFromName(id: String): Set<Capability> {
        val name = id.substringAfterLast('/').lowercase()
        for ((capability, pattern) in NAME_KINDS) {
            if (pattern.containsMatchIn(name)) {
                return if (capability == Capability.IMAGE_GEN && "edit" in name) {
                    setOf(Capability.IMAGE_GEN, Capability.IMAGE_EDIT)
                } else {
                    setOf(capability)
                }
            }
        }
        if (!ModelCatalog.isChatModel(id)) return emptySet()
        return buildSet {
            add(Capability.CHAT)
            if (NAME_VISION.containsMatchIn(name)) add(Capability.VISION)
            if (NAME_REASONING.containsMatchIn(name)) add(Capability.REASONING)
        }
    }

    private val BUILD_SUFFIX = Regex("-(?:fp8|fp16|int4|int8|awq|gptq|gguf|nvfp4|bf16|turbo|fast)$")

    private val KIND_KEYS = listOf(
        "type", "task", "tasks", "model_type", "category", "mode", "modalities", "capabilities",
        "pipeline_tag", "supported_endpoints", "endpoints", "endpoint", "kind"
    )

    private val CHAT_TRAITS = setOf(
        Capability.REASONING, Capability.TOOLS, Capability.VISION,
        Capability.AUDIO_IN, Capability.VIDEO_IN, Capability.FILE_IN
    )

    private val TAGS = listOf(
        Capability.CHAT to listOf("chat", "completion", "text-generation", "conversational", "responses", "image-text-to-text"),
        Capability.VISION to listOf("vision", "image-text-to-text", "image_input"),
        Capability.REASONING to listOf("reasoning", "thinking"),
        Capability.TOOLS to listOf("function_call", "function-call", "tool"),
        Capability.IMAGE_GEN to listOf("image_generation", "image-generation", "text-to-image", "images/generations"),
        Capability.IMAGE_EDIT to listOf("image-to-image", "image_edit", "images/edits"),
        Capability.TRANSCRIBE to listOf("transcri", "speech-to-text", "automatic-speech-recognition", "asr"),
        Capability.SPEECH to listOf("text-to-speech", "audio_speech", "audio/speech", "tts"),
        Capability.VIDEO_GEN to listOf("text-to-video", "video_generation", "image-to-video"),
        Capability.MUSIC to listOf("text-to-audio", "music"),
        Capability.EMBEDDING to listOf("embed", "feature-extraction"),
        Capability.OCR to listOf("ocr")
    )

    private val CONTEXT_KEYS = listOf(
        "context_length", "context_window", "max_context_length", "max_model_len", "max_input_tokens", "context_size"
    )
    private val OUTPUT_KEYS = listOf("max_completion_tokens", "max_output_tokens", "max_output_length")
    private val INPUT_PRICES = listOf("prompt", "input")
    private val OUTPUT_PRICES = listOf("completion", "output")
    private const val PER_TOKEN_BELOW = 0.0001

    private val NAME_KINDS = listOf(
        Capability.EMBEDDING to Regex("embed|bge-|gte-|(^|-)e5-|colbert|colqwen|colpali|siglip|splade|sparse"),
        Capability.TRANSCRIBE to Regex("whisper|parakeet|transcri|(^|-)asr|canary-|voxtral"),
        Capability.SPEECH to Regex("(^|-)tts|kokoro|(^|-)speech-|orpheus|xtts|chatterbox"),
        Capability.VIDEO_GEN to Regex("^sora|^veo|(^|-)t2v|(^|-)i2v|text-to-video|^kling|hailuo|^wan-?\\d|seedance"),
        Capability.MUSIC to Regex("musicgen|^lyria|^suno|^udio|music-"),
        Capability.IMAGE_GEN to Regex(
            "gpt-image|dall-?e|^imagen|stable-diffusion|^sdxl|^flux|seedream|qwen-image|z-image|recraft|ideogram|hidream|-image(-|$)"
        ),
        Capability.OCR to Regex("ocr|^docling")
    )
    private val NAME_VISION = Regex(
        "(^|[-_.])vl([-_.]|$)|vision|gpt-(?:4o|4\\.1|[5-9])|^o[34]|gemini|claude|gemma-[3-9]|pixtral|llava|omni|internvl|kimi-k(?:2\\.[5-9]|[3-9])"
    )
    private val NAME_REASONING = Regex(
        "^o[1-9]|gpt-(?:oss|[5-9])|deepseek-(?:r|v[3-9])|glm-(?:4\\.[5-9]|[5-9])|qwen[3-9]|kimi-k|thinking|reason|claude|gemini|magistral|grok|gemma-[4-9]|nemotron"
    )
}
