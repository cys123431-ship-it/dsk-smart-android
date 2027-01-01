package com.dskapp.ui.mcp

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.mcp.McpAuth
import com.dskapp.data.mcp.McpPrompt
import com.dskapp.data.mcp.McpServer
import com.dskapp.data.mcp.McpServerInfo
import com.dskapp.data.mcp.McpTool
import com.dskapp.data.mcp.McpTransport
import com.dskapp.data.tools.ToolPolicy
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpScreen(
    viewModel: McpViewModel,
    onOpenLog: () -> Unit,
    onUseText: (String) -> Unit,
    onBack: () -> Unit,
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val serverInfo by viewModel.serverInfo.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val resource by viewModel.resource.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var activePromptName by rememberSaveable { mutableStateOf<String?>(null) }

    val selectedServer = servers.firstOrNull { it.id == selectedServerId }
    val editorServer = when (val id = editingServerId) {
        null -> null
        "" -> McpServer(id = "", name = "", url = "")
        else -> servers.firstOrNull { it.id == id }
    }
    val activePrompt = selectedServer?.prompts?.firstOrNull { it.name == activePromptName }

    fun closeDetail() {
        selectedServerId = null
        activePromptName = null
        viewModel.clearPrompt()
    }

    BackHandler(enabled = selectedServer != null) { closeDetail() }

    LaunchedEffect(notice) {
        notice?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeNotice()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = selectedServer?.name ?: "MCP 서버",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { if (selectedServer == null) onBack() else closeDetail() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
                actions = {
                    if (selectedServer == null) {
                        IconButton(onClick = onOpenLog) {
                            Icon(Icons.Filled.History, contentDescription = "도구 기록")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            if (selectedServer == null) {
                ExtendedFloatingActionButton(
                    onClick = { editingServerId = "" },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("서버 추가") },
                )
            }
        },
    ) { innerPadding ->
        if (selectedServer == null) {
            ServerList(
                servers = servers,
                refreshing = refreshing,
                contentPadding = innerPadding,
                onOpen = { selectedServerId = it },
                onAdd = { editingServerId = "" },
                onEnabled = viewModel::setEnabled,
            )
        } else {
            ServerDetail(
                server = selectedServer,
                info = serverInfo[selectedServer.id],
                isRefreshing = selectedServer.id in refreshing,
                contentPadding = innerPadding,
                onRefresh = { viewModel.refresh(selectedServer.id) },
                onEdit = { editingServerId = selectedServer.id },
                onDelete = {
                    viewModel.remove(selectedServer.id)
                    closeDetail()
                },
                onPolicy = { tool, policy ->
                    viewModel.setPolicy(selectedServer.id, tool, policy)
                },
                onOpenResource = { viewModel.openResource(selectedServer.id, it) },
                onOpenPrompt = {
                    viewModel.clearPrompt()
                    activePromptName = it.name
                },
            )
        }
    }

    editorServer?.let { server ->
        ServerEditorDialog(
            server = server,
            hasSecret = viewModel.hasSecret(server.id),
            viewModel = viewModel,
            onDismiss = { editingServerId = null },
            onSaved = { id ->
                editingServerId = null
                selectedServerId = id
                activePromptName = null
                viewModel.refresh(id)
            },
        )
    }

    resource?.let { state ->
        ModalBottomSheet(onDismissRequest = viewModel::dismissResource) {
            ResourceContent(
                state = state,
                onUseText = {
                    onUseText(state.text)
                    viewModel.dismissResource()
                },
            )
        }
    }

    if (selectedServer != null && activePrompt != null) {
        PromptDialog(
            viewModel = viewModel,
            serverId = selectedServer.id,
            prompt = activePrompt,
            onDismiss = {
                activePromptName = null
                viewModel.clearPrompt()
            },
            onUseText = {
                onUseText(it)
                activePromptName = null
                viewModel.clearPrompt()
            },
        )
    }
}

@Composable
private fun ServerList(
    servers: List<McpServer>,
    refreshing: Set<String>,
    contentPadding: PaddingValues,
    onOpen: (String) -> Unit,
    onAdd: () -> Unit,
    onEnabled: (String, Boolean) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding),
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (servers.isEmpty()) {
            item(key = "empty") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "MCP 서버는 다른 프로그램이나 서비스의 도구를 대화에서 쓰게 해 줍니다. 서버를 추가하면 도구, 자료, 프롬프트를 연결할 수 있습니다.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "연결한 뒤 각 도구가 실행되기 전에 물어볼지 정할 수 있습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) {
                            Text("서버 추가")
                        }
                    }
                }
            }
        } else {
            items(servers, key = { "server_${it.id}" }) { server ->
                ServerCard(
                    server = server,
                    isRefreshing = server.id in refreshing,
                    onOpen = { onOpen(server.id) },
                    onEnabled = { onEnabled(server.id, it) },
                )
            }
        }
    }
}

