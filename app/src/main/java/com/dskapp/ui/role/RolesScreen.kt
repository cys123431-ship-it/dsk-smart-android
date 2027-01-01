package com.dskapp.ui.role

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.ai.EffortChoice
import com.dskapp.data.chat.AnswerDetail
import com.dskapp.data.settings.Role
import com.dskapp.data.settings.RoleStore
import com.dskapp.data.settings.ServerPresets
import com.dskapp.ui.components.ModelPickerSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RolesScreen(roles: RoleStore, onBack: () -> Unit) {
    val savedRoles by roles.roles.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var editorRoleId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingRoleId by rememberSaveable { mutableStateOf<String?>(null) }

    fun saveRole(role: Role, closeEditor: Boolean) {
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                try {
                    roles.save(role)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "역할을 저장하지 못했습니다. 다시 시도해 주세요."
                }
            }
            if (failure == null) {
                if (closeEditor) editorOpen = false
            } else {
                snackbarHostState.showSnackbar(failure)
            }
        }
    }

    fun deleteRole(id: String) {
        deletingRoleId = null
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                try {
                    roles.delete(id)
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "역할을 삭제하지 못했습니다. 다시 시도해 주세요."
                }
            }
            if (failure != null) snackbarHostState.showSnackbar(failure)
        }
    }

    val editingRole = savedRoles.firstOrNull { it.id == editorRoleId }
    val deletingRole = savedRoles.firstOrNull { it.id == deletingRoleId }
    val examples = RoleStore.examples.filter { example -> savedRoles.none { it.id == example.id } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("역할") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        editorRoleId = null
                        editorOpen = true
                    }) {
                        Icon(Icons.Filled.Add, contentDescription = "역할 추가")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "explanation") {
                Text(
                    text = "역할마다 지시와 모델을 저장하고 대화나 큰 작업에서 사용할 수 있습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item(key = "add") {
                OutlinedButton(
                    onClick = {
                        editorRoleId = null
                        editorOpen = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("새 역할")
                }
            }
            if (savedRoles.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "아직 저장한 역할이 없습니다. 아래 예시를 추가하거나 직접 만들어 보세요.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(savedRoles, key = { "role-${it.id}" }) { role ->
                    SavedRoleCard(
                        role = role,
                        onEdit = {
                            editorRoleId = role.id
                            editorOpen = true
                        },
                        onDuplicate = {
                            saveRole(
                                role.copy(id = UUID.randomUUID().toString(), name = "${role.name} 사본"),
                                closeEditor = false,
                            )
                        },
                        onDelete = { deletingRoleId = role.id },
                    )
                }
            }
            if (examples.isNotEmpty()) {
                item(key = "examples-title") {
                    Column(modifier = Modifier.padding(top = 12.dp)) {
                        Text("예시 역할", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "더하기 버튼 한 번이면 저장됩니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                items(examples, key = { "example-${it.id}" }) { example ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    example.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    example.instructions,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { saveRole(example, closeEditor = false) }) {
                                Icon(Icons.Filled.Add, contentDescription = "${example.name} 추가")
                            }
                        }
                    }
                }
            }
        }
    }

    if (editorOpen && (editorRoleId == null || editingRole != null)) {
        RoleEditorDialog(
            initial = editingRole,
            onDismiss = { editorOpen = false },
            onSave = { saveRole(it, closeEditor = true) },
        )
    }

    if (deletingRole != null) {
        AlertDialog(
            onDismissRequest = { deletingRoleId = null },
            title = { Text("역할 삭제") },
            text = {
                Text(
                    text = "‘${deletingRole.name}’ 역할을 삭제할까요?",
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            confirmButton = {
                TextButton(onClick = { deleteRole(deletingRole.id) }) {
                    Text("삭제", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingRoleId = null }) { Text("취소") }
            },
        )
    }
}

@Composable
private fun SavedRoleCard(
    role: Role,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val effort = EffortChoice.fromId(role.effort) ?: EffortChoice.SERVER_DEFAULT
    val detail = AnswerDetail.entries.firstOrNull { it.id == role.detail } ?: AnswerDetail.DEFAULT

    Card(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                role.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (role.instructions.isNotBlank()) {
                Text(
                    role.instructions,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Text(
                text = listOf(
                    role.model?.let(ServerPresets::shortName) ?: "기본 모델",
                    effort.label,
                    detail.label,
                    if (role.useTools) "도구 허용" else "도구 끔",
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = "역할 수정")
                }
                IconButton(onClick = onDuplicate) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = "역할 복제")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "역할 삭제")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun RoleEditorDialog(
    initial: Role?,
    onDismiss: () -> Unit,
    onSave: (Role) -> Unit,
) {
    // One id per dialog, so tapping save twice stores one role.
    val id = rememberSaveable(initial?.id) { initial?.id ?: UUID.randomUUID().toString() }
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var instructions by rememberSaveable(initial?.id) { mutableStateOf(initial?.instructions.orEmpty()) }
    var model by rememberSaveable(initial?.id) { mutableStateOf(initial?.model) }
    var effort by rememberSaveable(initial?.id) { mutableStateOf(initial?.effort) }
    var detail by rememberSaveable(initial?.id) { mutableStateOf(initial?.detail.orEmpty()) }
    var useTools by rememberSaveable(initial?.id) { mutableStateOf(initial?.useTools ?: true) }
    var nameError by rememberSaveable(initial?.id) { mutableStateOf(false) }
    var showModelPicker by rememberSaveable(initial?.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "새 역할" else "역할 수정") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        nameError = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("이름") },
                    singleLine = true,
                    isError = nameError,
                    supportingText = if (nameError) {
                        { Text("역할 이름을 입력해 주세요.") }
                    } else {
                        null
                    },
                )
                OutlinedTextField(
                    value = instructions,
                    onValueChange = { instructions = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("지시") },
                    placeholder = { Text("이 역할이 어떻게 답할지 적어 주세요.") },
                    minLines = 4,
                    maxLines = 7,
                )
                Text("모델", style = MaterialTheme.typography.labelLarge)
                OutlinedButton(
                    onClick = { showModelPicker = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp),
                ) {
                    Text(
                        model?.let(ServerPresets::shortName) ?: "기본 모델",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "기본 모델을 쓰거나 이 역할만의 모델을 고를 수 있습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                Text("생각하는 정도", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    EffortChoice.entries.forEach { choice ->
                        FilterChip(
                            selected = (EffortChoice.fromId(effort) ?: EffortChoice.SERVER_DEFAULT) == choice,
                            onClick = { effort = choice.id },
                            label = { Text(choice.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 40.dp),
                        )
                    }
                }
                Text("답변 길이", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    AnswerDetail.entries.forEach { choice ->
                        FilterChip(
                            selected = detail == choice.id,
                            onClick = { detail = choice.id },
                            label = { Text(choice.label) },
                            modifier = Modifier.heightIn(min = 40.dp),
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("도구 쓰기", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "이 역할로 실행할 때 도구 사용을 허용합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = useTools, onCheckedChange = { useTools = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (name.isBlank()) {
                    nameError = true
                } else {
                    onSave(
                        Role(
                            id = id,
                            name = name.trim(),
                            instructions = instructions.trim(),
                            model = model,
                            effort = effort,
                            detail = detail,
                            useTools = useTools,
                        ),
                    )
                }
            }) {
                Text("저장")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("취소") }
        },
    )

    if (showModelPicker) {
        ModelPickerSheet(
            title = "역할 모델",
            selected = model,
            onSelect = {
                model = it
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false },
            defaultLabel = "기본 모델",
        )
    }
}
