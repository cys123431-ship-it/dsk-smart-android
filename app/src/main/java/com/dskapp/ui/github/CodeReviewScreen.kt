package com.dskapp.ui.github

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.github.CodeDraft
import com.dskapp.data.github.DiffHunk
import com.dskapp.data.github.DiffLine
import com.dskapp.data.github.GitHubApi
import com.dskapp.data.github.GitHubRepository
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeReviewScreen(
    viewModel: CodeReviewViewModel,
    onOpenWork: (Long) -> Unit,
    onBack: () -> Unit,
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var retryInstruction by rememberSaveable { mutableStateOf("") }
    var showCommit by rememberSaveable { mutableStateOf(false) }
    var editingPath by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(ui.error) {
        ui.error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeError()
        }
    }
    LaunchedEffect(ui.draft?.commit) {
        if (ui.draft?.commit != null) showCommit = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("코드 변경 검토") },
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (ui.loading) {
                item(key = "loading") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            } else {
                val draft = ui.draft
                if (draft == null) {
                    item(key = "empty") {
                        Text(
                            text = "검토할 변경이 없습니다. 작업이 아직 끝나지 않았거나 모델이 바꿀 내용을 제안하지 않았습니다.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    item(key = "header") {
                        ReviewHeader(draft, ui)
                    }
                    if (draft.commit != null) {
                        item(key = "committed") {
                            CommittedCard(
                                ui = ui,
                                onRetryPull = viewModel::retryPull,
                                onOpenGithub = {
                                    val url = httpsCommitUrl(ui)
                                    if (url != null) {
                                        try {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                        } catch (_: ActivityNotFoundException) {
                                            scope.launch { snackbarHostState.showSnackbar("링크를 열 앱이 없습니다.") }
                                        }
                                    }
                                },
                            )
                        }
                    }
                    if (ui.conflictPaths.isNotEmpty()) {
                        item(key = "conflict") {
                            ConflictCard(
                                paths = ui.conflictPaths,
                                busy = ui.busy,
                                onRecreate = {
                                    viewModel.recreate { id ->
                                        retryInstruction = ""
                                        onOpenWork(id)
                                    }
                                },
                                onDismiss = viewModel::dismissConflict,
                            )
                        }
                    }
                    items(ui.files, key = { "file:${it.path}" }) { file ->
                        ReviewFileCard(
                            file = file,
                            enabled = !ui.busy,
                            onToggleFile = { viewModel.toggleFile(file.path) },
                            onToggleHunk = { viewModel.toggleHunk(file.path, it) },
                            onEdit = { editingPath = file.path },
                        )
                    }
                    if (draft.commit == null) {
                        item(key = "commit-action") {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "고른 변경만 GitHub에 바로 올립니다. 지금 ${ui.selectedCount}개 파일을 골랐습니다.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(
                                    onClick = { showCommit = true },
                                    enabled = ui.selectedCount > 0 && ui.repo != null && !ui.busy && !ui.writing,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                                ) {
                                    Text("커밋하기")
                                }
                            }
                        }
                    }
                    if (ui.spec != null) {
                        item(key = "retry") {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("다시 부탁하기", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = "같은 요청과 이 초안의 파일로 새 작업을 시작합니다. 추가 지시만 더해 주세요.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    OutlinedTextField(
                                        value = retryInstruction,
                                        onValueChange = { retryInstruction = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        label = { Text("추가 지시") },
                                        minLines = 2,
                                        maxLines = 6,
                                        enabled = !ui.busy,
                                    )
                                    Button(
                                        onClick = {
                                            viewModel.retry(retryInstruction) { id ->
                                                retryInstruction = ""
                                                onOpenWork(id)
                                            }
                                        },
                                        enabled = retryInstruction.isNotBlank() && !ui.busy,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                                    ) {
                                        if (ui.busy) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                        }
                                        Text("새 작업 시작")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val draft = ui.draft
    val repo = ui.repo
    if (showCommit && draft != null && repo != null && draft.commit == null) {
        CommitSheet(
            ui = ui,
            onDismiss = { showCommit = false },
            onCommit = { options -> viewModel.commit(options) { showCommit = false } },
            onGenerateMessage = { result -> viewModel.generateCommitMessage(result) },
        )
    }

    val editingFile = ui.files.firstOrNull { it.path == editingPath }
    if (editingFile != null && editingFile.new != null && editingFile.kind != ReviewFileKind.DELETED) {
        FileEditorSheet(
            file = editingFile,
            enabled = !ui.busy,
            onDismiss = { editingPath = null },
            onSave = {
                viewModel.replaceFile(editingFile.path, it)
                editingPath = null
            },
        )
    }
}

@Composable
private fun ReviewHeader(draft: CodeDraft, ui: CodeReviewUiState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = ui.repo?.fullName ?: draft.repoKey.substringAfter('/'),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "기준 브랜치: ${draft.branch}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "파일 ${draft.files.size}개 · +${ui.added} −${ui.removed}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = draft.summary,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CommittedCard(
    ui: CodeReviewUiState,
    onRetryPull: () -> Unit,
    onOpenGithub: () -> Unit,
) {
    val draft = ui.draft ?: return
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("GitHub에 올렸습니다", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "커밋: ${draft.commit.orEmpty()}",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "브랜치: ${draft.committedTo.orEmpty()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (ui.prRetryAvailable) {
                Text(
                    text = "커밋은 끝났고 변경 요청만 만들면 됩니다. 커밋은 다시 올리지 않습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Button(
                    onClick = onRetryPull,
                    enabled = !ui.busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                ) {
                    Text("PR만 다시 만들기")
                }
            }
            if (httpsCommitUrl(ui) != null) {
                TextButton(
                    onClick = onOpenGithub,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                ) {
                    Icon(Icons.Filled.OpenInNew, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("GitHub에서 열기")
                }
            }
        }
    }
}

@Composable
private fun ConflictCard(
    paths: List<String>,
    busy: Boolean,
    onRecreate: () -> Unit,
    onDismiss: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("최신 코드와 겹칩니다", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "읽은 뒤 다른 변경이 생겨 덮어쓰지 않았습니다:\n" +
                    paths.take(8).joinToString("\n") +
                    if (paths.size > 8) "\n외 ${paths.size - 8}개" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 12,
                overflow = TextOverflow.Ellipsis,
            )
            Button(
                onClick = onRecreate,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
            ) {
                Text("최신 코드로 다시 만들기")
            }
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 40.dp)) {
                Text("닫기")
            }
        }
    }
}

