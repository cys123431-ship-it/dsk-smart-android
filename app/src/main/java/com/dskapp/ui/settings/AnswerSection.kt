package com.dskapp.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.ui.components.EffortPicker
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AnswerSection(
    repository: SettingsRepository,
    serverId: String,
    serverName: String
) {
    val state by repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var customTokens by rememberSaveable(state.maxOutputTokens) {
        mutableStateOf(if (state.maxOutputTokens == 0) "" else state.maxOutputTokens.toString())
    }
    var tokenError by remember { mutableStateOf(false) }

    val savedParams = state.servers.firstOrNull { it.id == serverId }?.extraParams.orEmpty()
    var extraParams by rememberSaveable(serverId, savedParams) { mutableStateOf(savedParams) }
    var extraMessage by remember { mutableStateOf<String?>(null) }
    var extraIsError by remember { mutableStateOf(false) }
    var clearedCapabilities by remember { mutableStateOf(false) }

    Text("답변 설정", style = MaterialTheme.typography.titleMedium)

    Text("추론 단계", style = MaterialTheme.typography.bodyMedium)
    EffortPicker(
        selected = state.effort,
        onSelect = { choice ->
            if (choice != null) {
                scope.launch { repository.saveEffort(choice) }
            }
        }
    )
    Text(
        text = "‘자동 · 가장 높은 단계’는 모델이 받아 주는 가장 높은 단계부터 시도하고, 서버가 거절하면 한 단계씩 낮춥니다. 실제로 적용된 단계는 각 답변 아래에 표시됩니다.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Text("최대 출력 토큰", style = MaterialTheme.typography.bodyMedium)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        maxTokenChoices().forEach { (label, value) ->
            FilterChip(
                selected = state.maxOutputTokens == value,
                onClick = {
                    scope.launch { repository.saveMaxOutputTokens(value) }
                },
                label = { Text(label) },
                modifier = Modifier.heightIn(min = 40.dp)
            )
        }
    }
    Text(
        text = "자동은 32,768을 요청하고 모델 한도가 더 낮으면 그 한도에 맞춥니다.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    OutlinedTextField(
        value = customTokens,
        onValueChange = { text ->
            customTokens = text.filter { it.isDigit() }
            tokenError = false
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("직접 입력 (토큰)") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        isError = tokenError
    )
    TextButton(
        onClick = {
            val value = customTokens.toIntOrNull()
            if (value != null && value in 256..1_000_000) {
                tokenError = false
                scope.launch { repository.saveMaxOutputTokens(value) }
            } else {
                tokenError = true
            }
        },
        modifier = Modifier.heightIn(min = 40.dp)
    ) {
        Text("적용")
    }
    if (tokenError) {
        Text(
            text = "256에서 1,000,000 사이의 숫자를 입력하세요.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("끊긴 답변 자동으로 이어쓰기", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "길이 제한이나 연결 끊김으로 멈추면 최대 5번까지 이어서 요청하며 그만큼 토큰을 더 씁니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = state.autoContinue,
            onCheckedChange = { enabled ->
                scope.launch { repository.saveAutoContinue(enabled) }
            }
        )
    }

    Text(
        text = "고급 매개변수 ($serverName)",
        style = MaterialTheme.typography.bodyMedium
    )
    OutlinedTextField(
        value = extraParams,
        onValueChange = { text ->
            extraParams = text
            extraMessage = null
            extraIsError = false
        },
        modifier = Modifier.fillMaxWidth(),
        minLines = 3,
        maxLines = 8,
        label = { Text("JSON") },
        placeholder = { Text("{\"top_p\": 0.9}") }
    )
    TextButton(
        onClick = {
            val result = SettingsRepository.parseExtraParams(extraParams)
            if (result.isSuccess) {
                scope.launch {
                    repository.saveServerExtraParams(serverId, extraParams)
                    extraMessage = "저장했습니다."
                    extraIsError = false
                }
            } else {
                extraMessage = result.exceptionOrNull()?.message
                    ?: "JSON 형식이 올바르지 않습니다."
                extraIsError = true
            }
        },
        modifier = Modifier.heightIn(min = 40.dp)
    ) {
        Text("적용")
    }
    extraMessage?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = if (extraIsError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
    Text(
        text = "값이 잘못되면 요청이 실패할 수 있습니다. 서버가 지원하는 항목만 입력하세요.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    TextButton(
        onClick = {
            scope.launch {
                repository.clearCapabilities()
                clearedCapabilities = true
            }
        },
        modifier = Modifier.heightIn(min = 40.dp)
    ) {
        Text("모델별로 기억한 한도 지우기")
    }
    if (clearedCapabilities) {
        Text(
            text = "지웠습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun maxTokenChoices(): List<Pair<String, Int>> = listOf(
    "자동" to 0,
    "8,192" to 8192,
    "32,768" to 32768,
    "65,536" to 65536,
    "128,000" to 128000
)

