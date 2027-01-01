package com.dskapp.ui.github

import kotlinx.coroutines.Job
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.github.Commit
import com.dskapp.data.github.PullRequest
import com.dskapp.ui.components.MarkdownText

@Composable
fun PullsTab(viewModel: RepoViewModel, onOpenWork: (Long) -> Unit) {
    val repo by viewModel.repo.collectAsStateWithLifecycle()
    val branch by viewModel.branch.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    var state by rememberSaveable { mutableStateOf("open") }
    var pulls by remember { mutableStateOf<List<PullRequest>>(emptyList()) }
    var selectedNumber by rememberSaveable { mutableStateOf<Int?>(null) }
    var detail by remember { mutableStateOf<PullRequest?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<Job?>(null) }
    val turns = remember { intArrayOf(0) }
    val linkedRepo = repo
    val selected = detail

    /** Starts over: an answer to what was shown before must not land on the new view. */
    fun load() {
        val current = linkedRepo ?: return
        request?.cancel()
        val turn = ++turns[0]
        loading = true
        request = viewModel.launch {
            try {
                if (selectedNumber == null) {
                    pulls = viewModel.api().pulls(current.fullName, state)
                } else {
                    val number = selectedNumber ?: return@launch
                    detail = viewModel.api().pull(current.fullName, number)
                }
            } finally {
                if (turn == turns[0]) loading = false
            }
        }
    }

    fun refresh() {
        if (!loading) load()
    }

    LaunchedEffect(linkedRepo?.key, state, selectedNumber) {
        pulls = emptyList()
        detail = null
        load()
    }

    BackHandler(selectedNumber != null || creating) {
        selectedNumber = null
        detail = null
        creating = false
    }

    when {
        creating && linkedRepo != null -> NewPullContent(
            viewModel = viewModel,
            repoName = linkedRepo.fullName,
            head = branch,
            defaultBase = linkedRepo.defaultBranch,
            busy = busy,
            onCreated = { pull ->
                creating = false
                selectedNumber = pull.number
            },
        )

        selected != null && linkedRepo != null -> PullDetailContent(
            viewModel = viewModel,
            repoName = linkedRepo.fullName,
            pull = selected,
            loading = loading,
            busy = busy,
            onBack = {
                selectedNumber = null
                detail = null
            },
            onRefresh = ::refresh,
            onOpenWork = onOpenWork,
        )

        else -> PullListContent(
            pulls = pulls,
            state = state,
            loading = loading,
            hasRepo = linkedRepo != null,
            onState = {
                state = it
                selectedNumber = null
            },
            onRefresh = ::refresh,
            onOpen = { selectedNumber = it },
            onCreate = { creating = true },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullListContent(
    pulls: List<PullRequest>,
    state: String,
    loading: Boolean,
    hasRepo: Boolean,
    onState: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpen: (Int) -> Unit,
    onCreate: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("풀 리퀘스트") },
                actions = {
                    IconButton(onClick = onRefresh, enabled = hasRepo && !loading) {
                        Icon(Icons.Filled.Refresh, contentDescription = "새로 고침")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("filters") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = state == "open", onClick = { onState("open") }, label = { Text("열림") })
                    FilterChip(selected = state == "closed", onClick = { onState("closed") }, label = { Text("닫힘") })
                }
            }
            item("new") {
                Button(onClick = onCreate, enabled = hasRepo, modifier = Modifier.fillMaxWidth()) {
                    Text("새 요청")
                }
            }
            if (loading) {
                item("loading") {
                    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            } else if (!hasRepo) {
                item("no-repo") { Text("저장소를 먼저 연결해 주세요.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (pulls.isEmpty()) {
                item("empty") {
                    Text(
                        if (state == "open") "열려 있는 요청이 없습니다." else "닫힌 요청이 없습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(pulls, key = { "pull-${it.number}" }) { pull ->
                    Card(onClick = { onOpen(pull.number) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("#${pull.number} ${pull.title}", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${pull.head} → ${pull.base}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                when {
                                    pull.merged -> "병합됨"
                                    pull.draft -> "초안"
                                    pull.state == "open" -> "열림"
                                    else -> "닫힘"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullDetailContent(
    viewModel: RepoViewModel,
    repoName: String,
    pull: PullRequest,
    loading: Boolean,
    busy: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenWork: (Long) -> Unit,
) {
    var diff by remember(pull.number) { mutableStateOf("") }
    var diffLoaded by remember(pull.number) { mutableStateOf(false) }
    var mergeMethod by rememberSaveable(pull.number) { mutableStateOf("merge") }
    var confirm by remember { mutableStateOf<String?>(null) }
    val lines = remember(diff) { diff.lineSequence().take(5_000).toList() }

    // Again after a refresh too: "loading" ends, and the request may have new commits.
    LaunchedEffect(repoName, pull.number, pull.headSha, loading) {
        if (loading) return@LaunchedEffect
        diffLoaded = false
        try {
            diff = viewModel.api().pullDiff(repoName, pull.number)
            diffLoaded = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            viewModel.say(e.message ?: "변경 내용을 불러오지 못했습니다.")
        }
    }

    confirm?.let { action ->
        val merging = action == "merge"
        AlertDialog(
            onDismissRequest = { if (!busy) confirm = null },
            title = { Text(if (merging) "요청을 병합할까요?" else "요청을 닫을까요?") },
            text = {
                Text(
                    if (merging) {
                        "$repoName 저장소의 #${pull.number} 요청을 ${pull.base} 브랜치에 병합합니다. 현재 확인한 ${pull.headSha.take(7)} 버전을 기준으로 하며, 결과가 다른 사람에게도 보입니다."
                    } else {
                        "$repoName 저장소의 #${pull.number} 요청을 닫습니다. 닫힌 상태가 다른 사람에게도 보입니다."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirm = null
                        viewModel.launch {
                            if (merging) viewModel.api().merge(repoName, pull.number, pull.headSha, mergeMethod)
                            else viewModel.api().closePull(repoName, pull.number)
                            onRefresh()
                        }
                    },
                ) { Text(if (merging) "병합" else "닫기") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }, enabled = !busy) { Text("취소") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("#${pull.number} 요청", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") } },
                actions = { IconButton(onClick = onRefresh, enabled = !loading) { Icon(Icons.Filled.Refresh, contentDescription = "새로 고침") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("title") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(pull.title, style = MaterialTheme.typography.headlineSmall)
                    Text("${pull.head} → ${pull.base}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        when {
                            pull.merged -> "병합됨"
                            pull.state == "open" -> if (pull.draft) "열림 · 초안" else "열림"
                            else -> "닫힘"
                        },
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        when (pull.mergeable) {
                            null -> "병합 가능 여부를 GitHub가 확인하고 있습니다. 잠시 뒤 새로 고쳐 주세요."
                            true -> "지금 병합할 수 있습니다."
                            false -> "충돌이 있어 바로 병합할 수 없습니다."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text("확인한 버전: ${pull.headSha}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (pull.body.isNotBlank()) item("body") { Card { MarkdownText(pull.body, Modifier.padding(12.dp)) } }
            item("ai") {
                Button(
                    enabled = !busy,
                    onClick = {
                        viewModel.launch {
                            val currentDiff = viewModel.api().pullDiff(repoName, pull.number)
                            val id = viewModel.startCode(
                                request = "Review this pull request for bugs. Write the review in Korean.",
                                files = emptyList(),
                                material = currentDiff.take(60_000),
                                analyseOnly = true,
                                branch = pull.head,
                            )
                            if (id != null) onOpenWork(id)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("AI 검토") }
            }
            if (!pull.merged && pull.state == "open") {
                item("merge-method") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("merge" to "병합", "squash" to "압축", "rebase" to "재배치").forEach { (method, label) ->
                            FilterChip(selected = mergeMethod == method, onClick = { mergeMethod = method }, label = { Text(label) })
                        }
                    }
                }
                item("write-actions") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { confirm = "merge" },
                            enabled = !busy && !pull.draft && pull.mergeable == true,
                            modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                        ) { Text("병합") }
                        OutlinedButton(
                            onClick = { confirm = "close" },
                            enabled = !busy,
                            modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                        ) { Text("닫기") }
                    }
                }
            }
            item("diff-title") {
                Column {
                    Text("변경 내용", style = MaterialTheme.typography.titleMedium)
                    Text("긴 변경 내용은 처음 5,000줄까지 보여 줍니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (diff.isEmpty()) {
                item("diff-empty") { Text(if (diffLoaded) "표시할 변경 내용이 없습니다." else "변경 내용을 아직 불러오지 못했습니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(lines, key = { index -> "diff-$index" }) { line ->
                    val background = when {
                        line.startsWith("+") && !line.startsWith("+++") -> MaterialTheme.colorScheme.primaryContainer
                        line.startsWith("-") && !line.startsWith("---") -> MaterialTheme.colorScheme.errorContainer
                        else -> MaterialTheme.colorScheme.surface
                    }
                    val foreground = when {
                        line.startsWith("+") && !line.startsWith("+++") -> MaterialTheme.colorScheme.onPrimaryContainer
                        line.startsWith("-") && !line.startsWith("---") -> MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Text(
                        line,
                        modifier = Modifier.fillMaxWidth().background(background).padding(horizontal = 6.dp),
                        color = foreground,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        softWrap = false,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewPullContent(
    viewModel: RepoViewModel,
    repoName: String,
    head: String,
    defaultBase: String,
    busy: Boolean,
    onCreated: (PullRequest) -> Unit,
) {
    var base by rememberSaveable(repoName) { mutableStateOf(defaultBase) }
    var title by rememberSaveable(repoName) { mutableStateOf("") }
    var body by rememberSaveable(repoName) { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    if (confirm) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirm = false },
            title = { Text("새 요청을 만들까요?") },
            text = { Text("$repoName 저장소에서 $head 브랜치를 $base 브랜치로 병합하는 요청을 만듭니다. 제목과 내용이 다른 사람에게도 보입니다.") },
            confirmButton = {
                TextButton(
                    enabled = !busy && title.isNotBlank() && base.isNotBlank(),
                    onClick = {
                        confirm = false
                        viewModel.launch {
                            val created = viewModel.api().createPull(repoName, title.trim(), body.trim(), head, base.trim())
                            viewModel.say("새 요청을 만들었습니다.")
                            onCreated(created)
                        }
                    },
                ) { Text("만들기") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }, enabled = !busy) { Text("취소") } },
        )
    }

    Scaffold(topBar = { TopAppBar(title = { Text("새 요청") }) }) { padding ->
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("branches") {
                Column {
                    Text("$head → $base", style = MaterialTheme.typography.titleMedium)
                    Text("현재 브랜치의 변경을 기준 브랜치에 넣는 요청입니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item("base") { OutlinedTextField(value = base, onValueChange = { base = it }, label = { Text("기준 브랜치") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item("title") { OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("제목") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item("body") { OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("설명") }, minLines = 5, modifier = Modifier.fillMaxWidth()) }
            item("ai") {
                OutlinedButton(
                    enabled = !busy && !writing,
                    onClick = {
                        writing = true
                        viewModel.launch {
                            try {
                                val commits = viewModel.api().commits(repoName, head)
                                val material = commits.joinToString("\n\n") { "${it.sha.take(7)} ${it.message}" }
                                val response = viewModel.write(
                                    "Write a Korean pull request title on the first line and a useful description after it, based on these commits.",
                                    material,
                                )
                                val parts = response.lines()
                                title = parts.firstOrNull().orEmpty().removePrefix("#").trim()
                                body = parts.drop(1).joinToString("\n").trim()
                            } finally {
                                writing = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (writing) "AI가 쓰는 중…" else "AI로 쓰기") }
            }
            item("create") {
                Button(onClick = { confirm = true }, enabled = !busy && title.isNotBlank() && base.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text("새 요청 만들기")
                }
            }
        }
    }
}
