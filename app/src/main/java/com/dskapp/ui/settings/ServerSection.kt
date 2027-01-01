package com.dskapp.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.net.URI

@Composable
fun ServerSection(
    repository: SettingsRepository,
    selectedServerId: String,
    onServerAdded: (String) -> Unit,
    onServerRemoved: () -> Unit
) {
    val state by repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var showEditDialog by rememberSaveable { mutableStateOf(false) }
    var showRemoveDialog by rememberSaveable { mutableStateOf(false) }
    var actionMessage by remember { mutableStateOf<String?>(null) }

    val customServer = state.servers.firstOrNull {
        it.id == selectedServerId && selectedServerId.startsWith(ServerPresets.CUSTOM_PREFIX)
    }

    Button(
        onClick = {
            actionMessage = null
            showAddDialog = true
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
    ) {
        Text("서버 추가")
    }

    customServer?.let { server ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = server.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                TextButton(
                    onClick = {
                        actionMessage = null
                        showEditDialog = true
                    },
                    modifier = Modifier.heightIn(min = 40.dp)
                ) {
                    Text("이름·키 사용 바꾸기")
                }
                TextButton(
                    onClick = { showRemoveDialog = true },
                    modifier = Modifier.heightIn(min = 40.dp)
                ) {
                    Text("서버 지우기")
                }
            }
        }
    }

    actionMessage?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }

    if (showAddDialog) {
        ServerEditorDialog(
            title = "서버 추가",
            initialName = "",
            initialNeedsKey = true,
            confirmLabel = "추가",
            onDismiss = { showAddDialog = false },
            onConfirm = { name, url, key, needsKey ->
                scope.launch {
                    try {
                        val id = repository.addServer(name, url, key, needsKey)
                        showAddDialog = false
                        actionMessage = null
                        onServerAdded(id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        actionMessage = "서버를 추가하지 못했습니다. 입력한 내용과 저장 공간을 확인하세요."
                    }
                }
            }
        )
    }

    if (showEditDialog && customServer != null) {
        ServerEditorDialog(
            title = "서버 정보 바꾸기",
            initialName = customServer.name,
            initialNeedsKey = customServer.needsKey,
            confirmLabel = "저장",
            onDismiss = { showEditDialog = false },
            onConfirm = { name, _, _, needsKey ->
                scope.launch {
                    try {
                        repository.updateCustomServer(customServer.id, name, needsKey)
                        showEditDialog = false
                        actionMessage = null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        actionMessage = "서버 정보를 바꾸지 못했습니다. 다시 시도하세요."
                    }
                }
            }
        )
    }

    if (showRemoveDialog && customServer != null) {
        AlertDialog(
            onDismissRequest = { showRemoveDialog = false },
            title = { Text("서버를 지울까요?") },
            text = {
                Text(
                    text = "${customServer.name}의 키와 모델 목록을 지웁니다. 대화에 남아 있는 글은 그대로 유지됩니다.",
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            try {
                                repository.removeServer(customServer.id)
                                showRemoveDialog = false
                                actionMessage = null
                                onServerRemoved()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                showRemoveDialog = false
                                actionMessage = "서버를 지우지 못했습니다. 다시 시도하세요."
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = 40.dp)
                ) {
                    Text("지우기")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showRemoveDialog = false },
                    modifier = Modifier.heightIn(min = 40.dp)
                ) {
                    Text("취소")
                }
            }
        )
    }
}

@Composable
private fun ServerEditorDialog(
    title: String,
    initialName: String,
    initialNeedsKey: Boolean,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, url: String, key: String, needsKey: Boolean) -> Unit
) {
    val adding = urlRequired(title)
    var name by rememberSaveable(title, initialName) { mutableStateOf(initialName) }
    var url by rememberSaveable(title) { mutableStateOf("") }
    var needsKey by rememberSaveable(title, initialNeedsKey) { mutableStateOf(initialNeedsKey) }
    // Not saved with the screen state: Android would keep the key outside the encrypted store.
    var key by remember(title) { mutableStateOf("") }
    var showErrors by rememberSaveable(title) { mutableStateOf(false) }

    val trimmedName = name.trim()
    val trimmedUrl = url.trim()
    val urlError = validateServerUrl(trimmedUrl)
    val invalid = trimmedName.isEmpty() ||
        (adding && urlError != null) ||
        (adding && needsKey && key.isBlank())

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("이름") },
                    isError = showErrors && trimmedName.isEmpty(),
                    supportingText = {
                        if (showErrors && trimmedName.isEmpty()) {
                            Text("서버를 알아볼 이름을 입력하세요.")
                        }
                    }
                )

                if (adding) {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("서버 주소") },
                        placeholder = { Text("https://example.com/v1") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        isError = showErrors && urlError != null,
                        supportingText = {
                            val message = when {
                                showErrors && urlError != null -> urlError
                                suggestsV1(trimmedUrl) -> "주소에 서버 경로가 없습니다. 서버 안내에 맞다면 뒤에 /v1을 붙이세요."
                                else -> "http는 집에 있는 서버처럼 홈 네트워크 안에서만 사용하세요."
                            }
                            Text(
                                text = message,
                                color = if (showErrors && urlError != null) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    )
                    Text(
                        text = "http로 시작하는 주소는 집에 있는 서버에만 사용하세요. 인터넷 서버는 https를 사용하세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("키가 필요한 서버", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Ollama나 LM Studio처럼 키가 없는 서버에서는 끄세요.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = needsKey,
                        onCheckedChange = { needsKey = it }
                    )
                }

                if (adding && needsKey) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("API 키") },
                        visualTransformation = PasswordVisualTransformation(),
                        isError = showErrors && key.isBlank(),
                        supportingText = {
                            if (showErrors && key.isBlank()) {
                                Text("이 서버에 연결할 키를 입력하세요.")
                            }
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (invalid) {
                        showErrors = true
                    } else {
                        onConfirm(trimmedName, trimmedUrl, key.trim(), needsKey)
                    }
                },
                modifier = Modifier.heightIn(min = 40.dp)
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 40.dp)
            ) {
                Text("취소")
            }
        }
    )
}

private fun urlRequired(title: String): Boolean = title == "서버 추가"

private fun validateServerUrl(url: String): String? {
    if (url.isEmpty()) return "서버 주소를 입력하세요."
    return try {
        val parsed = URI(url)
        val scheme = parsed.scheme?.lowercase()
        when {
            scheme != "http" && scheme != "https" -> "주소는 http:// 또는 https://로 시작해야 합니다."
            parsed.host.isNullOrBlank() -> "서버 주소에 서버 이름이 있어야 합니다."
            parsed.userInfo != null -> "주소에 아이디나 비밀번호를 넣지 마세요. 키 칸에 넣어 주세요."
            parsed.port > 65535 || parsed.port == 0 -> "포트 번호는 1부터 65535까지입니다."
            else -> null
        }
    } catch (_: Exception) {
        "올바른 서버 주소를 입력하세요."
    }
}

private fun suggestsV1(url: String): Boolean {
    if (validateServerUrl(url) != null) return false
    return try {
        val path = URI(url).path
        path.isNullOrEmpty() || path == "/"
    } catch (_: Exception) {
        false
    }
}
