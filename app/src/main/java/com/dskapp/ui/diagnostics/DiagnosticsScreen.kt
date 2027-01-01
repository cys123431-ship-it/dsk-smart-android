package com.dskapp.ui.diagnostics

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.CapabilityProbe
import com.dskapp.data.log.ServerCheck
import com.dskapp.data.settings.ServerPresets
import com.dskapp.ui.components.ModelPickerSheet
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Manual connection, model and reception checks with a privacy-safe export. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    viewModel: DiagnosticsViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    var showModelPicker by rememberSaveable { mutableStateOf(false) }
    var showClearConfirmation by rememberSaveable { mutableStateOf(false) }
    var showExportConfirmation by rememberSaveable { mutableStateOf(false) }
    var expandErrorLog by rememberSaveable { mutableStateOf(false) }

    val message = state.message
    LaunchedEffect(message) {
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("진단센터") },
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
            item(key = "servers") {
                ServerSection(
                    state = state,
                    onCheck = viewModel::checkServers,
                    onStop = viewModel::stopServerChecks,
                )
            }
            item(key = "capabilities") {
                CapabilitySection(
                    state = state,
                    onChoose = { showModelPicker = true },
                    onTest = viewModel::testSelectedModel,
                )
            }
            item(key = "reception") {
                ReceptionSection(state = state, onRefresh = viewModel::refreshReceptions)
            }
            item(key = "errors") {
                ErrorSection(
                    state = state,
                    expanded = expandErrorLog,
                    onExpand = { expandErrorLog = !expandErrorLog },
                    onClear = { showClearConfirmation = true },
                )
            }
            item(key = "export") {
                ExportSection(
                    exporting = state.exporting,
                    onExport = { showExportConfirmation = true },
                )
            }
        }
    }

    if (showModelPicker) {
        ModelPickerSheet(
            title = "검사할 모델",
            selected = state.selectedModel,
            onSelect = {
                viewModel.selectModel(it)
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false },
        )
    }

    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearConfirmation = false },
            title = { Text("오류 기록을 지울까요?") },
            text = { Text("이 기기에 저장된 오류 기록을 모두 지웁니다. 되돌릴 수 없습니다.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearErrorLog()
                        showClearConfirmation = false
                    }
                ) {
                    Text("지우기")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmation = false }) {
                    Text("취소")
                }
            },
        )
    }

    if (showExportConfirmation) {
        AlertDialog(
            onDismissRequest = { showExportConfirmation = false },
            title = { Text("진단 기록을 내보낼까요?") },
            text = {
                Text("앱과 기기 정보, 서버 이름과 모델 수, 검사 결과, 답변 수신 수치, 오류 기록이 들어갑니다. 키와 대화 내용은 넣지 않으며 개인 정보도 지웁니다.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showExportConfirmation = false
                        viewModel.exportReport { file ->
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                            )
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                putExtra(Intent.EXTRA_SUBJECT, "DSK 스마트 진단 기록")
                                clipData = ClipData.newRawUri("진단 기록", uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(share, "진단 기록 공유"))
                        }
                    }
                ) {
                    Text("내보내기")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportConfirmation = false }) {
                    Text("취소")
                }
            },
        )
    }
}

@Composable
private fun ServerSection(
    state: DiagnosticsUiState,
    onCheck: () -> Unit,
    onStop: () -> Unit,
) {
    SectionCard(title = "서버 연결") {
        Explanation("준비된 서버를 한 대씩 검사하고 응답 시간과 모델 수를 확인합니다.")
        if (state.checkingServers) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) {
                Text("중지")
            }
        } else {
            Button(onClick = onCheck, modifier = Modifier.fillMaxWidth()) {
                Text("모든 서버 검사")
            }
        }
        if (state.serverChecks.isEmpty()) {
            Explanation("검사 결과가 여기에 나타납니다.")
        } else {
            state.serverChecks.forEach { check ->
                ServerCheckRow(check)
            }
        }
    }
}