@Composable
private fun ReviewFileCard(
    file: ReviewFileState,
    enabled: Boolean,
    onToggleFile: () -> Unit,
    onToggleHunk: (Int) -> Unit,
    onEdit: () -> Unit,
) {
    var expanded by rememberSaveable(file.path) { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clickable { expanded = !expanded }
                    .padding(vertical = 6.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = file.path,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val kind = when (file.kind) {
                    ReviewFileKind.NEW -> "새 파일"
                    ReviewFileKind.MODIFIED -> "수정"
                    ReviewFileKind.DELETED -> "삭제"
                }
                Text(
                    text = "$kind · +${file.added} −${file.removed}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val toggleState = when {
                file.kind == ReviewFileKind.MODIFIED && file.chosenHunks.isEmpty() -> ToggleableState.Off
                file.kind == ReviewFileKind.MODIFIED && file.chosenHunks.size < file.hunks.size -> ToggleableState.Indeterminate
                file.kind == ReviewFileKind.MODIFIED -> ToggleableState.On
                file.selected -> ToggleableState.On
                else -> ToggleableState.Off
            }
            TriStateCheckbox(
                state = toggleState,
                onClick = onToggleFile,
                enabled = enabled,
            )
            IconButton(onClick = { expanded = !expanded }) {
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    contentDescription = if (expanded) "접기" else "펼치기",
                )
            }
        }
        if (expanded) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (file.kind == ReviewFileKind.MODIFIED) {
                        "파일 전체 상자는 모든 부분을 고르거나 뺍니다. 원하는 부분만 따로 고를 수도 있습니다."
                    } else {
                        "이 파일은 전체 변경만 고르거나 뺄 수 있습니다."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (file.new != null && file.kind != ReviewFileKind.DELETED) {
                    TextButton(
                        onClick = onEdit,
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("글 직접 고치기")
                    }
                }
                if (file.kind == ReviewFileKind.MODIFIED && file.hunks.isEmpty()) {
                    Text(
                        text = "기존 내용과 같아 커밋할 변경이 없습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                file.hunks.forEachIndexed { index, hunk ->
                    HunkCard(
                        index = index,
                        hunk = hunk,
                        checked = index in file.chosenHunks,
                        enabled = enabled,
                        onChecked = { onToggleHunk(index) },
                    )
                }
            }
        }
    }
}

