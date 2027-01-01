package com.dskapp.ui.compare

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.ai.StopReason
import com.dskapp.data.ai.userMessage
import com.dskapp.data.ai.userText
import com.dskapp.data.settings.ServerPresets
import com.dskapp.ui.components.MarkdownText
import com.dskapp.ui.components.ModelPickerSheet
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CompareScreen(
    viewModel: CompareViewModel,
    onOpenConversation: (Long) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var question by rememberSaveable { mutableStateOf(state.question) }
    var showAddPicker by remember { mutableStateOf(false) }
    var showMergePicker by remember { mutableStateOf(false) }

    // Restore the draft into a newly created ViewModel after process recreation.
    LaunchedEffect(Unit) { viewModel.setQuestion(question) }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    val busy = state.results.any { it.running } || state.merged?.running == true
    val finishedAnswers = state.results.filter {
        !it.running && it.snapshot?.text?.isNotBlank() == true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("모델 비교") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
        ) {
            val wide = maxWidth >= 600.dp
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "models") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "비교할 모델",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            state.results.forEach { result ->
                                val name = ServerPresets.display(result.model)
                                InputChip(
                                    selected = false,
                                    onClick = { viewModel.removeModel(result.model) },
                                    enabled = !busy && state.models.size > 2,
                                    label = {
                                        Text(
                                            text = name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    trailingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "$name 삭제",
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                )
                            }
                            OutlinedButton(
                                onClick = { showAddPicker = true },
                                enabled = !busy && state.models.size < 4,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null)
                                Text("모델 추가")
                            }
                        }
                        Text(
                            text = "모델은 2개부터 4개까지 고를 수 있습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item(key = "question") {
                    OutlinedTextField(
                        value = question,
                        onValueChange = {
                            question = it
                            viewModel.setQuestion(it)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 120.dp),
                        enabled = !busy,
                        label = { Text("비교할 질문") },
                        maxLines = 6,
                    )
                }
                item(key = "ask") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "모델 ${state.models.size}개에 따로 물어 비용도 ${state.models.size}번 듭니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = viewModel::ask,
                                enabled = !busy && question.isNotBlank() && state.models.size >= 2,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("비교하기")
                            }
                            if (busy) {
                                OutlinedButton(
                                    onClick = viewModel::stop,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text("중지")
                                }
                            }
                        }
                    }
                }
                item(key = "answers") {
                    if (wide) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            state.results.forEach { result ->
                                AnswerCard(
                                    answer = result,
                                    modifier = Modifier.width(360.dp),
                                    collapsible = false,
                                    openingConversation = state.openingConversation,
                                    onStartConversation = {
                                        viewModel.startConversation(result, onOpenConversation)
                                    },
                                )
                            }
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            state.results.forEach { result ->
                                AnswerCard(
                                    answer = result,
                                    modifier = Modifier.fillMaxWidth(),
                                    collapsible = true,
                                    openingConversation = state.openingConversation,
                                    onStartConversation = {
                                        viewModel.startConversation(result, onOpenConversation)
                                    },
                                )
                            }
                        }
                    }
                }
                item(key = "merge") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { showMergePicker = true },
                            enabled = !busy && finishedAnswers.size >= 2,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text("답변 합치기")
                        }
                        Text(
                            text = "완성된 답변이 2개 이상이면 서로 비교해 하나로 합칩니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                state.merged?.let { merged ->
                    item(key = "merged") {
                        AnswerCard(
                            answer = merged,
                            title = "통합 답변",
                            caption = ServerPresets.display(merged.model),
                            modifier = if (wide) Modifier.width(360.dp) else Modifier.fillMaxWidth(),
                            collapsible = false,
                            openingConversation = state.openingConversation,
                            onStartConversation = {
                                viewModel.startConversation(merged, onOpenConversation)
                            },
                        )
                    }
                }
            }
        }
    }

    if (showAddPicker) {
        ModelPickerSheet(
            title = "비교할 모델 추가",
            selected = null,
            onSelect = { model ->
                showAddPicker = false
                viewModel.addModel(model)
            },
            onDismiss = { showAddPicker = false },
            showAuto = false,
        )
    }
    if (showMergePicker) {
        ModelPickerSheet(
            title = "답변을 합칠 모델 선택",
            selected = state.mergeModel ?: finishedAnswers.firstOrNull()?.model,
            onSelect = { model ->
                showMergePicker = false
                viewModel.mergeAnswers(model)
            },
            onDismiss = { showMergePicker = false },
            showAuto = false,
        )
    }
}

@Composable
private fun AnswerCard(
    answer: CompareAnswer,
    modifier: Modifier = Modifier,
    title: String = ServerPresets.display(answer.model),
    caption: String? = null,
    collapsible: Boolean,
    openingConversation: Boolean,
    onStartConversation: () -> Unit,
) {
    var expanded by rememberSaveable(answer.model, title) { mutableStateOf(false) }
    val isExpanded = !collapsible || expanded
    val snapshot = answer.snapshot

    Card(modifier = modifier) {
        Column(
            modifier = Modifier.padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(enabled = collapsible) { expanded = !expanded }
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    caption?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (collapsible) {
                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (isExpanded) {
                                Icons.Filled.KeyboardArrowUp
                            } else {
                                Icons.Filled.KeyboardArrowDown
                            },
                            contentDescription = if (isExpanded) "접기" else "펼치기",
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    answer.running -> Text(
                        text = snapshot?.status ?: "답변을 기다리는 중…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    snapshot == null -> Text(
                        text = "아직 답변을 요청하지 않았습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    snapshot.status != null -> Text(
                        text = snapshot.status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (snapshot?.text?.isNotBlank() == true) {
                    if (isExpanded) {
                        MarkdownText(snapshot.text)
                    } else {
                        Text(
                            text = snapshot.text,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                snapshot?.error?.let { error ->
                    Text(
                        text = error.userMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "첫 답변 ${durationText(snapshot?.firstTokenMs)} · " +
                        "전체 ${durationText(snapshot?.durationMs)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = snapshot?.usage?.let {
                        "토큰 입력 ${it.promptTokens} · 출력 ${it.completionTokens}"
                    } ?: "토큰 정보 없음",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (snapshot?.usage == null) {
                        "비용 정보 없음"
                    } else {
                        answer.costUsd?.let { String.format(Locale.US, "$%.4f", it) } ?: "가격 모름"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                snapshot?.report?.stop
                    ?.takeIf { it != StopReason.COMPLETE }
                    ?.let { reason ->
                        Text(
                            text = reason.userText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                Button(
                    onClick = onStartConversation,
                    enabled = !answer.running && snapshot?.text?.isNotBlank() == true &&
                        !openingConversation,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "이 답변으로 대화 시작",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private fun durationText(milliseconds: Long?): String =
    milliseconds?.let { String.format(Locale.KOREA, "%.1f초", it / 1000.0) } ?: "—"