@Composable
private fun ServerCheckRow(check: ServerCheck) {
    HorizontalDivider()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 40.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (check.ok) Icons.Filled.CheckCircle else Icons.Filled.Error,
            contentDescription = if (check.ok) "정상" else "실패",
            tint = if (check.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = check.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${if (check.ok) "연결됨" else "실패"} · " +
                    "${check.tookMs?.let { "${it}밀리초" } ?: "시간 없음"} · 모델 ${check.models}개",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = check.detail,
                style = MaterialTheme.typography.bodySmall,
                color = if (check.ok) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CapabilitySection(
    state: DiagnosticsUiState,
    onChoose: () -> Unit,
    onTest: () -> Unit,
) {
    SectionCard(title = "모델 기능") {
        Button(onClick = onChoose, enabled = !state.testingModel, modifier = Modifier.fillMaxWidth()) {
            Text("모델 선택")
        }
        val selected = state.selectedModel
        if (selected == null) {
            Explanation("검사할 모델을 선택하세요.")
        } else {
            Text(
                text = ServerPresets.display(selected),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val info = state.modelInfo
            if (info == null) {
                Explanation("저장된 기능 정보가 없습니다. 서버 검사를 하면 모델 정보를 다시 읽습니다.")
            } else {
                Capability.entries.forEach { capability ->
                    Text(
                        text = "${capability.label}: ${if (info.can(capability)) "예" else "아니요"} · " +
                            info.sourceOf(capability).label,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "입력 한도: ${info.contextTokens?.let { "${it}토큰" } ?: "알 수 없음"}\n" +
                        "출력 한도: ${info.maxOutputTokens?.let { "${it}토큰" } ?: "알 수 없음"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HorizontalDivider()
            Explanation("이 모델의 서버에 짧은 유료 질문 세 개를 보냅니다.")
            if (state.testingModel) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Button(
                onClick = onTest,
                enabled = !state.testingModel,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (state.testingModel) "시험하는 중" else "직접 시험")
            }
            state.testResults.forEach { (capability, outcome) ->
                TestOutcomeRow(capability = capability, outcome = outcome)
            }
        }
    }
}

@Composable
private fun TestOutcomeRow(capability: Capability, outcome: CapabilityProbe.Outcome) {
    val text = when (outcome) {
        CapabilityProbe.Outcome.Works -> "${capability.label}: 됩니다"
        is CapabilityProbe.Outcome.Fails -> "${capability.label}: 안 됩니다 · ${outcome.why}"
        is CapabilityProbe.Outcome.Unknown -> "${capability.label}: 확인할 수 없습니다 · ${outcome.why}"
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = when (outcome) {
            is CapabilityProbe.Outcome.Fails -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ReceptionSection(state: DiagnosticsUiState, onRefresh: () -> Unit) {
    SectionCard(title = "답변 수신 점검") {
        Explanation("최근 10개 대화에서 답변 정보가 있는 최신 20개를 확인합니다.")
        if (state.loadingReceptions) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        OutlinedButton(
            onClick = onRefresh,
            enabled = !state.loadingReceptions,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("다시 불러오기")
        }
        if (state.receptions.isEmpty()) {
            Explanation("확인할 답변 기록이 없습니다.")
        } else {
            state.receptions.forEach { row ->
                ReceptionRow(row)
            }
        }
    }
}

@Composable
private fun ReceptionRow(row: ReceptionCheck) {
    val formatter = remember { SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA) }
    HorizontalDivider()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 40.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = row.model,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = formatter.format(Date(row.createdAt)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = row.stopReason,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "받은 글 ${row.receivedChars}자 · 저장된 글 ${row.storedChars}자 · " +
                "이어 받기 ${row.continues}회",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (row.tooShort) {
            Text(
                text = "저장된 글이 받은 글보다 짧습니다 (검색 요청이나 겹친 부분을 뺀 경우일 수 있습니다)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ErrorSection(
    state: DiagnosticsUiState,
    expanded: Boolean,
    onExpand: () -> Unit,
    onClear: () -> Unit,
) {
    SectionCard(title = "오류 기록") {
        Explanation(
            "오류 ${state.errorCount}개 · 마지막 기록: ${state.lastErrorTime ?: "없음"}",
            maxLines = 2,
        )
        OutlinedButton(onClick = onExpand, modifier = Modifier.fillMaxWidth()) {
            Text(if (expanded) "오류 기록 접기" else "오류 기록 보기")
        }
        if (expanded) {
            if (state.errorLog.isBlank()) {
                Explanation("오류 기록이 없습니다.")
            } else {
                SelectionContainer {
                    Text(
                        text = state.errorLog.takeLast(20_000),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 500,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        OutlinedButton(
            onClick = onClear,
            enabled = state.errorCount > 0,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("지우기")
        }
    }
}

@Composable
private fun ExportSection(exporting: Boolean, onExport: () -> Unit) {
    SectionCard(title = "진단 기록 내보내기") {
        Explanation("포함: 앱과 기기 정보, 서버 이름과 모델 수, 최근 검사, 답변 수신 수치, 오류 기록")
        Explanation("키와 대화 내용은 포함하지 않습니다. 서버 주소도 목록에 넣지 않으며 토큰과 개인 연락처는 지웁니다.")
        if (exporting) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Button(
            onClick = onExport,
            enabled = !exporting,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (exporting) "파일을 만드는 중" else "진단 기록 내보내기")
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Explanation(text: String, maxLines: Int = 4) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}