@Composable
private fun HunkCard(
    index: Int,
    hunk: DiffHunk,
    checked: Boolean,
    enabled: Boolean,
    onChecked: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = checked, onCheckedChange = { onChecked() }, enabled = enabled)
                Text("부분 ${index + 1} 반영", style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                text = "왼쪽 숫자는 기존 줄, 오른쪽 숫자는 새 줄입니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.padding(top = 4.dp))
            Column(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                hunk.lines.forEach { line -> DiffLineRow(line) }
            }
        }
    }
}

@Composable
private fun DiffLineRow(line: DiffLine) {
    val rowModifier = when (line.kind) {
        DiffLine.Kind.ADDED -> Modifier.background(MaterialTheme.colorScheme.primaryContainer)
        DiffLine.Kind.REMOVED -> Modifier.background(MaterialTheme.colorScheme.errorContainer)
        DiffLine.Kind.SAME -> Modifier
    }
    val contentColor = when (line.kind) {
        DiffLine.Kind.ADDED -> MaterialTheme.colorScheme.onPrimaryContainer
        DiffLine.Kind.REMOVED -> MaterialTheme.colorScheme.onErrorContainer
        DiffLine.Kind.SAME -> MaterialTheme.colorScheme.onSurface
    }
    val prefix = when (line.kind) {
        DiffLine.Kind.ADDED -> "+"
        DiffLine.Kind.REMOVED -> "−"
        DiffLine.Kind.SAME -> " "
    }
    Row(
        modifier = rowModifier.padding(horizontal = 4.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = line.oldNumber?.toString().orEmpty(),
            modifier = Modifier.width(36.dp),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = contentColor,
            textAlign = TextAlign.End,
            maxLines = 1,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = line.newNumber?.toString().orEmpty(),
            modifier = Modifier.width(36.dp),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = contentColor,
            textAlign = TextAlign.End,
            maxLines = 1,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = prefix,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = contentColor,
        )
        Text(
            text = line.text,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommitSheet(
    ui: CodeReviewUiState,
    onDismiss: () -> Unit,
    onCommit: (CommitOptions) -> Unit,
    onGenerateMessage: ((String) -> Unit) -> Unit,
) {
    val draft = ui.draft ?: return
    val repo = ui.repo ?: return
    var newBranch by rememberSaveable { mutableStateOf(true) }
    var branch by rememberSaveable(draft.repoKey, draft.baseCommit) {
        mutableStateOf(GitHubRepository.branchName(draft.summary))
    }
    var message by rememberSaveable(draft.repoKey, draft.baseCommit) { mutableStateOf(summaryLine(draft.summary)) }
    var makePull by rememberSaveable { mutableStateOf(true) }
    var pullTitle by rememberSaveable(draft.repoKey, draft.baseCommit) { mutableStateOf(summaryLine(draft.summary)) }
    var pullBody by rememberSaveable(draft.repoKey, draft.baseCommit) { mutableStateOf(draft.summary) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    // The snackbar of the screen is hidden behind this sheet.
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ui.error) { ui.error?.let { problem = it } }
    LaunchedEffect(ui.busy, ui.writing) { if (ui.busy || ui.writing) problem = null }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("커밋하기", style = MaterialTheme.typography.titleLarge)
            Text(
                text = "고른 ${ui.selectedCount}개 파일을 ${repo.fullName} 에 올립니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text("어디에 올릴까요?", style = MaterialTheme.typography.titleMedium)
            BranchChoice(
                selected = newBranch,
                text = "새 브랜치",
                onClick = { newBranch = true },
            )
            if (newBranch) {
                val validBranch = CodeReviewViewModel.isValidBranchName(branch)
                OutlinedTextField(
                    value = branch,
                    onValueChange = { branch = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("브랜치 이름") },
                    singleLine = true,
                    isError = !validBranch,
                    supportingText = {
                        Text(
                            text = if (validBranch) {
                                "기준 커밋에서 새 브랜치를 만듭니다."
                            } else {
                                "영문, 숫자와 . _ / - 만 쓰고, 빈 부분이나 ..는 넣을 수 없습니다."
                            },
                            color = if (validBranch) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    },
                    enabled = !ui.busy,
                )
            }
            BranchChoice(
                selected = !newBranch,
                text = "지금 브랜치 (${draft.branch})",
                onClick = {
                    newBranch = false
                    makePull = false
                },
            )
            if (!newBranch && draft.branch == repo.defaultBranch) {
                Text(
                    text = "지금 브랜치는 저장소의 기본 브랜치입니다. 고른 변경이 기본 브랜치에 바로 커밋됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            OutlinedTextField(
                value = message,
                onValueChange = { message = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("커밋 메시지") },
                minLines = 2,
                maxLines = 6,
                enabled = !ui.busy,
            )
            TextButton(
                onClick = { onGenerateMessage { message = it } },
                enabled = !ui.busy && !ui.writing && ui.selectedCount > 0,
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                if (ui.writing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Filled.AutoAwesome, contentDescription = null)
                }
                Spacer(Modifier.width(8.dp))
                Text(if (ui.writing) "커밋 메시지를 쓰는 중" else "AI로 쓰기")
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = makePull,
                    onCheckedChange = { makePull = it },
                    enabled = newBranch && !ui.busy,
                )
                Text("변경 요청(PR)도 만들기")
            }
            if (makePull && newBranch) {
                Text(
                    text = "커밋한 뒤 기본 브랜치(${repo.defaultBranch})로 변경 요청을 만듭니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = pullTitle,
                    onValueChange = { pullTitle = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("PR 제목") },
                    singleLine = true,
                    enabled = !ui.busy,
                )
                OutlinedTextField(
                    value = pullBody,
                    onValueChange = { pullBody = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                    label = { Text("PR 내용") },
                    minLines = 4,
                    maxLines = 10,
                    enabled = !ui.busy,
                )
            }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 40.dp)) {
                    Text("취소")
                }
                val valid = ui.selectedCount > 0 && message.isNotBlank() &&
                    (!newBranch || CodeReviewViewModel.isValidBranchName(branch)) &&
                    (!makePull || !newBranch || pullTitle.isNotBlank())
                Button(
                    onClick = { confirm = true },
                    enabled = valid && !ui.busy && !ui.writing,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    Text("확인하기")
                }
            }
        }
    }

    if (confirm) {
        val target = if (newBranch) branch.trim() else draft.branch
        AlertDialog(
            onDismissRequest = { if (!ui.busy) confirm = false },
            title = { Text("지금 GitHub에 올릴까요?") },
            text = {
                Text(
                    text = "저장소: ${repo.fullName}\n브랜치: $target\n파일: ${ui.selectedCount}개\n\n" +
                        "확인하는 즉시 GitHub에 커밋됩니다." +
                        if (makePull && newBranch) " 이어서 변경 요청도 만듭니다." else "",
                    maxLines = 10,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirm = false
                        onCommit(
                            CommitOptions(
                                newBranch = newBranch,
                                branch = branch,
                                message = message,
                                makePull = makePull && newBranch,
                                pullTitle = pullTitle,
                                pullBody = pullBody,
                            )
                        )
                    },
                    enabled = !ui.busy,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    Text("GitHub에 올리기")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirm = false },
                    enabled = !ui.busy,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    Text("취소")
                }
            },
        )
    }
}

