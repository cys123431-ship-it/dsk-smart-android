package com.dskapp.data.ai

import com.dskapp.data.usage.UsageSummary

/** What the next message will roughly cost and take, shown before it is sent. */
data class SendEstimate(
    val inputTokens: Int,
    val costUsd: Double? = null,
    val seconds: Int? = null,
    val warning: String? = null
) {
    val text: String
        get() = buildList {
            add("입력 약 ${"%,d".format(java.util.Locale.US, inputTokens)}토큰")
            seconds?.let { add("이 모델 평균 ${it}초") }
            costUsd?.let { add("약 " + String.format(java.util.Locale.US, if (it < 0.01) "$%.4f" else "$%.2f", it)) }
        }.joinToString(" · ")
}

object SendEstimator {

    fun estimate(
        inputTokens: Int,
        request: String,
        maxOutputTokens: Int,
        autoContinue: Boolean,
        info: ModelInfo?,
        stats: UsageSummary?,
        cost: (input: Int, output: Int) -> Double?
    ): SendEstimate {
        val perAnswer = minOf(maxOutputTokens, info?.maxOutputTokens ?: Int.MAX_VALUE)
        val asked = askedTokens(request)
        val answered = (stats?.requests ?: 0) - (stats?.failures ?: 0)
        val usual = stats?.takeIf { answered >= MIN_SAMPLES }?.let { (it.completionTokens / answered).toInt() }
        val output = asked ?: usual
        val speed = stats?.tokensPerSecond?.takeIf { it > 0 && answered >= MIN_SAMPLES }
        val context = info?.contextTokens
        val warning = when {
            context != null && inputTokens >= context ->
                "대화와 첨부가 이 모델의 입력 한도(${short(context)}토큰)를 넘을 것 같습니다. 새 대화를 시작하거나 입력이 큰 모델을 골라 주세요."
            asked != null && asked > perAnswer && autoContinue ->
                "부탁한 분량이 답변 한 번의 한도(${short(perAnswer)}토큰)보다 깁니다. 자동 이어쓰기로 나눠 받으며 그만큼 비용이 늘어납니다."
            asked != null && asked > perAnswer ->
                "부탁한 분량이 답변 한 번의 한도(${short(perAnswer)}토큰)보다 길어 중간에 끊길 수 있습니다. 설정에서 자동 이어쓰기를 켜 주세요."
            context != null && inputTokens + minOf(output ?: 0, perAnswer) > context ->
                "대화가 길어 답변할 자리가 모자랄 수 있습니다 (입력 한도 ${short(context)}토큰)."
            else -> null
        }
        return SendEstimate(
            inputTokens = inputTokens,
            costUsd = output?.let { cost(inputTokens, it) },
            seconds = if (speed != null && output != null) (output / speed).toInt().coerceAtLeast(1) else null,
            warning = warning
        )
    }

    /** "3만 자", "5,000자 이상", "A4 20쪽 분량": the length the user asks for, in tokens. */
    fun askedTokens(request: String): Int? = LENGTH.findAll(request).mapNotNull { match ->
        val (number, unit, kind) = match.destructured
        val value = number.replace(",", "").toDoubleOrNull() ?: return@mapNotNull null
        val count = value * when (unit) {
            "만" -> 10_000
            "천" -> 1_000
            else -> 1
        }
        val characters = when (kind) {
            "단어" -> count * 3
            "쪽", "페이지" -> count * CHARS_PER_PAGE
            else -> count
        }
        (characters / CHARS_PER_TOKEN).takeIf { it in 1.0..MAX_ASKED }?.toInt()
    }.maxOrNull()

    private fun short(tokens: Int): String = if (tokens >= 1000) "${tokens / 1000}K" else tokens.toString()

    // "3쪽을 요약" names the source, not the answer; only a wanted amount counts for pages.
    private val LENGTH = Regex(
        "(\\d[\\d,]*(?:\\.\\d+)?)\\s*(만|천)?\\s*(글자|자|단어|(?:쪽|페이지)(?=\\s*(?:분량|이상|정도|짜리|로 |으로 )))(?![가-힣]*리 )"
    )
    private const val CHARS_PER_TOKEN = 1.5
    private const val CHARS_PER_PAGE = 1_000
    private const val MAX_ASKED = 3_000_000.0
    private const val MIN_SAMPLES = 2
}
