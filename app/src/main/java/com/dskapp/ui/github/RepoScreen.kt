package com.dskapp.ui.github

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.chat.ConversationEntity
import com.dskapp.data.github.Branch
import com.dskapp.data.github.LinkedRepo
import com.dskapp.data.github.SendScope
import com.dskapp.data.settings.ServerState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RepoScreen(
    viewModel: RepoViewModel,
    onOpenWork: (Long) -> Unit,
    onOpenConversation: (Long) -> Unit,
    onBack: () -> Unit,
) {
    val repo by viewModel.repo.collectAsStateWithLifecycle()
    val branch by viewModel.branch.collectAsStateWithLifecycle()
    val branches by viewModel.branches.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val settings by viewModel.appSettings.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var menuOpen by remember { mutableStateOf(false) }
    var scopeOpen by rememberSaveable { mutableStateOf(false) }
    var conversationsOpen by rememberSaveable { mutableStateOf(false) }
    var newBranchOpen by rememberSaveable { mutableStateOf(false) }
    var selectedTab by rememberSaveable { mutableStateOf(0) }
    val tabTitles = listOf("파일", "요청(PR)", "이슈", "빌드", "릴리즈")

    LaunchedEffect(viewModel.repoKey) {
        viewModel.refresh()
    }
    LaunchedEffect(viewModel, snackbarHostState) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = repo?.fullName ?: "저장소",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BranchSelector(
                            branch = branch,
                            branches = branches,
                            onSelect = viewModel::selectBranch,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "저장소 메뉴")
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("AI에 보낼 범위") },
                                onClick = {
                                    menuOpen = false
                                    scopeOpen = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("대화방 연결") },
                                onClick = {
                                    menuOpen = false
                                    conversationsOpen = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("새 브랜치 만들기") },
                                onClick = {
                                    menuOpen = false
                                    newBranchOpen = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("새로 고침") },
                                enabled = !busy,
                                onClick = {
                                    menuOpen = false
                                    viewModel.refresh(announce = true)
                                },
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (selectedTab == 0 && repo != null) {
                ExtendedFloatingActionButton(
                    onClick = { viewModel.requestAsk() },
                    icon = {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null)
                    },
                    text = { Text("AI에게 부탁") },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                edgePadding = 0.dp,
            ) {
                tabTitles.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title, maxLines = 1) },
                    )
                }
            }
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Box(modifier = Modifier.weight(1f)) {
                when (selectedTab) {
                    0 -> RepoFilesTab(viewModel, onOpenWork)
                    1 -> PullsTab(viewModel, onOpenWork)
                    2 -> IssuesTab(viewModel, onOpenWork)
                    3 -> BuildsTab(viewModel, onOpenWork)
                    4 -> ReleasesTab(viewModel)
                }
            }
        }
    }

    repo?.let { linked ->
        if (scopeOpen) {
            ScopeDialog(
                repo = linked,
                servers = settings.servers.filter { it.isReady },
                onScope = viewModel::setScope,
                onServer = viewModel::setServerAllowed,
                onDismiss = { scopeOpen = false },
            )
        }
        if (conversationsOpen) {
            ConversationsDialog(
                repo = linked,
                conversations = conversations,
                onConnect = viewModel::connectConversation,
                onCreate = viewModel::connectNewConversation,
                onDisconnect = viewModel::disconnectConversation,
                onOpen = {
                    conversationsOpen = false
                    onOpenConversation(it)
                },
                onDismiss = { conversationsOpen = false },
            )
        }
    }
    if (newBranchOpen) {
        NewBranchDialog(
            branch = branch,
            busy = busy,
            onCreate = {
                viewModel.createBranch(it)
                newBranchOpen = false
            },
            onDismiss = { newBranchOpen = false },
        )
    }
}

