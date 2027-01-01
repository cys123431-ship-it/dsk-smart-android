package com.dskapp.ui.task

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.settings.ServerPresets
import com.dskapp.ui.components.ModelPickerSheet

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TaskScreen(
    viewModel: TaskViewModel,
    onStarted: (workId: Long) -> Unit,
    onOpenRoles: () -> Unit,
    onBack: () -> Unit,
    conversationId: Long? = null,
    initialRequest: String = "",
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings by viewModel.settingsState.collectAsStateWithLifecycle()
    val roles by viewModel.savedRoles.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var modelPicker by rememberSaveable { mutableStateOf<String?>(null) }

    val documentPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> viewModel.importMaterials(uris) }

    LaunchedEffect(viewModel) { viewModel.applyInitialRequest(initialRequest) }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearMessage()
        }
    }

    val materialText = remember(state.materials) { taskMaterialText(state.materials) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("여러 단계 작업") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "request") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = state.request,
                            onValueChange = viewModel::setRequest,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("무엇을 해 드릴까요?") },
                            minLines = 4,
                            maxLines = 8,
                        )
                        Text(
                            text = "큰 일을 단계로 나누어 차례대로 처리하고 하나의 답으로 정리합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "materials") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("자료", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(
                            onClick = { documentPicker.launch(arrayOf("*/*")) },
                            enabled = !state.importing && !state.starting,
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) {
                            if (state.importing) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Filled.AttachFile, contentDescription = null)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(if (state.importing) "자료를 읽고 있습니다" else "자료 붙이기")
                        }
                        Text(
                            text = "문서에서 글자를 읽어 작업에 함께 전달합니다. 합쳐서 최대 60,000자까지 사용합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        state.materials.forEachIndexed { index, material ->
                            if (index > 0) HorizontalDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = material.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${material.characterCount}자",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { viewModel.removeMaterial(material.id) }) {
                                    Icon(Icons.Filled.Close, contentDescription = "자료 삭제")
                                }
                            }
                        }
                        if (materialText.length > TaskViewModel.MAX_MATERIAL_CHARACTERS) {
                            Text(
                                text = "자료가 길어 앞부분 60,000자만 사용합니다.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "main-model") {
                Card(
                    onClick = { modelPicker = "main" },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text("주 모델", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = ServerPresets.shortName(state.model ?: settings.model),
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "선택하지 않으면 기본 모델을 사용합니다. 계획과 마지막 답을 맡습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "roles") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "역할",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onOpenRoles) { Text("역할 관리") }
                        }
                        if (roles.isEmpty()) {
                            Text(
                                text = "저장된 역할이 없습니다. 역할 관리에서 추가해 보세요.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                roles.forEach { role ->
                                    FilterChip(
                                        selected = role.id in state.selectedRoleIds,
                                        onClick = { viewModel.toggleRole(role.id) },
                                        label = {
                                            Text(
                                                role.name,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 40.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            text = "고른 역할의 지시와 모델을 각 단계에 적용합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "reviewers") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("다른 모델이 검토", style = MaterialTheme.typography.titleMedium)
                        state.reviewers.forEachIndexed { index, reviewer ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(
                                    onClick = { modelPicker = "reviewer-$index" },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 44.dp),
                                ) {
                                    Text(
                                        ServerPresets.shortName(reviewer),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(onClick = { viewModel.removeReviewer(index) }) {
                                    Icon(Icons.Filled.Close, contentDescription = "검토 모델 삭제")
                                }
                            }
                        }
                        if (state.reviewers.size < 2) {
                            OutlinedButton(
                                onClick = { modelPicker = "new-reviewer" },
                                modifier = Modifier.heightIn(min = 44.dp),
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("검토 모델 추가")
                            }
                        }
                        Text(
                            text = "최대 2개까지 고를 수 있습니다. 마지막 답을 검토하고 필요하면 고칩니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "options") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        TaskSwitch(
                            title = "시작 전에 계획 확인",
                            description = "나눈 계획을 먼저 보여 주고, 확인한 뒤 진행합니다.",
                            checked = state.reviewPlan,
                            onCheckedChange = viewModel::setReviewPlan,
                        )
                        HorizontalDivider()
                        TaskSwitch(
                            title = "웹 검색",
                            description = "필요한 정보를 찾을 때 웹 검색을 사용합니다.",
                            checked = state.useWeb,
                            onCheckedChange = viewModel::setUseWeb,
                        )
                        HorizontalDivider()
                        TaskSwitch(
                            title = "도구 쓰기",
                            description = "‘묻지 않고 실행’으로 설정한 도구만 실행합니다.",
                            checked = state.useTools,
                            onCheckedChange = viewModel::setUseTools,
                        )
                    }
                }
            }

            item(key = "cost") {
                OutlinedTextField(
                    value = state.costLimit,
                    onValueChange = viewModel::setCostLimit,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("비용 제한 (달러)") },
                    placeholder = { Text("제한 없음") },
                    supportingText = {
                        Text("이만큼 쓰면 작업이 잠시 멈춥니다. 비우면 제한이 없습니다.")
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                )
            }

            item(key = "start") {
                Button(
                    onClick = { viewModel.start(conversationId, onStarted) },
                    enabled = state.request.isNotBlank() && !state.importing && !state.starting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    if (state.starting) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        Text("작업 시작")
                    }
                }
            }
        }
    }

    when (val picker = modelPicker) {
        "main" -> ModelPickerSheet(
            title = "주 모델",
            selected = state.model,
            onSelect = {
                viewModel.setModel(it)
                modelPicker = null
            },
            onDismiss = { modelPicker = null },
            defaultLabel = "기본 모델",
        )

        "new-reviewer" -> ModelPickerSheet(
            title = "검토 모델 추가",
            selected = null,
            onSelect = {
                if (it != null) viewModel.addReviewer(it)
                modelPicker = null
            },
            onDismiss = { modelPicker = null },
        )

        else -> if (picker?.startsWith("reviewer-") == true) {
            val index = picker.substringAfterLast('-').toIntOrNull()
            if (index != null && index in state.reviewers.indices) {
                ModelPickerSheet(
                    title = "검토 모델",
                    selected = state.reviewers[index],
                    onSelect = {
                        if (it != null) viewModel.updateReviewer(index, it)
                        modelPicker = null
                    },
                    onDismiss = { modelPicker = null },
                )
            }
        }
    }
}

@Composable
private fun TaskSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