@Composable
private fun ServerCard(
    server: McpServer,
    isRefreshing: Boolean,
    onOpen: () -> Unit,
    onEnabled: (Boolean) -> Unit,
) {
    val formatter = remember { SimpleDateFormat("MM.dd HH:mm", Locale.KOREA) }
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = server.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = hostOf(server.url),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isRefreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            ServerStatus(server = server, checkedTime = formatter.format(Date(server.checkedAt)))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "모든 대화에서 쓰기",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(checked = server.isEnabled, onCheckedChange = onEnabled)
            }
        }
    }
}

@Composable
private fun ServerStatus(server: McpServer, checkedTime: String) {
    if (server.problem != null) {
        Text(
            text = server.problem,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    } else {
        Text(
            text = if (server.checkedAt == 0L) "아직 연결을 확인하지 않았습니다." else "연결됨 · 도구 ${server.tools.size}개 · $checkedTime",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ServerDetail(
    server: McpServer,
    info: McpServerInfo?,
    isRefreshing: Boolean,
    contentPadding: PaddingValues,
    onRefresh: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onPolicy: (McpTool, ToolPolicy) -> Unit,
    onOpenResource: (com.dskapp.data.mcp.McpResource) -> Unit,
    onOpenPrompt: (McpPrompt) -> Unit,
) {
    var selectedTab by rememberSaveable(server.id) { mutableStateOf(0) }
    var deleteRequested by rememberSaveable(server.id) { mutableStateOf(false) }
    var pendingAllowName by rememberSaveable(server.id) { mutableStateOf<String?>(null) }
    val pendingAllowTool = server.tools.firstOrNull { it.name == pendingAllowName }
    val formatter = remember { SimpleDateFormat("MM.dd HH:mm", Locale.KOREA) }
    val tabs = listOf("도구", "자료", "프롬프트")

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "summary") {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = hostOf(server.url),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    ServerStatus(server = server, checkedTime = formatter.format(Date(server.checkedAt)))
                    info?.let {
                        Text(
                            text = listOf(it.name, it.version).filter { part -> part.isNotBlank() }
                                .joinToString(" · "),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        if (it.instructions.isNotBlank()) {
                            Text(
                                text = it.instructions,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        item(key = "actions") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Button(onClick = onRefresh, enabled = !isRefreshing) {
                    if (isRefreshing) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("연결 검사")
                }
                OutlinedButton(onClick = onEdit) { Text("수정") }
                OutlinedButton(onClick = { deleteRequested = true }) {
                    Text("삭제", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        item(key = "tabs") {
            TabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, label ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(label) },
                    )
                }
            }
        }
        when (selectedTab) {
            0 -> {
                if (server.tools.isEmpty()) {
                    item(key = "tools_empty") {
                        EmptySectionText("연결 검사를 하면 이 서버의 도구가 여기에 나타납니다.")
                    }
                } else {
                    itemsIndexed(
                        items = server.tools,
                        key = { index, tool -> "tool_${index}_${tool.name}" },
                    ) { _, tool ->
                        ToolCard(
                            server = server,
                            tool = tool,
                            onPolicy = { policy ->
                                if (policy == ToolPolicy.ALLOW && server.policyOf(tool) != ToolPolicy.ALLOW) {
                                    pendingAllowName = tool.name
                                } else {
                                    onPolicy(tool, policy)
                                }
                            },
                        )
                    }
                }
            }

            1 -> {
                if (server.resources.isEmpty()) {
                    item(key = "resources_empty") {
                        EmptySectionText("이 서버가 제공하는 자료가 없습니다.")
                    }
                } else {
                    itemsIndexed(
                        items = server.resources,
                        key = { index, resource -> "resource_${index}_${resource.uri}" },
                    ) { _, resource ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = resource.title.ifBlank { resource.uri },
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (resource.description.isNotBlank()) {
                                    Text(
                                        text = resource.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = resource.uri,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                OutlinedButton(onClick = { onOpenResource(resource) }) {
                                    Text("자료 열기")
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                if (server.prompts.isEmpty()) {
                    item(key = "prompts_empty") {
                        EmptySectionText("이 서버가 제공하는 프롬프트가 없습니다.")
                    }
                } else {
                    itemsIndexed(
                        items = server.prompts,
                        key = { index, prompt -> "prompt_${index}_${prompt.name}" },
                    ) { _, prompt ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = prompt.title.ifBlank { prompt.name },
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (prompt.description.isNotBlank()) {
                                    Text(
                                        text = prompt.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Button(onClick = { onOpenPrompt(prompt) }) {
                                    Text("프롬프트 쓰기")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (deleteRequested) {
        AlertDialog(
            onDismissRequest = { deleteRequested = false },
            title = { Text("서버를 삭제할까요?") },
            text = { Text("서버와 저장된 키, 도구 권한을 삭제합니다. 이 작업은 되돌릴 수 없습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteRequested = false
                    onDelete()
                }) {
                    Text("삭제", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteRequested = false }) { Text("취소") }
            },
        )
    }

    pendingAllowTool?.let { tool ->
        AlertDialog(
            onDismissRequest = { pendingAllowName = null },
            title = { Text("묻지 않고 실행할까요?") },
            text = {
                Text("‘${tool.title.ifBlank { tool.name }}’ 도구를 앞으로 묻지 않고 실행합니다. 예약된 작업과 앱이 화면에 없을 때 실행하는 작업에서도 묻지 않고 실행합니다.")
            },
            confirmButton = {
                TextButton(onClick = {
                    onPolicy(tool, ToolPolicy.ALLOW)
                    pendingAllowName = null
                }) {
                    Text("허용")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingAllowName = null }) { Text("취소") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolCard(
    server: McpServer,
    tool: McpTool,
    onPolicy: (ToolPolicy) -> Unit,
) {
    var expanded by rememberSaveable(server.id, tool.name) { mutableStateOf(false) }
    val permission = server.permissions[tool.name]

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = tool.title.ifBlank { tool.name },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (tool.description.isNotBlank()) {
                Text(
                    text = tool.description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.heightIn(min = 40.dp),
                ) {
                    Text(if (expanded) "설명 접기" else "설명 보기")
                }
            }
            if (tool.saysReadOnly) {
                Text(
                    text = "서버 설명: 읽기 전용",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (permission != null && permission.policy == ToolPolicy.ALLOW && permission.fingerprint != tool.fingerprint) {
                Text(
                    text = "설명이 바뀌어 다시 물어봅니다",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ToolPolicy.entries.forEach { policy ->
                    FilterChip(
                        selected = server.policyOf(tool) == policy,
                        onClick = { onPolicy(policy) },
                        label = { Text(policy.label) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptySectionText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 12.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ServerEditorDialog(
    server: McpServer,
    hasSecret: Boolean,
    viewModel: McpViewModel,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    var name by rememberSaveable(server.id) { mutableStateOf(server.name) }
    var url by rememberSaveable(server.id) { mutableStateOf(server.url) }
    var transport by rememberSaveable(server.id) { mutableStateOf(server.transport) }
    var auth by rememberSaveable(server.id) { mutableStateOf(server.auth) }
    var headerName by rememberSaveable(server.id) { mutableStateOf(server.headerName) }
    // Secrets must never enter saved instance state.
    var secret by remember(server.id) { mutableStateOf("") }
    var addressError by remember { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !saving,
            dismissOnClickOutside = !saving,
        ),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(if (server.id.isBlank()) "서버 추가" else "서버 수정") },
                        navigationIcon = {
                            IconButton(onClick = onDismiss, enabled = !saving) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                            }
                        },
                    )
                },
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
                    item(key = "name") {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("이름") },
                            singleLine = true,
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    item(key = "address") {
                        OutlinedTextField(
                            value = url,
                            onValueChange = {
                                url = it
                                addressError = null
                                saveError = null
                            },
                            label = { Text("주소") },
                            placeholder = { Text("https://서버-주소/mcp") },
                            supportingText = {
                                Text(
                                    text = addressError ?: "인터넷에 있는 서버는 https 주소를 사용해야 합니다.",
                                    color = if (addressError == null) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                )
                            },
                            isError = addressError != null,
                            singleLine = true,
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    item(key = "transport") {
                        Text("연결 방식", style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            McpTransport.entries.forEach { option ->
                                FilterChip(
                                    selected = transport == option,
                                    onClick = { transport = option },
                                    label = { Text(option.label) },
                                    enabled = !saving,
                                )
                            }
                        }
                    }
                    item(key = "auth") {
                        Text("인증", style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            McpAuth.entries.forEach { option ->
                                FilterChip(
                                    selected = auth == option,
                                    onClick = { auth = option },
                                    label = { Text(option.label) },
                                    enabled = !saving,
                                )
                            }
                        }
                    }
                    if (auth == McpAuth.HEADER) {
                        item(key = "header") {
                            OutlinedTextField(
                                value = headerName,
                                onValueChange = { headerName = it },
                                label = { Text("헤더 이름") },
                                supportingText = {
                                    Text("영문, 숫자, -만 쓸 수 있습니다.")
                                },
                                singleLine = true,
                                enabled = !saving,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    if (auth != McpAuth.NONE) {
                        item(key = "secret") {
                            OutlinedTextField(
                                value = secret,
                                onValueChange = { secret = it },
                                label = { Text(if (auth == McpAuth.BEARER) "토큰" else "키") },
                                placeholder = {
                                    if (hasSecret) Text("비워 두면 저장된 키를 씁니다. 주소를 다른 서버로 바꾸면 다시 넣어야 합니다.")
                                },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                singleLine = true,
                                enabled = !saving,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    saveError?.let { error ->
                        item(key = "save_error") {
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    item(key = "save") {
                        Button(
                            onClick = {
                                saving = true
                                addressError = null
                                saveError = null
                                val changed = server.copy(
                                    name = name,
                                    url = url,
                                    transport = transport,
                                    auth = auth,
                                    headerName = headerName,
                                )
                                scope.launch {
                                    val result = viewModel.save(changed, secret.ifBlank { null })
                                    result.onSuccess {
                                        onSaved(it.id)
                                    }.onFailure { error ->
                                        if (error is IllegalArgumentException) {
                                            addressError = error.message ?: "주소를 확인해 주세요."
                                        } else {
                                            saveError = "저장하지 못했습니다. 잠시 후 다시 시도해 주세요."
                                        }
                                    }
                                    saving = false
                                }
                            },
                            enabled = !saving,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (saving) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(if (saving) "저장하고 연결하는 중" else "저장")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResourceContent(
    state: McpResourceState,
    onUseText: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = state.title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (state.isLoading) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                Text(
                    text = "자료를 불러오고 있습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            if (state.isError) {
                Text(
                    text = "서버가 자료 내용을 읽지 못했습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            SelectionContainer {
                Text(
                    text = state.text.ifBlank { "내용이 없습니다." },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Button(
            onClick = onUseText,
            enabled = !state.isLoading && !state.isError && state.text.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("대화에 넣기")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PromptDialog(
    viewModel: McpViewModel,
    serverId: String,
    prompt: McpPrompt,
    onDismiss: () -> Unit,
    onUseText: (String) -> Unit,
) {
    val loading by viewModel.promptLoading.collectAsStateWithLifecycle()
    val preview by viewModel.promptPreview.collectAsStateWithLifecycle()
    val requestError by viewModel.promptError.collectAsStateWithLifecycle()
    val argumentValues = prompt.arguments.map { argument ->
        rememberSaveable(prompt.name, argument.name) { mutableStateOf("") }
    }
    var formError by rememberSaveable(prompt.name) { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Text(
                                text = prompt.title.ifBlank { prompt.name },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                            }
                        },
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .imePadding()
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val currentPreview = preview
                    if (currentPreview == null) {
                        if (prompt.description.isNotBlank()) {
                            Text(
                                text = prompt.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (prompt.arguments.isEmpty()) {
                            Text(
                                text = "입력할 내용이 없습니다. 바로 결과를 만들 수 있습니다.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        prompt.arguments.forEachIndexed { index, argument ->
                            OutlinedTextField(
                                value = argumentValues[index].value,
                                onValueChange = {
                                    argumentValues[index].value = it
                                    formError = null
                                },
                                label = {
                                    Text("${argument.name}${if (argument.required) " · 필수" else ""}")
                                },
                                supportingText = {
                                    if (argument.description.isNotBlank()) {
                                        Text(argument.description)
                                    }
                                },
                                enabled = !loading,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        requestError?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        formError?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Button(
                            onClick = {
                                val missing = prompt.arguments.indices.any { index ->
                                    prompt.arguments[index].required && argumentValues[index].value.isBlank()
                                }
                                if (missing) {
                                    formError = "필수 입력을 모두 채워 주세요."
                                } else {
                                    val arguments = prompt.arguments.mapIndexed { index, argument ->
                                        argument.name to argumentValues[index].value
                                    }.toMap()
                                    viewModel.requestPrompt(serverId, prompt, arguments)
                                }
                            },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (loading) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(if (loading) "결과를 만드는 중" else "결과 만들기")
                        }
                    } else {
                        Text(
                            text = "만든 내용을 확인한 뒤 대화에 넣을 수 있습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SelectionContainer {
                            Text(
                                text = currentPreview.text.ifBlank { "내용이 없습니다." },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Button(
                            onClick = { onUseText(currentPreview.text) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("대화에 넣기")
                        }
                    }
                }
            }
        }
    }
}

private fun hostOf(url: String): String = url.toHttpUrlOrNull()?.host ?: url
