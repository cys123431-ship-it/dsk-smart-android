package com.dskapp.data.ai

/** Levels a server may accept, from least to most thinking. */
enum class ReasoningEffort(val wire: String, val label: String) {
    NONE("none", "끔"),
    MINIMAL("minimal", "최소"),
    LOW("low", "낮음"),
    MEDIUM("medium", "보통"),
    HIGH("high", "높음"),
    XHIGH("xhigh", "매우 높음"),
    MAX("max", "최대");

    companion object {
        fun fromWire(value: String?): ReasoningEffort? =
            entries.firstOrNull { it.wire.equals(value?.trim(), ignoreCase = true) }
    }
}

/** What the user picked. SERVER_DEFAULT sends nothing; HIGHEST sends the top accepted level. */
enum class EffortChoice(val id: String, val label: String, val effort: ReasoningEffort?) {
    SERVER_DEFAULT("default", "서버 기본", null),
    HIGHEST("highest", "자동 · 가장 높은 단계", null),
    NONE("none", "끔", ReasoningEffort.NONE),
    MINIMAL("minimal", "최소", ReasoningEffort.MINIMAL),
    LOW("low", "낮음", ReasoningEffort.LOW),
    MEDIUM("medium", "보통", ReasoningEffort.MEDIUM),
    HIGH("high", "높음", ReasoningEffort.HIGH),
    XHIGH("xhigh", "매우 높음", ReasoningEffort.XHIGH),
    MAX("max", "최대", ReasoningEffort.MAX);

    companion object {
        fun fromId(id: String?): EffortChoice? = entries.firstOrNull { it.id == id }
    }
}

/** Per-call settings that are not part of the conversation itself. */
data class RequestOptions(
    val effort: EffortChoice = EffortChoice.SERVER_DEFAULT,
    /** What the call is for, as shown in the usage statistics. */
    val feature: String = "대화",
    /** False when this exact model was asked for, e.g. in a comparison or a test. */
    val allowFallback: Boolean = true
)

/** Learned per model. [supported] is null while the server has never told its list. */
data class EffortSupport(
    val supported: Set<ReasoningEffort>? = null,
    val rejected: Set<ReasoningEffort> = emptySet(),
    val parameterRejected: Boolean = false
) {
    fun allows(effort: ReasoningEffort): Boolean =
        (supported == null || effort in supported) && effort !in rejected

    /** "low,high|max|0": supported (or "*" for unknown), rejected, parameter rejected. */
    fun encode(): String = listOf(
        supported?.joinToString(",") { it.wire } ?: UNKNOWN,
        rejected.joinToString(",") { it.wire },
        if (parameterRejected) "1" else "0"
    ).joinToString("|")

    companion object {
        private const val UNKNOWN = "*"

        fun decode(text: String?): EffortSupport {
            val parts = text?.split('|')?.takeIf { it.size == 3 } ?: return EffortSupport()
            fun levels(part: String) = part.split(',').mapNotNull(ReasoningEffort::fromWire).toSet()
            return EffortSupport(
                supported = if (parts[0] == UNKNOWN) null else levels(parts[0]),
                rejected = levels(parts[1]),
                parameterRejected = parts[2] == "1"
            )
        }
    }
}

/** Finds a level the model accepts from the server's own rejections; there is no common API for it. */
object EffortNegotiator {

    private val TOPIC = listOf("reasoning", "effort", "thinking")

    private val LIST_MARKERS = listOf(
        "supported values", "must be one of", "one of", "expected", "allowed values",
        "valid values", "available options", "supported:", "should be"
    )

    private val PARAMETER_MARKERS = listOf(
        "unknown parameter", "unrecognized", "unexpected keyword", "extra inputs", "extra fields",
        "not permitted", "does not support reasoning", "not support reasoning",
        "unsupported parameter", "not supported with this model", "not a reasoning model"
    )

    private val WORD = Regex("[a-z]+")

    /** The level to send, or null to leave the parameter out. */
    fun pick(choice: EffortChoice, support: EffortSupport): ReasoningEffort? {
        if (choice == EffortChoice.SERVER_DEFAULT || support.parameterRejected) return null
        val allowed = ReasoningEffort.entries.filter(support::allows)
        val thinking = allowed.filter { it != ReasoningEffort.NONE }
        val wanted = choice.effort ?: return thinking.lastOrNull()
        return when {
            wanted in allowed -> wanted
            // Less thinking is cheaper than more, so a missing level falls back downwards first.
            else -> thinking.lastOrNull { it < wanted } ?: thinking.firstOrNull { it > wanted }
        }
    }

    /**
     * What a rejection of [sent] teaches, or null when [message] is about something else.
     * The result always differs from [support], so a retry loop built on it must end.
     */
    fun learn(support: EffortSupport, sent: ReasoningEffort, status: Int, message: String): EffortSupport? {
        if (status != 400 && status != 422) return null
        val text = message.lowercase()
        if (TOPIC.none { it in text }) return null

        val listed = levelsAfterMarker(text) - sent
        val learned = when {
            listed.isNotEmpty() -> support.copy(supported = listed, rejected = support.rejected + sent)
            PARAMETER_MARKERS.any { it in text } -> support.copy(parameterRejected = true)
            else -> support.copy(rejected = support.rejected + sent)
        }
        return if (learned == support) support.copy(parameterRejected = true) else learned
    }

    private fun levelsAfterMarker(text: String): Set<ReasoningEffort> {
        val from = LIST_MARKERS.mapNotNull { marker ->
            text.indexOf(marker).takeIf { it >= 0 }?.plus(marker.length)
        }.minOrNull() ?: return emptySet()
        return WORD.findAll(text, from).mapNotNull { ReasoningEffort.fromWire(it.value) }.toSet()
    }
}
