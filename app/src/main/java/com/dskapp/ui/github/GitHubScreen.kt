package com.dskapp.ui.github

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.github.GitHubAccount
import com.dskapp.data.github.GitHubApi
import com.dskapp.data.github.LinkedRepo
import com.dskapp.data.github.Repo
import kotlinx.coroutines.launch

private const val TOKEN_URL = "https://github.com/settings/personal-access-tokens/new"

/**
 * Accounts and the repositories the user works with. The repository picker is part of the same
 * list so the whole screen scrolls as one on a small phone.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitHubScreen(
    viewModel: GitHubViewModel,
    onOpenRepo: (key: String) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val picker by viewModel.picker.collectAsStateWithLifecycle()
    val addAccount by viewModel.addAccount.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val listState = rememberLazyListState()

    var query by rememberSaveable { mutableStateOf("") }
    var showConnect by rememberSaveable { mutableStateOf(false) }
    var confirmDisconnect by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmUnlink by rememberSaveable { mutableStateOf<String?>(null) }

    val pickerAccount = state.accounts.firstOrNull { it.id == picker.accountId }
    val shownRepos = remember(picker.items, query) {
        val needle = query.trim()
        if (needle.isEmpty()) picker.items
        else picker.items.filter {
            it.fullName.contains(needle, ignoreCase = true) || it.description.contains(needle, ignoreCase = true)
        }
    }

    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(text)
        viewModel.consumeMessage()
    }

    LaunchedEffect(addAccount.done) {
        if (addAccount.done) {
            showConnect = false
            viewModel.clearAddAccount()
        }
    }

    // A different account starts with an empty search.
    LaunchedEffect(picker.accountId) { query = "" }

    val nearEnd by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf false
            info.totalItemsCount > 0 && last >= info.totalItemsCount - 3
        }
    }
    // Also when a page has arrived and the filtered list is still short: the search goes through all pages.
    LaunchedEffect(nearEnd, picker.accountId, picker.page) {
        if (nearEnd) viewModel.loadMore()
    }

    val openBrowser: (String) -> Unit = { url ->
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { scope.launch { snackbarHostState.showSnackbar("브라우저를 열 수 없습니다.") } }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("GitHub") },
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
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (state.accounts.isEmpty()) {
                item(key = "howto") {
                    HowToConnectCard(
                        onMakeToken = { openBrowser(TOKEN_URL) },
                        onConnect = { showConnect = true },
                    )
                }
            } else {
                item(key = "accounts-title") { SectionTitle("계정") }
                items(state.accounts, key = { "account-${it.id}" }) { account ->
                    AccountCard(
                        account = account,
                        onAddRepo = { viewModel.openPicker(account.id) },
                        onDisconnect = { confirmDisconnect = account.id },
                    )
                }
                item(key = "accounts-add") {
                    OutlinedButton(onClick = { showConnect = true }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("계정 추가")
                    }
                }
            }

            item(key = "repos-title") { SectionTitle("연결한 저장소") }
            if (state.repos.isEmpty()) {
                item(key = "repos-empty") {
                    Text(
                        text = if (state.accounts.isEmpty()) "계정을 연결하면 작업할 저장소를 고를 수 있습니다."
                        else "계정의 '저장소 추가'를 눌러 작업할 저장소를 골라 주세요.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(state.repos, key = { "repo-${it.key}" }) { repo ->
                    RepoCard(
                        repo = repo,
                        onClick = { onOpenRepo(repo.key) },
                        onUnlink = { confirmUnlink = repo.key },
                    )
                }
            }

            if (pickerAccount != null) {
                item(key = "picker-title") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SectionTitle("저장소 추가")
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { viewModel.closePicker() }) { Text("닫기") }
                    }
                }
                item(key = "picker-account") {
                    Text(
                        text = "${pickerAccount.login} 계정의 저장소입니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item(key = "picker-search") {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("저장소 찾기") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                picker.error?.let { error ->
                    item(key = "picker-error") {
                        Column {
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            TextButton(onClick = { viewModel.loadMore() }) { Text("다시 시도") }
                        }
                    }
                }
                items(shownRepos, key = { "pick-${it.fullName}" }) { repo ->
                    RepoPickRow(
                        repo = repo,
                        onClick = { viewModel.link(pickerAccount.id, repo, onOpenRepo) },
                    )
                }
                if (picker.loading) {
                    item(key = "picker-loading") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp))
                        }
                    }
                } else if (shownRepos.isEmpty() && picker.error == null) {
                    item(key = "picker-none") {
                        Text(
                            text = "찾는 저장소가 없습니다. 다른 이름으로 찾아보세요.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (showConnect) {
        // The token lives only while this dialog is shown, never in saved state.
        var token by remember { mutableStateOf("") }
        var server by rememberSaveable { mutableStateOf(GitHubApi.PUBLIC_API) }
        AlertDialog(
            onDismissRequest = {
                if (!addAccount.busy) {
                    showConnect = false
                    viewModel.clearAddAccount()
                }
            },
            title = { Text("계정 연결") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "깃허브에서 만든 토큰을 붙여 넣어 주세요. 토큰은 이 휴대폰에만 암호화해 저장하고 다른 곳으로 보내지 않습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("토큰") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = server,
                        onValueChange = { server = it },
                        label = { Text("회사 서버 주소") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "회사에서 GitHub를 따로 운영할 때만 주소를 바꿔 주세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    addAccount.error?.let { error ->
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (addAccount.busy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("계정을 확인하는 중입니다.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.connect(token, server) },
                    enabled = token.isNotBlank() && !addAccount.busy,
                ) { Text("연결") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showConnect = false
                        viewModel.clearAddAccount()
                    },
                    enabled = !addAccount.busy,
                ) { Text("취소") }
            },
        )
    }

    confirmDisconnect?.let { id ->
        val login = state.accounts.firstOrNull { it.id == id }?.login.orEmpty()
        AlertDialog(
            onDismissRequest = { confirmDisconnect = null },
            title = { Text("계정 끊기") },
            text = {
                Text("$login 계정의 토큰과 연결한 저장소를 이 앱에서 지웁니다. 깃허브에는 아무것도 바뀌지 않습니다.")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.disconnect(id)
                    confirmDisconnect = null
                }) { Text("끊기", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisconnect = null }) { Text("취소") }
            },
        )
    }

    confirmUnlink?.let { key ->
        val name = state.repos.firstOrNull { it.key == key }?.fullName.orEmpty()
        AlertDialog(
            onDismissRequest = { confirmUnlink = null },
            title = { Text("연결 해제") },
            text = {
                Text("$name 저장소의 연결과 대화 목록을 이 앱에서 지웁니다. 깃허브에는 아무것도 바뀌지 않습니다.")
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.unlink(key)
                    confirmUnlink = null
                }) { Text("연결 해제", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnlink = null }) { Text("취소") }
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 4.dp),
    )
}

/** Three short steps for making a fine-grained token, shown before the first account. */
@Composable
private fun HowToConnectCard(onMakeToken: () -> Unit, onConnect: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = "GitHub 계정 연결", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "아직 연결한 계정이 없습니다. 아래 순서로 토큰을 만들면 시작할 수 있습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Step(1, "github.com에서 Settings > Developer settings > Fine-grained tokens를 엽니다.")
            Step(2, "이 앱으로 작업할 저장소를 고릅니다.")
            Step(3, "권한에서 Contents, Pull requests, Issues, Actions는 Read and write, Metadata는 Read로 정합니다.")
            Text(
                text = "만든 토큰은 이 휴대폰에만 암호화해 저장합니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onMakeToken, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("GitHub에서 토큰 만들기")
            }
            OutlinedButton(onClick = onConnect, modifier = Modifier.fillMaxWidth()) {
                Text("계정 연결")
            }
        }
    }
}

@Composable
private fun Step(number: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Text(
            text = "$number.",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(6.dp))
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun AccountCard(account: GitHubAccount, onAddRepo: () -> Unit, onDisconnect: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.login,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (account.api != GitHubApi.PUBLIC_API) {
                    Text(
                        text = account.api,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onAddRepo) { Text("저장소 추가") }
                TextButton(onClick = onDisconnect) {
                    Text("끊기", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun RepoCard(repo: LinkedRepo, onClick: () -> Unit, onUnlink: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (repo.isPrivate) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = "비공개",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = repo.fullName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${if (repo.isPrivate) "비공개" else "공개"} · ${repo.scope.label} · 대화 ${repo.conversations.size}개",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onUnlink) { Text("연결 해제") }
        }
    }
}

@Composable
private fun RepoPickRow(repo: Repo, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (repo.isPrivate) {
                Icon(
                    Icons.Filled.Lock,
                    contentDescription = "비공개",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(6.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = repo.fullName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (repo.description.isNotBlank()) {
                    Text(
                        text = repo.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                Icons.Filled.Add,
                contentDescription = "추가",
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
