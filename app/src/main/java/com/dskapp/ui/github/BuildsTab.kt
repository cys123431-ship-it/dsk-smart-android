package com.dskapp.ui.github

import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.Job
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.github.Artifact
import com.dskapp.data.github.RunJob
import com.dskapp.data.github.WorkflowRun
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun BuildsTab(viewModel: RepoViewModel, onOpenWork: (Long) -> Unit) {
    val repo by viewModel.repo.collectAsStateWithLifecycle()
    val branch by viewModel.branch.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    var currentOnly by rememberSaveable { mutableStateOf(false) }
    var runs by remember { mutableStateOf<List<WorkflowRun>>(emptyList()) }
    var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
    var selected by remember { mutableStateOf<WorkflowRun?>(null) }
    var jobs by remember { mutableStateOf<List<RunJob>>(emptyList()) }
    var artifacts by remember { mutableStateOf<List<Artifact>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<Job?>(null) }
    val turns = remember { intArrayOf(0) }
    // The run whose jobs and files are shown; until then the lists are unknown, not empty.
    var loadedId by remember { mutableStateOf<Long?>(null) }
    val linkedRepo = repo

    /** Starts over: an answer to what was shown before must not land on the new view. */
    fun load() {
        val current = linkedRepo ?: return
        request?.cancel()
        val turn = ++turns[0]
        loading = true
        request = viewModel.launch {
            try {
                val all = viewModel.api().runs(current.fullName, if (currentOnly) branch else null)
                runs = all
                val id = selectedId
                if (id != null) {
                    selected = all.firstOrNull { it.id == id } ?: selected
                    jobs = viewModel.api().jobs(current.fullName, id)
                    artifacts = viewModel.api().artifacts(current.fullName, id)
                    loadedId = id
                }
            } finally {
                if (turn == turns[0]) loading = false
            }
        }
    }

    fun refresh() {
        if (!loading) load()
    }

    LaunchedEffect(linkedRepo?.key, currentOnly, branch, selectedId) {
        jobs = emptyList()
        artifacts = emptyList()
        loadedId = null
        load()
    }

    val inProgress = runs.any { it.status != "completed" } || selected?.status != null && selected?.status != "completed"
    LaunchedEffect(inProgress, linkedRepo?.key, selectedId, currentOnly) {
        while (inProgress && linkedRepo != null) {
            delay(15_000)
            refresh()
        }
    }

    BackHandler(selectedId != null) {
        selectedId = null
        selected = null
    }

    val currentRun = selected
    if (currentRun != null && linkedRepo != null) {
        BuildDetailContent(
            viewModel = viewModel,
            repoName = linkedRepo.fullName,
            run = currentRun,
            jobs = jobs,
            artifacts = artifacts,
            loaded = loadedId == currentRun.id,
            busy = busy,
            onBack = {
                selectedId = null
                selected = null
            },
            onRefresh = ::refresh,
            onOpenWork = onOpenWork,
        )
    } else {
        BuildListContent(
            runs = runs,
            currentOnly = currentOnly,
            hasRepo = linkedRepo != null,
            loading = loading,
            onCurrentOnly = { currentOnly = it },
            onRefresh = ::refresh,
            onOpen = { id ->
                selectedId = id
                selected = runs.firstOrNull { it.id == id }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BuildListContent(
    runs: List<WorkflowRun>,
    currentOnly: Boolean,
    hasRepo: Boolean,
    loading: Boolean,
    onCurrentOnly: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onOpen: (Long) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("빌드") },
                actions = { IconButton(onClick = onRefresh, enabled = hasRepo && !loading) { Icon(Icons.Filled.Refresh, contentDescription = "새로 고침") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("filters") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !currentOnly, onClick = { onCurrentOnly(false) }, label = { Text("모든 브랜치") })
                    FilterChip(selected = currentOnly, onClick = { onCurrentOnly(true) }, label = { Text("현재 브랜치") })
                }
            }
            if (runs.any { it.status != "completed" }) {
                item("auto") { Text("진행 중인 빌드는 15초마다 자동으로 새로 고칩니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (loading && runs.isEmpty()) {
                item("loading") { CircularProgressIndicator() }
            } else if (!hasRepo) {
                item("no-repo") { Text("저장소를 먼저 연결해 주세요.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (runs.isEmpty()) {
                item("empty") { Text("아직 실행한 빌드가 없습니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(runs, key = { "run-${it.id}" }) { run ->
                    Card(onClick = { onOpen(run.id) }, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            BuildStatusIcon(run.status, run.conclusion)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(run.title.ifBlank { run.name }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${run.name} · ${run.branch}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${buildStatus(run.status, run.conclusion)} · ${run.createdAt.take(10)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BuildDetailContent(
    viewModel: RepoViewModel,
    repoName: String,
    run: WorkflowRun,
    jobs: List<RunJob>,
    artifacts: List<Artifact>,
    loaded: Boolean,
    busy: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenWork: (Long) -> Unit,
) {
    var logJob by remember { mutableStateOf<RunJob?>(null) }
    var confirmRerun by rememberSaveable(run.id) { mutableStateOf(false) }
    var downloading by remember { mutableStateOf<Long?>(null) }
    var progress by remember { mutableStateOf(0L) }

    if (confirmRerun) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirmRerun = false },
            title = { Text("실패한 작업을 다시 실행할까요?") },
            text = { Text("$repoName 저장소의 ${run.branch} 브랜치 빌드 ${run.id}에서 실패한 작업만 다시 실행합니다. 실행 상태와 결과가 다른 사람에게도 보입니다.") },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirmRerun = false
                        viewModel.launch {
                            viewModel.api().rerunFailed(repoName, run.id)
                            viewModel.say("실패한 작업을 다시 실행했습니다.")
                            onRefresh()
                        }
                    },
                ) { Text("다시 실행") }
            },
            dismissButton = { TextButton(onClick = { confirmRerun = false }, enabled = !busy) { Text("취소") } },
        )
    }

    logJob?.let { job ->
        JobLogDialog(viewModel = viewModel, repoName = repoName, job = job, onDismiss = { logJob = null })
    }

    suspend fun failedLogs(): String {
        var result = ""
        for (job in jobs.filter { it.failed }) {
            if (result.length >= 40_000) break
            result += "\n\n[${job.name}]\n" + viewModel.api().jobLog(repoName, job.id)
        }
        return result.takeLast(40_000)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("빌드 ${run.id}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") } },
                actions = { IconButton(onClick = onRefresh, enabled = !busy) { Icon(Icons.Filled.Refresh, contentDescription = "새로 고침") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(run.title.ifBlank { run.name }, style = MaterialTheme.typography.headlineSmall)
                    Text("${run.name} · ${run.branch}", color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(buildStatus(run.status, run.conclusion), color = MaterialTheme.colorScheme.primary)
                    Text("버전: ${run.sha}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (jobs.isEmpty()) {
                item("jobs-empty") { Text(if (loaded) "작업 정보가 없습니다." else if (busy) "불러오는 중…" else "불러오지 못했습니다. 위의 새로 고침을 눌러 주세요.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(jobs, key = { "job-${it.id}" }) { job ->
                    Card {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(job.name, style = MaterialTheme.typography.titleMedium)
                            Text(buildStatus(job.status, job.conclusion), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (job.failedSteps.isNotEmpty()) {
                                Text("실패한 단계: ${job.failedSteps.joinToString(", ")}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            OutlinedButton(onClick = { logJob = job }, modifier = Modifier.fillMaxWidth()) { Text("기록 보기") }
                        }
                    }
                }
            }
            if (jobs.any { it.failed }) {
                item("analyse") {
                    Button(
                        enabled = !busy,
                        onClick = {
                            viewModel.launch {
                                val logs = failedLogs()
                                val id = viewModel.startCode(
                                    request = "Analyse the failed build jobs and explain the causes in Korean.",
                                    material = logs,
                                    analyseOnly = true,
                                )
                                if (id != null) onOpenWork(id)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("실패 원인 분석") }
                }
                item("fix") {
                    Button(
                        enabled = !busy,
                        onClick = {
                            viewModel.launch {
                                val logs = failedLogs()
                                val id = viewModel.startCode(
                                    request = "Find the causes of these failed build jobs and fix them.",
                                    material = logs,
                                    branch = run.branch,
                                )
                                if (id != null) onOpenWork(id)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("원인 찾아 고치기") }
                }
                item("rerun") {
                    OutlinedButton(onClick = { confirmRerun = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("실패한 작업 다시 실행") }
                }
            }
            item("artifacts-title") { Text("결과 파일", style = MaterialTheme.typography.titleMedium) }
            if (artifacts.isEmpty()) {
                item("artifacts-empty") { Text(if (loaded) "받을 수 있는 결과 파일이 없습니다." else if (busy) "불러오는 중…" else "불러오지 못했습니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(artifacts, key = { "artifact-${it.id}" }) { artifact ->
                    Card {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(artifact.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${formatBytes(artifact.size)}${if (artifact.expired) " · 기한 지남" else ""}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (downloading == artifact.id) {
                                LinearProgressIndicator(progress = { if (artifact.size > 0) (progress.toFloat() / artifact.size).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth())
                                Text("${formatBytes(progress)} 받음", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(
                                enabled = !artifact.expired && downloading == null,
                                onClick = {
                                    downloading = artifact.id
                                    progress = 0L
                                    viewModel.launch {
                                        try {
                                            viewModel.library.create("${artifact.name}.zip", "application/zip", "GitHub 빌드") { file ->
                                                viewModel.api().downloadArtifact(repoName, artifact.id, file) { progress = it }
                                            }
                                            viewModel.say("파일함에 저장했습니다.")
                                        } finally {
                                            downloading = null
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(if (artifact.expired) "받을 수 없음" else "받기") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JobLogDialog(viewModel: RepoViewModel, repoName: String, job: RunJob, onDismiss: () -> Unit) {
    var log by remember(job.id) { mutableStateOf("") }
    LaunchedEffect(job.id) {
        viewModel.launch { log = viewModel.api().jobLog(repoName, job.id) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${job.name} 기록", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            SelectionContainer {
                Text(
                    text = log.ifBlank { "기록을 불러오는 중…" },
                    modifier = Modifier.verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    softWrap = false,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
    )
}

private val RunJob.failed get() = conclusion == "failure" || conclusion == "timed_out"

@Composable
private fun BuildStatusIcon(status: String, conclusion: String?) {
    when {
        status != "completed" -> Icon(Icons.Filled.Schedule, contentDescription = "진행 중", tint = MaterialTheme.colorScheme.primary)
        conclusion == "success" -> Icon(Icons.Filled.CheckCircle, contentDescription = "성공", tint = MaterialTheme.colorScheme.primary)
        conclusion == "failure" || conclusion == "timed_out" -> Icon(Icons.Filled.Error, contentDescription = "실패", tint = MaterialTheme.colorScheme.error)
        else -> Icon(Icons.Filled.Cancel, contentDescription = "취소됨", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun buildStatus(status: String, conclusion: String?): String = when {
    status != "completed" -> "진행 중"
    conclusion == "success" -> "성공"
    conclusion == "failure" || conclusion == "timed_out" -> "실패"
    else -> "취소됨"
}

private fun formatBytes(size: Long): String = when {
    size >= 1_048_576 -> String.format(Locale.KOREA, "%.1fMB", size / 1_048_576.0)
    size >= 1_024 -> String.format(Locale.KOREA, "%.1fKB", size / 1_024.0)
    else -> "${size}B"
}
