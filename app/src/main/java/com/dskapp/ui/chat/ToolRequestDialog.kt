package com.dskapp.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** Shows exactly what would be sent. Closing it in any other way than "실행" means no. */
@Composable
fun ToolRequestDialog(request: ToolRequest, onDecide: (ToolDecision) -> Unit) {
    AlertDialog(
        onDismissRequest = { onDecide(ToolDecision.NO) },
        title = { Text("'${request.title}' 을(를) 실행할까요?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("실행하는 곳: ${request.source}")
                request.effect?.let { Text(it, color = MaterialTheme.colorScheme.tertiary) }
                Text("보내는 내용", style = MaterialTheme.typography.labelLarge)
                SelectionContainer {
                    Text(
                        request.args,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState())
                    )
                }
            }
        },
        confirmButton = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { onDecide(ToolDecision.ONCE) }, modifier = Modifier.fillMaxWidth()) { Text("한 번 실행") }
                OutlinedButton(onClick = { onDecide(ToolDecision.THIS_ANSWER) }, modifier = Modifier.fillMaxWidth()) { Text("이 답변에서 계속 허용") }
                if (request.canAllowAlways) {
                    TextButton(onClick = { onDecide(ToolDecision.ALWAYS) }, modifier = Modifier.fillMaxWidth()) { Text("앞으로 묻지 않기") }
                }
                TextButton(onClick = { onDecide(ToolDecision.NO) }, modifier = Modifier.fillMaxWidth()) { Text("실행하지 않기") }
            }
        }
    )
}
