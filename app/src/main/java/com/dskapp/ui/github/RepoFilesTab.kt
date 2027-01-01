package com.dskapp.ui.github

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.github.CodeHandler
import com.dskapp.data.github.RepoTree
import com.dskapp.data.github.TreeFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun RepoFilesTab(
    viewModel: RepoViewModel,
    onOpenWork: (Long) -> Unit,
) {
    val repo by viewModel.repo.collectAsStateWithLifecycle()
    val branch by viewModel.branch.collectAsStateWithLifecycle()
    val refreshVersion by viewModel.refreshVersion.collectAsStateWithLifecycle()
    val selected by viewModel.selectedFiles.collectAsStateWithLifecycle()

    var tree by remember { mutableStateOf<RepoTree?>(null) }
    var loading by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var folder by rememberSaveable { mutableStateOf("") }
    var openPath by rememberSaveable { mutableStateOf<String?>(null) }
    var askOpen by rememberSaveable { mutableStateOf(false) }

    val fullName = repo?.fullName
    LaunchedEffect(fullName, branch, refreshVersion) {
        if (fullName == null) return@LaunchedEffect
        loading = true
        // Runs inside this effect, so choosing another branch also ends the request for the old one.
        try {
            tree = viewModel.api().tree(fullName, branch)
            loading = false
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            loading = false
            viewModel.say(e.message ?: "파일 목록을 불러오지 못했습니다.")
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.askRequests.collect { askOpen = true }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            repo == null -> {
                Text(
                    "저장소 연결을 찾을 수 없습니다.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }

            tree == null && loading -> {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }

            tree == null -> {
                Text(
                    "파일 목록을 읽지 못했습니다. 저장소 메뉴에서 새로 고쳐 주세요.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }

            else -> {
                val openFile = tree?.files?.firstOrNull { it.path == openPath }
                if (openFile != null) {
                    FileViewer(
                        viewModel = viewModel,
                        file = openFile,
                        onBack = { openPath = null },
                    )
                } else {
                    FileBrowser(
                        tree = requireNotNull(tree),
                        folder = folder,
                        query = query,
                        selected = selected,
                        loading = loading,
                        onFolder = { folder = it },
                        onQuery = { query = it },
                        onOpen = { openPath = it },
                        onToggle = viewModel::toggleFile,
                        onClear = viewModel::clearFiles,
                    )
                }
            }
        }
    }

    if (askOpen) {
        RepoAskSheet(
            viewModel = viewModel,
            onOpenWork = onOpenWork,
            onDismiss = { askOpen = false },
        )
    }
}

private data class RepoEntry(
    val name: String,
    val path: String,
    val isFolder: Boolean,
    val file: TreeFile? = null,
    val count: Int = 0,
    val size: Long = 0L,
)

@Composable
private fun FileBrowser(
    tree: RepoTree,
    folder: String,
    query: String,
    selected: List<String>,
    loading: Boolean,
    onFolder: (String) -> Unit,
    onQuery: (String) -> Unit,
    onOpen: (String) -> Unit,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
) {
    val entries = remember(tree, folder, query) {
        buildEntries(tree.files, folder, query.trim())
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "search") {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                label = { Text("전체 경로 검색") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item(key = "breadcrumb") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                TextButton(onClick = { onFolder("") }) {
                    Text("전체")
                }
                val parts = folder.split('/').filter { it.isNotEmpty() }
                parts.forEachIndexed { index, part ->
                    Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(
                        onClick = { onFolder(parts.take(index + 1).joinToString("/")) },
                    ) {
                        Text(
                            part,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        item(key = "selection") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "선택 ${selected.size}개",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
                if (selected.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Text("선택 해제")
                    }
                }
                if (loading) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                }
            }
        }
        if (tree.truncated) {
            item(key = "truncated") {
                Text(
                    "저장소가 커서 GitHub가 파일 목록 일부만 보여 줬습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (entries.isEmpty()) {
            item(key = "empty") {
                Text(
                    "표시할 파일이 없습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(
            entries,
            key = { entry -> "${entry.isFolder}:${entry.path}" },
        ) { entry ->
            FileEntryRow(
                entry = entry,
                checked = entry.file?.path in selected,
                onOpen = {
                    if (entry.isFolder) onFolder(entry.path) else onOpen(entry.path)
                },
                onToggle = onToggle,
            )
        }
    }
}

@Composable
private fun FileEntryRow(
    entry: RepoEntry,
    checked: Boolean,
    onOpen: () -> Unit,
    onToggle: (String) -> Unit,
) {
    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 8.dp, end = 12.dp),
        ) {
            if (entry.file != null) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { onToggle(entry.file.path) },
                )
            } else {
                Box(modifier = Modifier.width(48.dp))
            }
            Icon(
                imageVector = when {
                    entry.isFolder -> Icons.Filled.Folder
                    entry.file?.let(CodeHandler::isReadable) == true -> Icons.Filled.Description
                    else -> Icons.Filled.InsertDriveFile
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(modifier = Modifier.padding(start = 8.dp)) {
                Text(
                    entry.name,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (entry.isFolder) {
                        "파일 ${entry.count}개 · ${formatSize(entry.size)}"
                    } else {
                        formatSize(entry.size)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (entry.file != null && !CodeHandler.isReadable(entry.file)) {
                    Text(
                        "AI에 볼 수 없음",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun buildEntries(
    files: List<TreeFile>,
    folder: String,
    query: String,
): List<RepoEntry> {
    if (query.isNotEmpty()) {
        return files.filter { it.path.contains(query, ignoreCase = true) }
            .sortedBy { it.path.lowercase(Locale.US) }
            .map { RepoEntry(it.path, it.path, false, it, size = it.size) }
    }
    val prefix = if (folder.isEmpty()) "" else "$folder/"
    val direct = files.filter { file ->
        file.path.startsWith(prefix) && !file.path.removePrefix(prefix).contains('/')
    }.map {
        RepoEntry(it.path.substringAfterLast('/'), it.path, false, it, size = it.size)
    }
    val folders = files.mapNotNull { file ->
        if (!file.path.startsWith(prefix)) return@mapNotNull null
        val rest = file.path.removePrefix(prefix)
        if (!rest.contains('/')) return@mapNotNull null
        rest.substringBefore('/') to file.size
    }.groupBy({ it.first }, { it.second }).map { (name, sizes) ->
        RepoEntry(
            name = name,
            path = prefix + name,
            isFolder = true,
            count = sizes.size,
            size = sizes.sum(),
        )
    }
    return folders.sortedBy { it.name.lowercase(Locale.US) } +
        direct.sortedBy { it.name.lowercase(Locale.US) }
}

@Composable
private fun FileViewer(
    viewModel: RepoViewModel,
    file: TreeFile,
    onBack: () -> Unit,
) {
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val isImage = file.path.substringAfterLast('.', "").lowercase(Locale.US) in IMAGE_EXTENSIONS
    var content by remember(file.sha) { mutableStateOf<String?>(null) }
    var bitmap by remember(file.sha) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(file.sha) { mutableStateOf(true) }
    var loaded by remember(file.sha) { mutableStateOf(false) }
    var readAttempt by remember(file.sha) { mutableStateOf(0) }

    LaunchedEffect(file.sha, readAttempt) {
        loading = true
        loaded = false
        content = null
        bitmap = null
        viewModel.launch {
            try {
                if (isImage) {
                    val bytes = viewModel.api().blob(currentFullName(viewModel), file.sha)
                    val decoded = withContext(Dispatchers.Default) {
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                    bitmap = requireNotNull(decoded) { "그림 파일을 읽을 수 없습니다." }
                } else {
                    content = viewModel.api().file(currentFullName(viewModel), file).text
                }
                loaded = true
            } finally {
                loading = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "파일 목록으로",
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    file.path,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    formatSize(file.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                enabled = CodeHandler.isReadable(file) && !busy,
                onClick = { viewModel.requestAsk(file.path) },
            ) {
                Text("이 파일로 부탁하기")
            }
            if (loaded && (isImage || content == null)) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        viewModel.launch {
                            val bytes = viewModel.api().blob(currentFullName(viewModel), file.sha)
                            viewModel.library.create(
                                file.path.substringAfterLast('/'),
                                mimeType(file.path),
                                "GitHub 파일",
                            ) { target ->
                                target.writeBytes(bytes)
                            }
                            viewModel.say("파일을 기기의 파일 보관함에 저장했습니다.")
                        }
                    },
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null)
                    Text("기기로 저장", modifier = Modifier.padding(start = 4.dp))
                }
            }
        }
        when {
            loading -> {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }

            !loaded -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "파일을 읽지 못했습니다.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    OutlinedButton(onClick = { readAttempt += 1 }) {
                        Text("다시 읽기")
                    }
                }
            }

            isImage && bitmap != null -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Image(
                        bitmap = requireNotNull(bitmap).asImageBitmap(),
                        contentDescription = file.path,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                    )
                }
            }

            content != null -> {
                val lines = remember(content) { requireNotNull(content).lines() }
                Card(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .horizontalScroll(rememberScrollState()),
                        contentPadding = PaddingValues(8.dp),
                    ) {
                        items(lines.size, key = { it }) { index ->
                            Row {
                                Text(
                                    text = (index + 1).toString(),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(52.dp),
                                )
                                Text(
                                    text = lines[index],
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    softWrap = false,
                                    modifier = Modifier.padding(start = 12.dp),
                                )
                            }
                        }
                    }
                }
            }

            else -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        "글자로 표시할 수 없는 파일입니다. 크기는 ${formatSize(file.size)}입니다.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
            }
        }
    }
}

private fun currentFullName(viewModel: RepoViewModel): String =
    viewModel.repo.value?.fullName ?: error("저장소 연결을 찾을 수 없습니다.")

private fun formatSize(size: Long): String = when {
    size < 1_024L -> "$size 바이트"
    size < 1_048_576L -> String.format(Locale.KOREA, "%.1f KB", size / 1_024.0)
    else -> String.format(Locale.KOREA, "%.1f MB", size / 1_048_576.0)
}

private fun mimeType(path: String): String =
    when (path.substringAfterLast('.', "").lowercase(Locale.US)) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "svg" -> "image/svg+xml"
        "json" -> "application/json"
        "txt", "md", "kt", "java", "xml", "yml", "yaml" -> "text/plain"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")