@Composable
private fun BranchSelector(
    branch: String,
    branches: List<Branch>,
    onSelect: (String) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = branches.filter { it.name.contains(query.trim(), ignoreCase = true) }

    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.heightIn(min = 40.dp),
        ) {
            Icon(
                Icons.Filled.AccountTree,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = branch,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Icon(
                Icons.Filled.ArrowDropDown,
                contentDescription = "브랜치 고르기",
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.width(280.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("브랜치 검색") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                if (filtered.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = if (query.isBlank()) "브랜치를 읽는 중입니다." else "찾은 브랜치가 없습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else {
                    items(filtered, key = { it.name }) { item ->
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(modifier = Modifier.size(24.dp)) {
                                        if (item.name == branch) {
                                            Icon(Icons.Filled.Check, contentDescription = null)
                                        }
                                    }
                                    Column(modifier = Modifier.padding(start = 4.dp)) {
                                        Text(
                                            item.name,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (item.isProtected) {
                                            Text(
                                                "보호된 브랜치",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            },
                            onClick = {
                                onSelect(item.name)
                                expanded = false
                                query = ""
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScopeDialog(
    repo: LinkedRepo,
    servers: List<ServerState>,
    onScope: (SendScope) -> Unit,
    onServer: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("AI에 보낼 범위") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                SendScope.entries.forEach { scope ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .selectable(
                                selected = repo.scope == scope,
                                onClick = { onScope(scope) },
                                role = Role.RadioButton,
                            ),
                    ) {
                        RadioButton(
                            selected = repo.scope == scope,
                            onClick = null,
                        )
                        Text(scope.label)
                    }
                }
                if (repo.isPrivate) {
                    Text(
                        text = "볼 수 있는 서버",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                    )
                    if (servers.isEmpty()) {
                        Text(
                            text = "준비된 AI 서버가 없습니다. 먼저 설정에서 서버를 연결해 주세요.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    servers.forEach { server ->
                        val checked = server.id in repo.allowedServers
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .clickable { onServer(server.id, !checked) },
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { onServer(server.id, it) },
                            )
                            Text(
                                server.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        text = "선택한 서버의 운영자가 저장소 코드를 볼 수 있습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("확인")
            }
        },
    )
}

@Composable
private fun ConversationsDialog(
    repo: LinkedRepo,
    conversations: List<ConversationEntity>,
    onConnect: (Long) -> Unit,
    onCreate: () -> Unit,
    onDisconnect: (Long) -> Unit,
    onOpen: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val connected = conversations.filter { it.id in repo.conversations }
    val available = conversations.filterNot { it.id in repo.conversations }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("대화방 연결") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    "연결된 대화에서는 이 저장소의 작업을 함께 살펴볼 수 있습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onCreate,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 10.dp),
                ) {
                    Text("새 대화 만들기")
                }
                Text("연결된 대화", style = MaterialTheme.typography.titleSmall)
                if (connected.isEmpty()) {
                    Text(
                        "아직 연결한 대화가 없습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                connected.forEach { conversation ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(start = 12.dp),
                        ) {
                            Text(
                                conversation.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { onOpen(conversation.id) }) {
                                Text("열기")
                            }
                            TextButton(onClick = { onDisconnect(conversation.id) }) {
                                Text("연결 해제", maxLines = 1)
                            }
                        }
                    }
                }
                Text(
                    "다른 대화 고르기",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 12.dp),
                )
                if (available.isEmpty()) {
                    Text(
                        "연결할 다른 대화가 없습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                available.forEach { conversation ->
                    Card(
                        onClick = { onConnect(conversation.id) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                conversation.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "이 대화에 저장소를 연결합니다.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("닫기")
            }
        },
    )
}

@Composable
private fun NewBranchDialog(
    branch: String,
    busy: Boolean,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("새 브랜치 만들기") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("브랜치 이름") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "$branch 브랜치의 지금 상태에서 시작합니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && !busy,
                onClick = { onCreate(name) },
            ) {
                Text("만들기")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("취소")
            }
        },
    )
}
