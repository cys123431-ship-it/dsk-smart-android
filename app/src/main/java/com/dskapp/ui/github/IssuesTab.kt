package com.dskapp.ui.github

import kotlinx.coroutines.Job
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.github.Comment
import com.dskapp.data.github.Issue
import com.dskapp.ui.components.MarkdownText

@Composable
fun IssuesTab(viewModel: RepoViewModel, onOpenWork: (Long) -> Unit) {
    val repo by viewModel.repo.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    var state by rememberSaveable { mutableStateOf("open") }
    var issues by remember { mutableStateOf<List<Issue>>(emptyList()) }
    var number by rememberSaveable { mutableStateOf<Int?>(null) }
    var issue by remember { mutableStateOf<Issue?>(null) }
    var comments by remember { mutableStateOf<List<Comment>>(emptyList()) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<Job?>(null) }
    val turns = remember { intArrayOf(0) }
    val linkedRepo = repo

    /** Starts over: an answer to what was shown before must not land on the new view. */
    fun load() {
        val current = linkedRepo ?: return
        request?.cancel()
        val turn = ++turns[0]
        loading = true
        request = viewModel.launch {
            try {
                val selected = number
                if (selected == null) {
                    issues = viewModel.api().issues(current.fullName, state)
                } else {
                    issue = viewModel.api().issue(current.fullName, selected)
                    comments = viewModel.api().comments(current.fullName, selected)
                }
            } finally {
                if (turn == turns[0]) loading = false
            }
        }
    }

    fun refresh() {
        if (!loading) load()
    }

    LaunchedEffect(linkedRepo?.key, state, number) {
        issue = null
        comments = emptyList()
        load()
    }

    BackHandler(number != null || creating) {
        number = null
        issue = null
        creating = false
    }

    when {
        creating && linkedRepo != null -> NewIssueContent(
            viewModel = viewModel,
            repoName = linkedRepo.fullName,
            busy = busy,
            onBack = { creating = false },
            onCreated = {
                creating = false
                number = it.number
            },
        )

        issue != null && linkedRepo != null -> IssueDetailContent(
            viewModel = viewModel,
            repoName = linkedRepo.fullName,
            issue = issue!!,
            comments = comments,
            busy = busy,
            onBack = { number = null },
            onRefresh = ::refresh,
            onOpenWork = onOpenWork,
        )

        else -> IssueListContent(
            issues = issues,
            state = state,
            hasRepo = linkedRepo != null,
            loading = loading,
            onState = { state = it },
            onRefresh = ::refresh,
            onOpen = { number = it },
            onCreate = { creating = true },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IssueListContent(
    issues: List<Issue>,
    state: String,
    hasRepo: Boolean,
    loading: Boolean,
    onState: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpen: (Int) -> Unit,
    onCreate: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("이슈") },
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
                    FilterChip(selected = state == "open", onClick = { onState("open") }, label = { Text("열림") })
                    FilterChip(selected = state == "closed", onClick = { onState("closed") }, label = { Text("닫힘") })
                }
            }
            item("new") { Button(onClick = onCreate, enabled = hasRepo, modifier = Modifier.fillMaxWidth()) { Text("새 이슈") } }
            if (loading) {
                item("loading") { Text("불러오는 중…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (!hasRepo) {
                item("no-repo") { Text("저장소를 먼저 연결해 주세요.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (issues.isEmpty()) {
                item("empty") {
                    Text(
                        if (state == "open") "열려 있는 이슈가 없습니다." else "닫힌 이슈가 없습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(issues, key = { "issue-${it.number}" }) { issue ->
                    Card(onClick = { onOpen(issue.number) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("#${issue.number} ${issue.title}", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${issue.author} · 댓글 ${issue.comments}개", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (issue.state == "open") "열림" else "닫힘", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IssueDetailContent(
    viewModel: RepoViewModel,
    repoName: String,
    issue: Issue,
    comments: List<Comment>,
    busy: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpenWork: (Long) -> Unit,
) {
    var commentText by rememberSaveable(issue.number) { mutableStateOf("") }
    var confirm by remember { mutableStateOf<String?>(null) }
    val allText = remember(issue, comments) {
        buildString {
            append(issue.body)
            comments.forEach { append("\n\n").append(it.author).append(":\n").append(it.body) }
        }
    }

    confirm?.let { action ->
        val reopen = action == "reopen"
        val commenting = action == "comment"
        AlertDialog(
            onDismissRequest = { if (!busy) confirm = null },
            title = { Text(if (commenting) "댓글을 남길까요?" else if (reopen) "이슈를 다시 열까요?" else "이슈를 닫을까요?") },
            text = {
                Text(
                    when {
                        commenting -> "$repoName 저장소의 #${issue.number} 이슈에 댓글을 남깁니다. 작성한 내용이 다른 사람에게도 보입니다."
                        reopen -> "$repoName 저장소의 #${issue.number} 이슈를 다시 엽니다. 바뀐 상태가 다른 사람에게도 보입니다."
                        else -> "$repoName 저장소의 #${issue.number} 이슈를 닫습니다. 바뀐 상태가 다른 사람에게도 보입니다."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        confirm = null
                        viewModel.launch {
                            if (commenting) viewModel.api().comment(repoName, issue.number, commentText.trim())
                            else viewModel.api().setIssueOpen(repoName, issue.number, reopen)
                            if (commenting) {
                                commentText = ""
                                viewModel.say("댓글을 남겼습니다.")
                            }
                            onRefresh()
                        }
                    },
                ) { Text(if (commenting) "남기기" else if (reopen) "다시 열기" else "닫기") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }, enabled = !busy) { Text("취소") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("#${issue.number} 이슈") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") } },
                actions = { IconButton(onClick = onRefresh, enabled = !busy) { Icon(Icons.Filled.Refresh, contentDescription = "새로 고침") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(issue.title, style = MaterialTheme.typography.headlineSmall)
                    Text("${issue.author} · ${if (issue.state == "open") "열림" else "닫힘"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (issue.body.isNotBlank()) item("body") { Card { MarkdownText(issue.body, Modifier.padding(12.dp)) } }
            item("ai") {
                Button(
                    enabled = !busy,
                    onClick = {
                        viewModel.launch {
                            val id = viewModel.startCode(
                                request = "Solve issue #${issue.number}: ${issue.title}. Use the issue and comments below.",
                                material = allText,
                            )
                            if (id != null) onOpenWork(id)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("AI로 해결하기") }
            }
            if (comments.isEmpty()) {
                item("comments-empty") { Text("아직 댓글이 없습니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(comments, key = { "comment-${it.date}-${it.author}-${comments.indexOf(it)}" }) { comment ->
                    Card {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${comment.author} · ${comment.date.take(10)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            MarkdownText(comment.body)
                        }
                    }
                }
            }
            item("comment-input") {
                OutlinedTextField(
                    value = commentText,
                    onValueChange = { commentText = it },
                    label = { Text("댓글 쓰기") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item("comment-submit") {
                Button(onClick = { confirm = "comment" }, enabled = !busy && commentText.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("댓글 남기기") }
            }
            item("state") {
                OutlinedButton(onClick = { confirm = if (issue.state == "open") "close" else "reopen" }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (issue.state == "open") "이슈 닫기" else "이슈 다시 열기")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewIssueContent(
    viewModel: RepoViewModel,
    repoName: String,
    busy: Boolean,
    onBack: () -> Unit,
    onCreated: (Issue) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirm = false },
            title = { Text("새 이슈를 만들까요?") },
            text = { Text("$repoName 저장소에 새 이슈를 만듭니다. 제목과 내용이 다른 사람에게도 보입니다.") },
            confirmButton = {
                TextButton(
                    enabled = !busy && title.isNotBlank(),
                    onClick = {
                        confirm = false
                        viewModel.launch {
                            val created = viewModel.api().createIssue(repoName, title.trim(), body.trim())
                            viewModel.say("새 이슈를 만들었습니다.")
                            onCreated(created)
                        }
                    },
                ) { Text("만들기") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }, enabled = !busy) { Text("취소") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("새 이슈") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로") } })
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("title") { OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("제목") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item("body") { OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("내용") }, minLines = 8, modifier = Modifier.fillMaxWidth()) }
            item("create") { Button(onClick = { confirm = true }, enabled = !busy && title.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("새 이슈 만들기") } }
        }
    }
}
