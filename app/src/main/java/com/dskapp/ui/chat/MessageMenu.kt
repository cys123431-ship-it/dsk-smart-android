package com.dskapp.ui.chat

import android.content.ClipData
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** What can be done with one stored message besides copying it. */
class MessageActions(
    val onPin: (Long) -> Unit = {},
    val onExclude: (Long) -> Unit = {},
    val onBranch: (Long) -> Unit = {},
    val onQuote: (String) -> Unit = {},
    val onMakeDocument: (String) -> Unit = {},
    val onSpeechFile: (String) -> Unit = {}
)

@Composable
fun MessageMenu(message: ChatMessage, actions: MessageActions) {
    var open by remember { mutableStateOf(false) }
    var selecting by rememberSaveable(message.id) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Filled.MoreHoriz, "더 보기", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            @Composable
            fun item(text: String, action: () -> Unit) = DropdownMenuItem(text = { Text(text) }, onClick = { open = false; action() })
            item("일부만 골라 복사·질문") { selecting = true }
            item(if (message.isPinned) "고정 풀기" else "문맥에 고정") { actions.onPin(message.id) }
            item(if (message.isExcluded) "문맥에 다시 넣기" else "문맥에서 빼기") { actions.onExclude(message.id) }
            item("여기서 대화 나누기") { actions.onBranch(message.id) }
            if (!message.isUser) {
                item("이 내용으로 문서 만들기") { actions.onMakeDocument(message.content) }
                item("음성 파일로 만들기") { actions.onSpeechFile(message.content) }
            }
        }
    }
    if (selecting) PartDialog(message.content, actions.onQuote) { selecting = false }
}

/** Small line above a message that is treated differently. */
@Composable
fun MessageMarks(message: ChatMessage) {
    val marks = listOfNotNull("📌 문맥에 고정함".takeIf { message.isPinned }, "문맥에서 뺌 — AI에게 보내지 않습니다".takeIf { message.isExcluded })
    if (marks.isNotEmpty()) {
        Text(marks.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The text in a field that only allows marking: unlike a selection on the message, the app can read what is marked. */
@Composable
private fun PartDialog(text: String, onQuote: (String) -> Unit, onDismiss: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(text)) }
    val selection: TextRange = value.selection
    val marked = value.text.substring(selection.min, selection.max)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("일부만 고르기") },
        text = {
            Column {
                Text(
                    "길게 눌러 필요한 부분을 고르세요.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                BasicTextField(
                    value = value,
                    onValueChange = { value = it.copy(text = text) },
                    readOnly = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())
                )
            }
        },
        confirmButton = {
            TextButton(enabled = marked.isNotBlank(), onClick = { onQuote(marked); onDismiss() }) { Text("이 부분 질문하기") }
        },
        dismissButton = {
            TextButton(
                enabled = marked.isNotBlank(),
                onClick = { scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("DSK", marked))) }; onDismiss() }
            ) { Text("복사") }
        }
    )
}
