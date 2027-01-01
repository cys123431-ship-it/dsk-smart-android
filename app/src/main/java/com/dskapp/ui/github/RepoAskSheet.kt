package com.dskapp.ui.github

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.github.SendScope
import com.dskapp.data.settings.ServerPresets
import com.dskapp.ui.components.ModelPickerSheet

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RepoAskSheet(
    viewModel: RepoViewModel,
    onOpenWork: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val repo by viewModel.repo.collectAsStateWithLifecycle()
    val selectedFiles by viewModel.selectedFiles.collectAsStateWithLifecycle()
    val model by viewModel.model.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()

    var request by rememberSaveable { mutableStateOf("") }
    var analyseOnly by rememberSaveable { mutableStateOf(false) }
    var modelOpen by rememberSaveable { mutableStateOf(false) }
    val linked = repo
    val canStart = request.isNotBlank() && !busy && linked != null &&
        (linked.scope != SendScope.SELECTED || selectedFiles.isNotEmpty())

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding()
                .imePadding()
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("AI에게 부탁", style = MaterialTheme.typography.titleLarge)

            if (linked == null) {
                Text(
                    "저장소 연결을 찾을 수 없습니다.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text("AI에 볼 수 있는 범위: ${linked.scope.label}")
                Text(
                    destinationText(model),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            OutlinedTextField(
                value = request,
                onValueChange = { request = it },
                label = { Text("부탁할 일") },
                minLines = 4,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth(),
            )

            Text("함께 볼 파일", style = MaterialTheme.typography.titleSmall)
            if (selectedFiles.isEmpty()) {
                Text(
                    if (linked?.scope == SendScope.SELECTED) {
                        "내가 고른 파일만 볼 수 있도록 정했습니다. 파일 탭에서 파일을 골라 주세요."
                    } else {
                        "고른 파일이 없습니다. 필요한 파일을 AI가 찾도록 할 수 있습니다."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    selectedFiles.forEach { path ->
                        InputChip(
                            selected = true,
                            onClick = { viewModel.removeFile(path) },
                            label = {
                                Text(
                                    path,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    Icons.Filled.Close,
                                    contentDescription = "$path 빼기",
                                )
                            },
                        )
                    }
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !analyseOnly,
                    onClick = { analyseOnly = false },
                    label = { Text("코드 고치기") },
                )
                FilterChip(
                    selected = analyseOnly,
                    onClick = { analyseOnly = true },
                    label = { Text("설명·분석만") },
                )
            }

            Card(
                onClick = { modelOpen = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(modifier = Modifier.padding(12.dp)) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "모델",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            ServerPresets.display(model),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(Icons.Filled.ChevronRight, contentDescription = "모델 고르기")
                }
            }

            Text(
                if (analyseOnly) {
                    "원인과 해결 방법만 설명하고 코드 변경은 제안하지 않습니다."
                } else {
                    "지금은 GitHub의 파일이 바뀌지 않습니다. AI가 제안한 내용을 직접 확인하고 커밋할 때만 저장소에 반영됩니다."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Button(
                enabled = canStart,
                onClick = {
                    val text = request.trim()
                    val files = selectedFiles.toList()
                    val onlyAnalysis = analyseOnly
                    viewModel.launch {
                        val id = viewModel.startCode(
                            request = text,
                            files = files,
                            analyseOnly = onlyAnalysis,
                        )
                        if (id != null) {
                            onDismiss()
                            onOpenWork(id)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (busy) "볼 준비를 하는 중입니다" else "AI에게 부탁하기")
            }
        }
    }

    if (modelOpen) {
        ModelPickerSheet(
            title = "모델 고르기",
            selected = model,
            onSelect = { selected ->
                if (selected != null) viewModel.setModel(selected)
                modelOpen = false
            },
            onDismiss = { modelOpen = false },
            showAuto = false,
        )
    }
}

private fun destinationText(model: String): String {
    if (model == ServerPresets.AUTO_MODEL) return "자동으로 고른 서버로 볼 수 있습니다."
    val (serverId, _) = ServerPresets.split(model)
    return when {
        serverId == ServerPresets.MAIN_ID -> "기본 서버로 볼 수 있습니다."
        serverId == "superlinked" -> "슈퍼링크 서버로 볼 수 있습니다."
        else -> "${ServerPresets.preset(serverId)?.name ?: "선택한"} 서버로 볼 수 있습니다."
    }
}