@Composable
private fun BranchChoice(selected: Boolean, text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, onClick = onClick, role = Role.RadioButton),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(text = text, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileEditorSheet(
    file: ReviewFileState,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by rememberSaveable(file.path) { mutableStateOf(file.new.orEmpty()) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("글 직접 고치기", style = MaterialTheme.typography.titleLarge)
            Text(
                text = file.path,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "이 내용으로 바꾸면 바뀐 부분을 다시 계산하고 모두 고릅니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().heightIn(min = 280.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                enabled = enabled,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 40.dp)) {
                    Text("취소")
                }
                Button(
                    onClick = { onSave(text) },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    Text("이 내용으로 바꾸기")
                }
            }
        }
    }
}

private fun summaryLine(summary: String): String =
    summary.lineSequence().firstOrNull()?.trim().orEmpty().take(72)

private fun httpsCommitUrl(ui: CodeReviewUiState): String? {
    val draft = ui.draft ?: return null
    draft.pullUrl?.let { url ->
        if (Uri.parse(url).scheme.equals("https", ignoreCase = true)) return url
    }
    val commit = draft.commit ?: return null
    val fullName = ui.repo?.fullName ?: draft.repoKey.substringAfter('/')
    val base = when (val api = ui.accountApi) {
        null, GitHubApi.PUBLIC_API -> "https://github.com"
        else -> api.removeSuffix("/api/v3")
    }
    if (Uri.parse(base).scheme != "https") return null
    return "$base/$fullName/commit/$commit"
}
