package com.dskapp.ui.github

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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import com.dskapp.data.github.Release
import com.dskapp.data.github.ReleaseAsset
import com.dskapp.data.library.LibraryItem
import kotlinx.coroutines.CancellationException
import java.util.Locale

@Composable
fun ReleasesTab(viewModel: RepoViewModel) {
    val repo by viewModel.repo.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    var releases by remember { mutableStateOf<List<Release>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val linkedRepo = repo

    fun refresh() {
        val current = linkedRepo ?: return
        if (loading) return
        loading = true
        viewModel.launch {
            try {
                releases = viewModel.api().releases(current.fullName)
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(linkedRepo?.key) { refresh() }
    BackHandler(creating) { creating = false }

    if (creating && linkedRepo != null) {
        NewReleaseContent(
            viewModel = viewModel,
            repoName = linkedRepo.fullName,
            defaultBranch = linkedRepo.defaultBranch,
            newest = releases.firstOrNull { !it.draft },
            busy = busy,
            onBack = { creating = false },
            onCreated = {
                creating = false
                refresh()
            },
        )
    } else {
        ReleaseListContent(
            viewModel = viewModel,
            releases = releases,
            hasRepo = linkedRepo != null,
            repoName = linkedRepo?.fullName.orEmpty(),
            loading = loading,
            busy = busy,
            onRefresh = ::refresh,
            onCreate = { creating = true },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReleaseListContent(
    viewModel: RepoViewModel,
    releases: List<Release>,
    hasRepo: Boolean,
    repoName: String,
    loading: Boolean,
    busy: Boolean,
    onRefresh: () -> Unit,
    onCreate: () -> Unit,
) {
    var publish by remember { mutableStateOf<Release?>(null) }
    var download by remember { mutableStateOf<Pair<Release, ReleaseAsset>?>(null) }
    var downloading by remember { mutableStateOf<Long?>(null) }
    var progress by remember { mutableStateOf(0L) }

    publish?.let { release ->
        AlertDialog(
            onDismissRequest = { if (!busy) publish = null },
            title = { Text("릴리즈를 공개할까요?") },
            text = { Text("$repoName 저장소의 ${release.tag} 태그 릴리즈 ${release.id}를 초안에서 공개로 바꿉니다. 제목과 내용, 첨부 파일이 다�� 사람에게도 보입니다.") },
            confirmButton = {
                TextButton(
                    enabled = !busy,
                    onClick = {
                        publish = null
                        viewModel.launch {
                            viewModel.api().publishRelease(repoName, release.id)
                            viewModel.say("릴리즈를 공개했습니다.")
                            onRefresh()
                        }
                    },
                ) { Text("공개하기") }
            },
            dismissButton = { TextButton(onClick = { publish = null }, enabled = !busy) { Text("취소") } },
        )
    }

    download?.let { (release, asset) ->
        AlertDialog(
            onDismissRequest = { if (downloading == null) download = null },
            title = { Text("첨부 파일을 받을까요?") },
            text = { Text("$repoName 저장소의 ${release.tag} 태그에서 ${asset.name} 파일을 받아 파일함에 저장합니다. 공개 저장소 파일은 다른 사람도 볼 수 있습니다.") },
            confirmButton = {
                TextButton(
                    enabled = downloading == null,
                    onClick = {
                        download = null
                        downloading = asset.id
                        progress = 0L
                        viewModel.launch {
                            try {
                                viewModel.library.create(asset.name, mimeFor(asset.name), "GitHub 릴리즈") { file ->
                                    viewModel.api().downloadAsset(repoName, asset.id, file) { progress = it }
                                }
                                viewModel.say("파일함에 저장했습니다.")
                            } finally {
                                downloading = null
                            }
                        }
                    },
                ) { Text("받기") }
            },
            dismissButton = { TextButton(onClick = { download = null }, enabled = downloading == null) { Text("취소") } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("릴리즈") },
                actions = { IconButton(onClick = onRefresh, enabled = hasRepo && !loading) { Icon(Icons.Filled.Refresh, contentDescription = "새로 고침") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("new") { Button(onClick = onCreate, enabled = hasRepo, modifier = Modifier.fillMaxWidth()) { Text("새 릴리즈") } }
            if (loading && releases.isEmpty()) {
                item("loading") { Text("불러오는 중…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (!hasRepo) {
                item("no-repo") { Text("저장소를 먼저 연결해 주세요.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else if (releases.isEmpty()) {
                item("empty") { Text("아직 만든 릴리즈가 없습니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                items(releases, key = { "release-${it.id}" }) { release ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(release.name.ifBlank { release.tag }, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${release.tag} · ${if (release.draft) "초안" else if (release.prerelease) "사전 공개" else "공개"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (release.body.isNotBlank()) Text(release.body, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            if (release.draft) {
                                OutlinedButton(onClick = { publish = release }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("공개하기") }
                            }
                            release.assets.forEach { asset ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        Text(asset.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(releaseBytes(asset.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (downloading == asset.id) {
                                            LinearProgressIndicator(
                                                progress = { if (asset.size > 0) (progress.toFloat() / asset.size).coerceIn(0f, 1f) else 0f },
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { download = release to asset },
                                        enabled = downloading == null,
                                        modifier = Modifier.sizeIn(minHeight = 40.dp),
                                    ) { Text("받기") }
                                }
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
private fun NewReleaseContent(
    viewModel: RepoViewModel,
    repoName: String,
    defaultBranch: String,
    newest: Release?,
    busy: Boolean,
    onBack: () -> Unit,
    onCreated: () -> Unit,
) {
    val library by viewModel.library.observeAll().collectAsStateWithLifecycle(emptyList())
    var tag by rememberSaveable { mutableStateOf("") }
    var title by rememberSaveable { mutableStateOf("") }
    var target by rememberSaveable(repoName) { mutableStateOf(defaultBranch) }
    var body by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable { mutableStateOf(false) }
    var prerelease by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(setOf<Long>()) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    var made by remember { mutableStateOf<Release?>(null) }
    var sent by remember { mutableStateOf(emptySet<Long>()) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    val chosen = library.filter { it.id in selectedIds }

    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("파일 고르기") },
            text = {
                if (library.isEmpty()) {
                    Text("파일함에 첨부할 파일이 없습니다.")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(library, key = { "library-${it.id}" }) { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 40.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(
                                    checked = item.id in selectedIds,
                                    onCheckedChange = { checked -> selectedIds = if (checked) selectedIds + item.id else selectedIds - item.id },
                                )
                                Column {
                                    Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(item.mime, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("완료") } },
        )
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirm = false },
            title = { Text("새 릴리즈를 만들까요?") },
            text = {
                Text(
                    "$repoName 저장소의 $target 브랜치에 ${tag.trim()} 태그 릴리즈를 만듭니다. " +
                        if (draft) "초안으로 저장하고 파일을 올립니다. 초안도 저장소에서 관리되며, 다른 사람에게 공개하기 전까지 공개되지 않습니다."
                        else "먼저 초안으로 만들고 파일을 올린 뒤 공개합니다. 태그, 내용과 파일이 다른 사람에게도 보입니다. 파일을 하나라도 올리지 못하면 공개하지 않고 초안으로 남깁니다."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && tag.isNotBlank() && target.isNotBlank(),
                    onClick = {
                        confirm = false
                        viewModel.launch {
                            // A second try goes on with the draft of the first one; the same tag cannot be used twice.
                            val release = made?.takeIf { it.tag == tag.trim() }
                                ?: viewModel.api().createRelease(repoName, tag.trim(), target.trim(), title.trim(), body.trim(), true, prerelease).also {
                                    made = it
                                    sent = emptySet()
                                }
                            var uploadFailed = false
                            for (item in chosen) {
                                if (item.id in sent) continue
                                try {
                                    viewModel.api().uploadAsset(repoName, release.id, item.name, viewModel.library.file(item), item.mime)
                                    sent = sent + item.id
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    uploadFailed = true
                                    break
                                }
                            }
                            if (uploadFailed) {
                                viewModel.say("파일을 모두 올리지 못해 릴리즈가 초안으로 남아 있습니다. 다시 만들기를 누르면 못 올린 파일부터 이어서 올립니다.")
                                return@launch
                            } else if (draft) {
                                viewModel.say("릴리즈를 초안으로 저장했습니다.")
                            } else {
                                viewModel.api().publishRelease(repoName, release.id)
                                viewModel.say("릴리즈를 공개했습니다.")
                            }
                            onCreated()
                        }
                    },
                ) { Text(if (draft) "초안 만들기" else "만들고 공개하기") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }, enabled = !busy) { Text("취소") } },
        )
    }

    Scaffold(topBar = { TopAppBar(title = { Text("새 릴리즈") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("tag") { OutlinedTextField(value = tag, onValueChange = { tag = it }, label = { Text("태그") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item("title") { OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("제목") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item("target") { OutlinedTextField(value = target, onValueChange = { target = it }, label = { Text("대상 브랜치") }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
            item("body") { OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("설명") }, minLines = 5, modifier = Modifier.fillMaxWidth()) }
            item("ai") {
                OutlinedButton(
                    enabled = !busy && !writing,
                    onClick = {
                        writing = true
                        viewModel.launch {
                            try {
                                val from = target.trim().ifBlank { defaultBranch }
                                val commits = newest?.let { viewModel.api().commitsSince(repoName, it.tag, from) }
                                    ?: viewModel.api().commits(repoName, from)
                                val material = buildString {
                                    append("Newest release tag: ${newest?.tag.orEmpty()}\n\n")
                                    commits.takeLast(100)
                                        .forEach { append(it.sha.take(7)).append(' ').append(it.message).append("\n\n") }
                                }
                                body = viewModel.write("Write Korean release notes from the commits since the newest release.", material)
                            } finally {
                                writing = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (writing) "AI가 쓰는 중…" else "AI로 쓰기") }
            }
            item("draft") {
                Row(modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 40.dp)) {
                    Checkbox(checked = draft, onCheckedChange = { draft = it })
                    Text("초안", modifier = Modifier.padding(top = 12.dp))
                }
            }
            item("prerelease") {
                Row(modifier = Modifier.fillMaxWidth().sizeIn(minHeight = 40.dp)) {
                    Checkbox(checked = prerelease, onCheckedChange = { prerelease = it })
                    Text("사전 공개", modifier = Modifier.padding(top = 12.dp))
                }
            }
            item("attachments") {
                OutlinedButton(onClick = { choosing = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("파일함에서 첨부 파일 고르기 (${chosen.size}개)")
                }
            }
            chosen.forEach { item ->
                item("chosen-${item.id}") {
                    Text(item.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item("create") {
                Button(onClick = { confirm = true }, enabled = !busy && tag.isNotBlank() && target.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                    Text(if (draft) "초안 만들기" else "릴리즈 만들고 공개하기")
                }
            }
        }
    }
}

private fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
    "apk" -> "application/vnd.android.package-archive"
    "zip" -> "application/zip"
    "txt", "log" -> "text/plain"
    "json" -> "application/json"
    "pdf" -> "application/pdf"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "mp3" -> "audio/mpeg"
    "mp4" -> "video/mp4"
    else -> "application/octet-stream"
}

private fun releaseBytes(size: Long): String = when {
    size >= 1_048_576 -> String.format(Locale.KOREA, "%.1fMB", size / 1_048_576.0)
    size >= 1_024 -> String.format(Locale.KOREA, "%.1fKB", size / 1_024.0)
    else -> "${size}B"
}
