package com.dskapp.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.settings.Role
import com.dskapp.data.settings.RoleStore
import com.dskapp.di.ServiceLocator
import com.dskapp.data.ai.EffortChoice
import com.dskapp.data.chat.AnswerDetail
import com.dskapp.data.chat.ConversationOptions
import com.dskapp.ui.components.EffortPicker
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ThreadOptionsSheet(
    options: ConversationOptions,
    defaultEffort: EffortChoice,
    defaultMaxTokens: Int,
    onChange: (ConversationOptions) -> Unit,
    onModel: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Keep the draft text local so chip changes do not overwrite what the user is typing.
    var instructions by rememberSaveable(options.instructions) {
        mutableStateOf(options.instructions)
    }

    fun saveInstructions() {
        if (instructions != options.instructions) {
            onChange(options.copy(instructions = instructions))
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            saveInstructions()
            onDismiss()
        },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "이 대화 설정",
                style = MaterialTheme.typography.titleLarge
            )
            Text(
                text = "여기서 고른 값은 이 대화에만 적용됩니다. 다른 대화와 앱 기본값은 바뀌지 않습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            RoleChoice(options) { role ->
                instructions = role.instructions
                onChange(
                    options.copy(instructions = role.instructions, effort = role.effort, detail = role.detail, useTools = role.useTools)
                )
                onModel(role.model)
            }

            Text(
                text = "추론 단계",
                style = MaterialTheme.typography.titleMedium
            )
            EffortPicker(
                selected = EffortChoice.fromId(options.effort),
                onSelect = { choice ->
                    onChange(options.copy(effort = choice?.id))
                },
                defaultLabel = "앱 기본 (${defaultEffort.label})"
            )
            Text(
                text = "자동 · 가장 높은 단계는 모델이 받아 주는 가장 높은 단계부터 시도하고, 서버가 거절하면 한 단계씩 낮춥니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = "답변 길이",
                style = MaterialTheme.typography.titleMedium
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                AnswerDetail.entries.forEach { detail ->
                    FilterChip(
                        selected = options.detail == detail.id,
                        onClick = { onChange(options.copy(detail = detail.id)) },
                        label = { Text(detail.label) },
                        modifier = Modifier.heightIn(min = 40.dp)
                    )
                }
            }

            Text(
                text = "최대 출력 토큰",
                style = MaterialTheme.typography.titleMedium
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                maxTokenChoices().forEach { (label, value) ->
                    FilterChip(
                        selected = options.maxOutputTokens == value,
                        onClick = { onChange(options.copy(maxOutputTokens = value)) },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 40.dp)
                    )
                }
            }
            Text(
                text = "앱 기본은 ${String.format(Locale.US, "%,d", defaultMaxTokens)}토큰입니다. 자동은 32,768을 요청하고 모델 한도가 더 낮으면 그 한도에 맞춥니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            ToolChoice(options, onChange)

            Text(
                text = "이 대화에만 적용할 지시문",
                style = MaterialTheme.typography.titleMedium
            )
            OutlinedTextField(
                value = instructions,
                onValueChange = { instructions = it },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                maxLines = 8,
                label = { Text("지시문") }
            )
            Text(
                text = "이 대화의 시스템 지시문 뒤에 붙습니다. ‘적용’을 누르거나 이 창을 닫을 때 저장됩니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(
                onClick = {
                    saveInstructions()
                    onDismiss()
                },
                modifier = Modifier.heightIn(min = 40.dp)
            ) {
                Text("적용")
            }

            TextButton(
                onClick = {
                    instructions = ""
                    onChange(ConversationOptions())
                },
                modifier = Modifier.heightIn(min = 40.dp)
            ) {
                Text("앱 기본값으로 되돌리기")
            }
        }
    }
}

/** Takes over what a saved role says; everything can still be changed afterwards. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoleChoice(options: ConversationOptions, onPick: (Role) -> Unit) {
    val context = LocalContext.current
    val saved by remember { ServiceLocator.roles(context) }.roles.collectAsStateWithLifecycle()
    Text(text = "역할", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        saved.ifEmpty { RoleStore.examples }.forEach { role ->
            FilterChip(
                selected = options.instructions.isNotBlank() && options.instructions == role.instructions,
                onClick = { onPick(role) },
                label = { Text(role.name) },
                modifier = Modifier.heightIn(min = 40.dp)
            )
        }
    }
    Text(
        text = "누르면 그 역할의 지시문·모델·답변 방식이 이 대화에 들어갑니다. 역할은 도구 > 역할에서 만들고 고칩니다.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** Whether the model may use tools here, and those of which MCP servers. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolChoice(options: ConversationOptions, onChange: (ConversationOptions) -> Unit) {
    val context = LocalContext.current
    val servers by remember { ServiceLocator.mcp(context) }.servers.collectAsStateWithLifecycle()
    Text(text = "도구", style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FilterChip(
            selected = options.useTools,
            onClick = { onChange(options.copy(useTools = !options.useTools)) },
            label = { Text("도구 쓰기") },
            modifier = Modifier.heightIn(min = 40.dp)
        )
        if (options.useTools && servers.isNotEmpty()) {
            val active = options.mcpServers ?: servers.filter { it.isEnabled }.map { it.id }
            servers.forEach { server ->
                FilterChip(
                    selected = server.id in active,
                    onClick = { onChange(options.copy(mcpServers = if (server.id in active) active - server.id else active + server.id)) },
                    label = { Text(server.name) },
                    modifier = Modifier.heightIn(min = 40.dp)
                )
            }
            if (options.mcpServers != null) {
                TextButton(onClick = { onChange(options.copy(mcpServers = null)) }) { Text("앱 기본으로") }
            }
        }
    }
    Text(
        text = "켜 두면 모델이 파일 만들기, 그림 그리기, 연결한 서버의 기능을 쓸 수 있습니다. 돈이 들거나 내용을 밖으로 보내는 일은 먼저 물어봅니다.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun maxTokenChoices(): List<Pair<String, Int?>> = listOf(
    "앱 기본" to null,
    "자동" to 0,
    "8,192" to 8192,
    "32,768" to 32768,
    "65,536" to 65536,
    "128,000" to 128000
)

