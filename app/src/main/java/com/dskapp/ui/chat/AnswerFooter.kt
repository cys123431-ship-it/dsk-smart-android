package com.dskapp.ui.chat

import android.content.ClipData
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import com.dskapp.data.ai.ReasoningEffort
import com.dskapp.data.ai.userText
import com.dskapp.data.chat.AnswerMeta
import com.dskapp.data.settings.ServerPresets
import java.util.Locale
import kotlinx.coroutines.launch

/** "입력 1,234 · 출력 567 (추론 120) 토큰 · 12.3초 · 약 $0.0123 · 추론 high" ; null when there is nothing to show. */
fun answerFooterText(
    promptTokens: Int?,
    completionTokens: Int?,
    meta: AnswerMeta?
): String? {
    val parts = mutableListOf<String>()

    val tokenParts = mutableListOf<String>()
    promptTokens?.let { tokenParts += "입력 ${formatInt(it)}" }
    completionTokens?.let { tokenParts += "출력 ${formatInt(it)}" }
    val reasoningTokens = meta?.reasoningTokens
    if (completionTokens != null && reasoningTokens != null) {
        tokenParts[tokenParts.lastIndex] = tokenParts.last() + " (추론 ${formatInt(reasoningTokens)})"
    }
    if (tokenParts.isNotEmpty()) {
        tokenParts[tokenParts.lastIndex] = tokenParts.last() + " 토큰"
        parts += tokenParts.joinToString(" · ")
    }

    val durationMs = meta?.durationMs ?: 0
    if (durationMs > 0) {
        parts += formatDuration(durationMs)
    }

    meta?.costUsd?.let { cost ->
        parts += "약 ${formatCost(cost)}"
    }

    meta?.effortSent
        ?.let { ReasoningEffort.fromWire(it) }
        ?.let { parts += "추론 ${it.label}" }

    meta?.insteadOf?.let { asked ->
        // Silence here would let an answer pass as the chosen model's.
        val answered = ServerPresets.shortName(meta.model)
        parts += if (asked == ServerPresets.AUTO_MODEL) "자동으로 고른 모델 $answered"
        else "${ServerPresets.shortName(asked)} 대신 $answered"
    }

    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

/** All details, one "이름: 값" per line, for the details dialog and for copying. */
fun answerDetailsText(
    promptTokens: Int?,
    completionTokens: Int?,
    meta: AnswerMeta
): String {
    val lines = mutableListOf<String>()

    val modelName = ServerPresets.shortName(meta.model)
    if (modelName.isNotBlank()) {
        lines += "모델: $modelName"
    }
    meta.insteadOf?.let { lines += "처음 고른 모델: ${ServerPresets.shortName(it)}" }

    lines += "종료 사유: ${meta.stopReason.userText}"

    meta.providerReason?.takeIf { it.isNotBlank() }?.let {
        lines += "제공업체가 보낸 종료 값: $it"
    }

    meta.firstTokenMs?.let {
        lines += "첫 글자까지 걸린 시간: ${formatDuration(it)}"
    }

    if (meta.durationMs > 0) {
        lines += "전체 시간: ${formatDuration(meta.durationMs)}"
    }

    promptTokens?.let {
        lines += "입력 토큰: ${formatInt(it)}"
    }
    completionTokens?.let {
        lines += "출력 토큰: ${formatInt(it)}"
    }
    meta.reasoningTokens?.let {
        lines += "추론 토큰: ${formatInt(it)}"
    }

    if (meta.maxTokens > 0) {
        val note = if (meta.limitedByServer) " — 서버 한도에 맞춰 낮춤" else ""
        lines += "요청한 최대 출력 토큰: ${formatInt(meta.maxTokens)}$note"
    }

    lines += "이어쓰기 횟수: ${meta.continues}회"
    lines += "받은 글자 수: ${formatInt(meta.receivedChars)}"
    lines += "저장한 글자 수: ${formatInt(meta.storedChars)}"
    lines += effortDetail(meta)

    meta.costUsd?.let {
        lines += "예상 비용: ${formatCost(it)}"
    }

    return lines.joinToString("\n")
}

@Composable
fun StopNotice(
    meta: AnswerMeta,
    canContinue: Boolean,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = meta.stopReason.userText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (canContinue) {
            TextButton(
                onClick = onContinue,
                modifier = Modifier.heightIn(min = 40.dp)
            ) {
                Text("이어쓰기")
            }
        }
    }
}

@Composable
fun AnswerDetailsDialog(
    promptTokens: Int?,
    completionTokens: Int?,
    meta: AnswerMeta,
    onDismiss: () -> Unit
) {
    val details = answerDetailsText(promptTokens, completionTokens, meta)
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("답변 정보") },
        text = {
            SelectionContainer {
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(
                            ClipEntry(ClipData.newPlainText("답변 정보", details))
                        )
                    }
                }
            ) {
                Text("복사")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("닫기")
            }
        }
    )
}

private fun effortDetail(meta: AnswerMeta): String {
    val sentWire = meta.effortSent
        ?: return "추론 단계: 보내지 않음 (서버 기본값)"

    val sent = ReasoningEffort.fromWire(sentWire)
    val sentLabel = sent?.label ?: sentWire
    val confirmedWire = meta.effortConfirmed
    val confirmed = ReasoningEffort.fromWire(confirmedWire)

    return when {
        confirmed != null && confirmed == sent ->
            "추론 단계: $sentLabel (서버 확인됨)"
        confirmedWire != null ->
            "추론 단계: 요청 $sentLabel → 서버 적용 $confirmedWire"
        else ->
            "추론 단계: ${sentLabel}으로 요청함 (서버가 적용 여부를 알려 주지 않음)"
    }
}

private fun formatDuration(ms: Long): String {
    if (ms < 60_000L) {
        return String.format(Locale.US, "%.1f초", ms / 1000.0)
    }
    val totalSeconds = ms / 1000L
    return String.format(Locale.US, "%d분 %d초", totalSeconds / 60L, totalSeconds % 60L)
}

private fun formatInt(value: Int): String = String.format(Locale.US, "%,d", value)

private fun formatCost(value: Double): String = String.format(Locale.US, "\$%.4f", value)

