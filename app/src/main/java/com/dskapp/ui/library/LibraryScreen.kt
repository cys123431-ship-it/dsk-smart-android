package com.dskapp.ui.library

import com.dskapp.di.ServiceLocator
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.MediaPlayer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.format.Formatter
import android.util.LruCache
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.attachment.DocumentImporter
import com.dskapp.data.export.DocumentWriter
import com.dskapp.data.export.ExportFormat
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryKind
import com.dskapp.ui.components.MarkdownText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TEXT_PREVIEW_LIMIT = 200_000

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onBack: () -> Unit,
    onEditImage: ((LibraryItem) -> Unit)? = null,
    onEditAudio: ((LibraryItem) -> Unit)? = null,
    onEditVideo: ((LibraryItem) -> Unit)? = null,
    onRewrite: ((LibraryItem) -> Unit)? = null,
) {
    val context = LocalContext.current
    val items by viewModel.filteredItems.collectAsStateWithLifecycle()
    val allItems by viewModel.items.collectAsStateWithLifecycle()
    val counts by viewModel.counts.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val selectedKind by viewModel.kind.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selected.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var searchInput by rememberSaveable { mutableStateOf(query) }
    var previewId by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showDelete by rememberSaveable { mutableStateOf(false) }
    var deleteSelection by rememberSaveable { mutableStateOf(false) }
    var showZipName by rememberSaveable { mutableStateOf(false) }
    var sortExpanded by remember { mutableStateOf(false) }
    var actionsExpanded by remember { mutableStateOf(false) }
    val selectionMode = selectedIds.isNotEmpty()
    val selectedItems = allItems.filter { it.id in selectedIds }
    val preview = items.firstOrNull { it.id == previewId }
    val totalSize = items.sumOf { it.sizeBytes }

    LaunchedEffect(query) {
        if (searchInput != query) searchInput = query
    }
    LaunchedEffect(searchInput) {
        if (searchInput != query) viewModel.setQuery(searchInput)
    }
    LaunchedEffect(previewId, items) {
        if (previewId != null && items.none { it.id == previewId }) previewId = null
    }
    LaunchedEffect(selectedIds, allItems) {
        viewModel.deselectMissing()
    }
    LaunchedEffect(Unit) {
        viewModel.errors.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.import(uris)
    }
    val createDocumentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val item = items.firstOrNull { it.id == previewId }
        if (uri != null && item != null) viewModel.copyTo(item, uri)
    }

    fun message(text: String) {
        scope.launch { snackbarHostState.showSnackbar(text) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(if (selectionMode) "${selectedIds.size}개 선택" else "파일 보관함")
                },
                navigationIcon = {
                    IconButton(onClick = { if (selectionMode) viewModel.clearSelection() else onBack() }) {
                        Icon(
                            if (selectionMode) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (selectionMode) "선택 해제" else "뒤로",
                        )
                    }
                },
                actions = {
                    if (selectionMode) {
                        IconButton(enabled = selectedItems.isNotEmpty(), onClick = {
                            viewModel.share(selectedItems)
                            viewModel.clearSelection()
                        }) {
                            Icon(Icons.Filled.Share, contentDescription = "공유")
                        }
                        IconButton(enabled = selectedItems.isNotEmpty(), onClick = { showZipName = true }) {
                            Icon(Icons.Filled.FolderZip, contentDescription = "압축")
                        }
                        IconButton(enabled = selectedItems.isNotEmpty(), onClick = {
                            deleteSelection = true
                            showDelete = true
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = "삭제")
                        }
                        Box {
                            IconButton(onClick = { actionsExpanded = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "더 보기")
                            }
                            DropdownMenu(expanded = actionsExpanded, onDismissRequest = { actionsExpanded = false }) {
                                DropdownMenuItem(
                                    text = { Text("모두 선택") },
                                    leadingIcon = { Icon(Icons.Filled.SelectAll, contentDescription = null) },
                                    onClick = {
                                        viewModel.selectAll()
                                        actionsExpanded = false
                                    },
                                )
                            }
                        }
                    } else {
                        TextButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Filled.Add, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("파일 가져오기")
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .padding(horizontal = 16.dp),
        ) {
            OutlinedTextField(
                value = searchInput,
                onValueChange = { searchInput = it },
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                label = { Text("이름이나 요청 내용으로 찾기") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchInput.isNotEmpty()) {
                        IconButton(onClick = { searchInput = "" }) {
                            Icon(Icons.Filled.Close, contentDescription = "검색어 지우기")
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = selectedKind == null,
                    onClick = { viewModel.setKind(null) },
                    label = { Text("전체 ${counts[null] ?: 0}") },
                )
                LibraryKind.entries.forEach { kind ->
                    FilterChip(
                        selected = selectedKind == kind,
                        onClick = { viewModel.setKind(kind) },
                        label = { Text("${kind.label} ${counts[kind] ?: 0}") },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("${items.size}개 · ${Formatter.formatShortFileSize(context, totalSize)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    TextButton(onClick = { sortExpanded = true }) {
                        Text(sort.label)
                        Icon(Icons.Filled.MoreVert, contentDescription = "정렬 방식")
                    }
                    DropdownMenu(expanded = sortExpanded, onDismissRequest = { sortExpanded = false }) {
                        LibrarySort.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                trailingIcon = {
                                    if (sort == option) Icon(Icons.Filled.Check, contentDescription = null)
                                },
                                onClick = {
                                    viewModel.setSort(option)
                                    sortExpanded = false
                                },
                            )
                        }
                    }
                }
            }
            if (items.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (query.isBlank() && selectedKind == null) {
                            "만든 파일과 가져온 파일이 여기에 모여요."
                        } else {
                            "조건에 맞는 파일이 없습니다."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(160.dp),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        LibraryCard(
                            item = item,
                            selected = item.id in selectedIds,
                            selectionMode = selectionMode,
                            onClick = {
                                if (selectionMode) viewModel.toggleSelection(item.id) else previewId = item.id
                            },
                            onLongClick = { viewModel.startSelection(item.id) },
                            onCheck = { viewModel.toggleSelection(item.id) },
                        )
                    }
                }
            }
        }
    }

    if (preview != null) {
        LibraryPreviewDialog(
            item = preview,
            filteredItems = items,
            onDismiss = { previewId = null },
            onNavigate = { previewId = it.id },
            onOpen = { viewModel.open(it) },
            onShare = { viewModel.share(listOf(it)) },
            onSave = { createDocumentLauncher.launch(it.name) },
            onRename = { renameId = it.id },
            onDelete = {
                deleteSelection = false
                showDelete = true
            },
            onRewrite = onRewrite,
            onEditImage = onEditImage,
            onEditAudio = onEditAudio,
            onEditVideo = onEditVideo,
            onSaveText = viewModel::saveText,
            onMessage = ::message,
        )
    }

    if (renameId != null) {
        val item = items.firstOrNull { it.id == renameId }
        if (item != null) {
            RenameDialog(
                initialName = item.name,
                onDismiss = { renameId = null },
                onConfirm = { name ->
                    viewModel.rename(item, name)
                    renameId = null
                },
            )
        } else {
            renameId = null
        }
    }

    if (showDelete) {
        val targets = if (deleteSelection) selectedItems else listOfNotNull(preview)
        if (targets.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { showDelete = false },
                title = { Text("파일 삭제") },
                text = { Text("파일 ${targets.size}개를 삭제할까요? 삭제한 파일은 되돌릴 수 없습니다.") },
                confirmButton = {
                    TextButton(onClick = {
                        viewModel.delete(targets)
                        if (!deleteSelection) previewId = null
                        showDelete = false
                    }) { Text("삭제") }
                },
                dismissButton = { TextButton(onClick = { showDelete = false }) { Text("취소") } },
            )
        } else {
            showDelete = false
        }
    }

    if (showZipName) {
        ArchiveNameDialog(
            onDismiss = { showZipName = false },
            onConfirm = { name ->
                viewModel.zip(selectedItems, name)
                showZipName = false
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryCard(
    item: LibraryItem,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onCheck: () -> Unit,
) {
    val context = LocalContext.current
    val date = remember(item.createdAt) {
        SimpleDateFormat("yyyy.MM.dd", Locale.KOREA).format(Date(item.createdAt))
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Box {
            Box(
                modifier = Modifier.fillMaxWidth().height(112.dp).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (kindOf(item) == LibraryKind.IMAGE) {
                    LibraryThumbnail(item = item, modifier = Modifier.fillMaxSize())
                } else {
                    Icon(
                        imageVector = iconFor(kindOf(item)),
                        contentDescription = kindOf(item).label,
                        modifier = Modifier.size(52.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            IconButton(
                onClick = onCheck,
                modifier = Modifier.align(Alignment.TopEnd).size(40.dp),
            ) {
                Icon(
                    if (selected) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                    contentDescription = if (selected) "선택 해제" else "선택",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Column(Modifier.padding(12.dp)) {
            Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${Formatter.formatShortFileSize(context, item.sizeBytes)} · $date",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                item.source,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selectionMode) {
                Text(if (selected) "선택됨" else "눌러서 선택", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
private fun LibraryThumbnail(item: LibraryItem, modifier: Modifier = Modifier) {
    val bitmap by produceState<ImageBitmapResult?>(initialValue = null, item.path) {
        value = withContext(Dispatchers.IO) {
            ImageCache.get(item.path) ?: decodeSampledBitmap(item.path)?.also { ImageCache.put(item.path, it) }
        }?.let { ImageBitmapResult(it) }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap!!.bitmap.asImageBitmap(),
            contentDescription = item.name,
            modifier = modifier,
            contentScale = ContentScale.Crop,
        )
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Image, contentDescription = item.name, modifier = Modifier.size(52.dp),
                tint = MaterialTheme.colorScheme.primary)
        }
    }
}

private class ImageBitmapResult(val bitmap: Bitmap)

private object ImageCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun get(path: String): Bitmap? = cache.get(path)
    fun put(path: String, bitmap: Bitmap) = cache.put(path, bitmap)
}

private fun decodeSampledBitmap(path: String): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (bounds.outWidth / sample > 640 || bounds.outHeight / sample > 640) sample *= 2
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

@Composable
private fun RenameDialog(initialName: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName.substringBeforeLast('.', initialName)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("이름 바꾸기") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text("파일 이름") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
            )
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onConfirm(name) }) { Text("저장") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

@Composable
private fun ArchiveNameDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("library.zip") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("압축 파일 이름") },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                label = { Text("이름") })
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                onConfirm(if (name.endsWith(".zip")) name else "$name.zip")
            }) { Text("압축") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryPreviewDialog(
    item: LibraryItem,
    filteredItems: List<LibraryItem>,
    onDismiss: () -> Unit,
    onNavigate: (LibraryItem) -> Unit,
    onOpen: (LibraryItem) -> Unit,
    onShare: (LibraryItem) -> Unit,
    onSave: (LibraryItem) -> Unit,
    onRename: (LibraryItem) -> Unit,
    onDelete: () -> Unit,
    onRewrite: ((LibraryItem) -> Unit)?,
    onEditImage: ((LibraryItem) -> Unit)?,
    onEditAudio: ((LibraryItem) -> Unit)?,
    onEditVideo: ((LibraryItem) -> Unit)?,
    onSaveText: (LibraryItem, String) -> Job,
    onMessage: (String) -> Unit,
) {
    val kind = kindOf(item)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding()) {
                TopAppBar(
                    title = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Filled.Close, contentDescription = "닫기")
                        }
                    },
                )
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (kind) {
                        LibraryKind.IMAGE -> ImagePreview(item, filteredItems, onNavigate)
                        LibraryKind.AUDIO -> AudioPreview(item, onMessage)
                        LibraryKind.VIDEO -> VideoPreview(item, onMessage)
                        LibraryKind.DOCUMENT -> DocumentPreview(item, onMessage)
                        LibraryKind.OTHER -> OtherPreview(item)
                    }
                }
                PreviewActions(
                    item = item,
                    onOpen = onOpen,
                    onShare = onShare,
                    onSave = onSave,
                    onRename = onRename,
                    onDelete = onDelete,
                    onRewrite = onRewrite,
                    onEditImage = onEditImage,
                    onEditAudio = onEditAudio,
                    onEditVideo = onEditVideo,
                    onMessage = onMessage,
                )
            }
        }
    }
}

@Composable
private fun ImagePreview(item: LibraryItem, filteredItems: List<LibraryItem>, onNavigate: (LibraryItem) -> Unit) {
    val images = filteredItems.filter { kindOf(it) == LibraryKind.IMAGE }
    val index = images.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
    var scale by remember(item.id) { mutableFloatStateOf(1f) }
    var offset by remember(item.id) { mutableStateOf(Offset.Zero) }
    Column(Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(item.id) {
                    detectTapGestures(
                        onDoubleTap = {
                            scale = if (scale > 1f) 1f else 2f
                            if (scale == 1f) offset = Offset.Zero
                        },
                    )
                }
                .pointerInput(item.id) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 6f)
                        offset = if (scale == 1f) Offset.Zero else offset + pan
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            LibraryFullImage(
                item = item,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(enabled = index > 0, onClick = { onNavigate(images[index - 1]) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "이전 이미지")
            }
            Text("${index + 1} / ${images.size} · 두 번 눌러 확대하거나 원래 크기로 보세요.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton(enabled = index < images.lastIndex, onClick = { onNavigate(images[index + 1]) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "다음 이미지")
            }
        }
    }
}

@Composable
private fun LibraryFullImage(item: LibraryItem, modifier: Modifier = Modifier) {
    var failed by remember(item.path) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(initialValue = null, item.path) {
        value = withContext(Dispatchers.IO) {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(item.path, size)
            var sample = 1
            while (maxOf(size.outWidth, size.outHeight) / sample > MAX_PREVIEW_PX) sample *= 2
            BitmapFactory.decodeFile(item.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
        failed = value == null
    }
    if (bitmap != null) {
        Image(bitmap = bitmap!!.asImageBitmap(), contentDescription = item.name, modifier = modifier,
            contentScale = ContentScale.Fit)
    } else if (failed) {
        Box(modifier, contentAlignment = Alignment.Center) { Text("그림을 열 수 없습니다. 파일이 손상되었을 수 있습니다.") }
    } else {
        Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    }
}

@Composable
private fun DocumentPreview(item: LibraryItem, onMessage: (String) -> Unit) {
    val lowerName = item.name.lowercase(Locale.ROOT)
    val isPdf = item.mime == "application/pdf" || lowerName.endsWith(".pdf")
    val isOffice = lowerName.endsWith(".docx") || lowerName.endsWith(".xlsx") || lowerName.endsWith(".pptx")
    val isMarkdown = item.mime == "text/markdown" || lowerName.endsWith(".md")
    when {
        isPdf -> PdfPreview(item, onMessage)
        isOffice -> OfficePreview(item, onMessage)
        isReadableText(item) -> TextDocumentPreview(item, isMarkdown, onMessage)
        else -> OtherPreview(item)
    }
}

@Composable
private fun TextDocumentPreview(item: LibraryItem, markdown: Boolean, onMessage: (String) -> Unit) {
    // A change that keeps the size still has to be read again.
    var savedCount by remember(item.id) { mutableStateOf(0) }
    val loaded by produceState<TextLoad?>(initialValue = null, item.id, item.sizeBytes, savedCount) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                // One more than is shown tells whether there is a rest.
                val shown = CharArray(TEXT_PREVIEW_LIMIT + 1)
                var length = 0
                File(item.path).bufferedReader().use { reader ->
                    while (length < shown.size) {
                        val count = reader.read(shown, length, shown.size - length)
                        if (count < 0) break
                        length += count
                    }
                }
                TextLoad(String(shown, 0, minOf(length, TEXT_PREVIEW_LIMIT)), length > TEXT_PREVIEW_LIMIT)
            }.getOrElse {
                if (it is CancellationException) throw it
                TextLoad("(파일을 읽지 못했습니다.)", truncated = true)
            }
        }
    }
    var editing by rememberSaveable(item.id) { mutableStateOf(false) }
    var showOriginal by rememberSaveable(item.id) { mutableStateOf(false) }
    when {
        loaded == null -> LoadingOrError()
        editing -> TextEditor(item, loaded!!.text, onDone = {
            editing = false
            savedCount++
        }, onMessage = onMessage)
        else -> Column(Modifier.fillMaxSize()) {
            if (markdown) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("원문", modifier = Modifier.weight(1f))
                    Switch(checked = showOriginal, onCheckedChange = { showOriginal = it })
                }
            }
            if (loaded!!.truncated) {
                Text("긴 글이라 처음 200,000자까지만 보여 줍니다.", modifier = Modifier.padding(horizontal = 16.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState())) {
                if (markdown && !showOriginal) {
                    MarkdownText(markdown = loaded!!.text)
                } else {
                    SelectionContainer {
                        Text(loaded!!.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            // Saving the shown part of a longer file would cut off the rest.
            if (!loaded!!.truncated) Button(onClick = { editing = true }, modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("고치기")
            }
        }
    }
}

@Composable
private fun TextEditor(
    item: LibraryItem,
    initialText: String,
    onDone: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Not saved with the screen state: a long text would exceed what Android can keep there.
    var text by remember(item.id) { mutableStateOf(initialText) }
    var saving by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.weight(1f).fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
        )
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(enabled = !saving, onClick = onDone) { Text("취소") }
            Spacer(Modifier.width(8.dp))
            Button(enabled = !saving && text != initialText, onClick = {
                saving = true
                scope.launch {
                    try {
                        ServiceLocator.library(context).saveText(item, text)
                        onDone()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        onMessage("파일을 저장하지 못했습니다. 저장 공간을 확인해 주세요.")
                    } finally {
                        saving = false
                    }
                }
            }) { Text("저장") }
        }
    }
}

@Composable
private fun OfficePreview(item: LibraryItem, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val result by produceState<Result<String>?>(initialValue = null, item.id) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val imported = DocumentImporter.import(context, ServiceLocator.library(context).uri(item))
                imported.getOrThrow().map { AttachmentStore.readText(it) }.joinToString("\n\n")
            }
        }
    }
    when {
        result == null -> LoadingOrError()
        result!!.isFailure -> {
            onMessageOnce(item.id, "문서에서 글자를 읽지 못했습니다.", onMessage)
            LoadingOrError("문서에서 글자를 읽지 못했습니다.")
        }
        else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("서식 없이 글자만 보여 줍니다. 원래 모양은 '열기'로 보세요.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            SelectionContainer { Text(result!!.getOrThrow()) }
        }
    }
}

@Composable
private fun PdfPreview(item: LibraryItem, onMessage: (String) -> Unit) {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val width = with(density) { configuration.screenWidthDp.dp.roundToPx() }.coerceAtLeast(1)
    var session by remember(item.id) { mutableStateOf<PdfSession?>(null) }
    var failed by remember(item.id) { mutableStateOf(false) }
    DisposableEffect(item.id) {
        val pdfScope = CoroutineScope(Dispatchers.IO + Job())
        pdfScope.launch {
            runCatching { PdfSession.open(item.path) }
                .onSuccess {
                    session = it
                    // Closed here when the preview went away while the file was being opened.
                    if (!isActive) it.close()
                }
                .onFailure {
                    failed = true
                    withContext(Dispatchers.Main) { onMessage("PDF를 열지 못했습니다.") }
                }
        }
        onDispose {
            pdfScope.coroutineContext[Job]?.cancel()
            CoroutineScope(Dispatchers.IO).launch { session?.close() }
        }
    }
    when {
        failed -> LoadingOrError("PDF를 열지 못했습니다.")
        session == null -> LoadingOrError()
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items((0 until session!!.pageCount).toList(), key = { "pdf-page-$it" }) { page ->
                PdfPage(session!!, page, width)
            }
        }
    }
}

@Composable
private fun PdfPage(session: PdfSession, index: Int, width: Int) {
    var failed by remember(session, index) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(initialValue = null, session, index, width) {
        value = session.render(index, width)
        failed = value == null
    }
    Card(Modifier.fillMaxWidth()) {
        if (bitmap == null) {
            Box(Modifier.fillMaxWidth().height(220.dp), contentAlignment = Alignment.Center) {
                if (failed) Text("${index + 1}페이지를 표시할 수 없습니다.") else CircularProgressIndicator()
            }
        } else {
            Image(bitmap = bitmap!!.asImageBitmap(), contentDescription = "${index + 1}페이지",
                modifier = Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
        }
    }
}

private class PdfSession private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) {
    private val mutex = Mutex()
    val pageCount: Int get() = renderer.pageCount

    suspend fun render(index: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                renderer.openPage(index).use { page ->
                    val height = (width.toFloat() * page.height / page.width).roundToInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }.getOrNull()
        }
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching { renderer.close() }
            runCatching { descriptor.close() }
        }
    }

    companion object {
        fun open(path: String): PdfSession {
            val descriptor = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
            return try {
                PdfSession(descriptor, PdfRenderer(descriptor))
            } catch (error: Throwable) {
                descriptor.close()
                throw error
            }
        }
    }
}

@Composable
private fun AudioPreview(item: LibraryItem, onMessage: (String) -> Unit) {
    var player by remember(item.id) { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember(item.id) { mutableStateOf(false) }
    var position by remember(item.id) { mutableLongStateOf(0L) }
    var duration by remember(item.id) { mutableLongStateOf(0L) }
    DisposableEffect(item.id) {
        val mediaPlayer = MediaPlayer()
        try {
            mediaPlayer.setDataSource(item.path)
            mediaPlayer.setOnPreparedListener {
                duration = it.duration.toLong()
                player = it
                it.start()
                playing = true
            }
            mediaPlayer.setOnCompletionListener {
                playing = false
                position = duration
            }
            mediaPlayer.setOnErrorListener { _, _, _ ->
                onMessage("음성을 재생하지 못했습니다.")
                playing = false
                true
            }
            mediaPlayer.prepareAsync()
        } catch (_: Exception) {
            mediaPlayer.release()
            onMessage("음성을 재생하지 못했습니다.")
        }
        onDispose {
            mediaPlayer.release()
            player = null
        }
    }
    LaunchedEffect(player, playing) {
        while (playing && player != null) {
            position = player?.currentPosition?.toLong() ?: position
            delay(250)
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.AudioFile, contentDescription = null, modifier = Modifier.size(88.dp),
            tint = MaterialTheme.colorScheme.primary)
        Text(item.name, modifier = Modifier.padding(vertical = 16.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Slider(
            value = if (duration > 0) position.toFloat().coerceAtMost(duration.toFloat()) else 0f,
            onValueChange = { value ->
                position = value.toLong()
                player?.seekTo(value.toInt())
            },
            valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
            modifier = Modifier.fillMaxWidth(),
        )
        Text("${formatTime(position)} / ${formatTime(duration)}")
        IconButton(modifier = Modifier.size(56.dp), onClick = {
            val current = player ?: return@IconButton
            if (playing) {
                current.pause()
                playing = false
            } else {
                current.start()
                playing = true
            }
        }) {
            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (playing) "일시 정지" else "재생")
        }
    }
}

@Composable
private fun VideoPreview(item: LibraryItem, onMessage: (String) -> Unit) {
    var videoView by remember(item.id) { mutableStateOf<VideoView?>(null) }
    var playing by remember(item.id) { mutableStateOf(false) }
    DisposableEffect(item.id) {
        onDispose {
            videoView?.stopPlayback()
            videoView = null
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        AndroidView(
            factory = { context ->
                VideoView(context).apply {
                    setVideoPath(item.path)
                    val controller = MediaController(context)
                    controller.setAnchorView(this)
                    setMediaController(controller)
                    setOnPreparedListener { start(); playing = true }
                    setOnCompletionListener { playing = false }
                    setOnErrorListener { _, _, _ ->
                        onMessage("영상을 재생하지 못했습니다.")
                        true
                    }
                    videoView = this
                }
            },
            modifier = Modifier.fillMaxWidth().height(300.dp),
        )
        Button(modifier = Modifier.padding(top = 16.dp), onClick = {
            val view = videoView ?: return@Button
            if (view.isPlaying) view.pause() else view.start()
            playing = view.isPlaying
        }) {
            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text(if (playing) "일시 정지" else "재생")
        }
    }
}

@Composable
private fun OtherPreview(item: LibraryItem) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(iconFor(kindOf(item)), contentDescription = null, modifier = Modifier.size(80.dp),
                tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text("이 파일은 미리 볼 수 없습니다. '열기'로 다른 앱에서 보세요.",
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PreviewActions(
    item: LibraryItem,
    onOpen: (LibraryItem) -> Unit,
    onShare: (LibraryItem) -> Unit,
    onSave: (LibraryItem) -> Unit,
    onRename: (LibraryItem) -> Unit,
    onDelete: () -> Unit,
    onRewrite: ((LibraryItem) -> Unit)?,
    onEditImage: ((LibraryItem) -> Unit)?,
    onEditAudio: ((LibraryItem) -> Unit)?,
    onEditVideo: ((LibraryItem) -> Unit)?,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val date = remember(item.createdAt) {
        SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.KOREA).format(Date(item.createdAt))
    }
    var exportExpanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())
            .background(MaterialTheme.colorScheme.surface).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton("열기", Icons.Filled.OpenInNew) { onOpen(item) }
            ActionButton("공유", Icons.Filled.Share) { onShare(item) }
            ActionButton("기기에 저장", Icons.Filled.Download) { onSave(item) }
            ActionButton("이름 바꾸기", Icons.Filled.Edit) { onRename(item) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isReadableText(item) || isOfficeDocument(item)) {
                Box {
                    OutlinedButton(onClick = { exportExpanded = true }) { Text("다른 형식으로") }
                    DropdownMenu(expanded = exportExpanded, onDismissRequest = { exportExpanded = false }) {
                        ExportFormat.entries.forEach { format ->
                            DropdownMenuItem(text = { Text(format.label) }, onClick = {
                                exportExpanded = false
                                onMessage("${format.label} 파일을 만드는 중입니다.")
                                exportDocument(context, item, format, onMessage)
                            })
                        }
                    }
                }
                if (onRewrite != null) OutlinedButton(onClick = { onRewrite(item) }) { Text("고쳐 쓰기") }
            }
            when (kindOf(item)) {
                LibraryKind.IMAGE -> if (onEditImage != null) OutlinedButton(onClick = { onEditImage(item) }) { Text("편집") }
                LibraryKind.AUDIO -> if (onEditAudio != null) OutlinedButton(onClick = { onEditAudio(item) }) { Text("편집") }
                LibraryKind.VIDEO -> if (onEditVideo != null) OutlinedButton(onClick = { onEditVideo(item) }) { Text("편집") }
                else -> Unit
            }
            OutlinedButton(onClick = onDelete) { Text("삭제") }
        }
        HorizontalDivider()
        Text("만든 곳: ${item.source}", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("사용한 모델: ${item.model?.ifBlank { null } ?: "알 수 없음"}", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("시간: $date · 크기: ${Formatter.formatShortFileSize(context, item.sizeBytes)}",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!item.prompt.isNullOrBlank()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("요청 내용", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = {
                    clipboard.setText(AnnotatedString(item.prompt))
                    onMessage("요청 내용을 복사했습니다.")
                }) { Icon(Icons.Filled.ContentCopy, contentDescription = "요청 내용 복사") }
            }
            SelectionContainer {
                Text(item.prompt, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ActionButton(label: String, icon: ImageVector, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, maxLines = 1)
    }
}

private fun exportDocument(context: Context, item: LibraryItem, format: ExportFormat, onMessage: (String) -> Unit) {
    val appContext = context.applicationContext
    kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
        try {
            val library = com.dskapp.di.ServiceLocator.library(appContext)
            val source = readDocumentText(appContext, item)
            val baseName = item.name.substringBeforeLast('.', item.name)
            library.create("$baseName.${format.extension}", format.mimeType, "다른 형식으로", item.model, item.prompt) { target ->
                DocumentWriter.write(target, baseName, source, format)
            }
            withContext(Dispatchers.Main) { onMessage("${format.label} 파일을 보관함에 만들었습니다.") }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            withContext(Dispatchers.Main) { onMessage("다른 형식으로 만들지 못했습니다.") }
        }
    }
}

private suspend fun readDocumentText(context: Context, item: LibraryItem): String = withContext(Dispatchers.IO) {
    if (isOfficeDocument(item)) {
        val uri = com.dskapp.di.ServiceLocator.library(context).uri(item)
        DocumentImporter.import(context, uri).getOrThrow().map { AttachmentStore.readText(it) }.joinToString("\n\n")
    } else {
        File(item.path).readText()
    }
}

private fun isOfficeDocument(item: LibraryItem): Boolean {
    val name = item.name.lowercase(Locale.ROOT)
    return name.endsWith(".docx") || name.endsWith(".xlsx") || name.endsWith(".pptx")
}

private fun isReadableText(item: LibraryItem): Boolean {
    val name = item.name.lowercase(Locale.ROOT)
    return item.mime.startsWith("text/") || item.mime.contains("json") ||
        name.endsWith(".md") || name.endsWith(".txt") || name.endsWith(".json") ||
        name.endsWith(".csv") || name.endsWith(".xml") || name.endsWith(".html")
}

private fun kindOf(item: LibraryItem): LibraryKind =
    runCatching { LibraryKind.valueOf(item.kind) }.getOrElse { LibraryKind.of(item.mime) }

private fun iconFor(kind: LibraryKind): ImageVector = when (kind) {
    LibraryKind.DOCUMENT -> Icons.Filled.Description
    LibraryKind.IMAGE -> Icons.Filled.Image
    LibraryKind.AUDIO -> Icons.Filled.AudioFile
    LibraryKind.VIDEO -> Icons.Filled.Movie
    LibraryKind.OTHER -> Icons.Filled.Description
}

private fun formatTime(milliseconds: Long): String {
    val totalSeconds = (milliseconds / 1_000).coerceAtLeast(0)
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

private data class TextLoad(val text: String, val truncated: Boolean)

@Composable
private fun LoadingOrError(message: String? = null) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (message == null) CircularProgressIndicator()
        else Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            modifier = Modifier.padding(24.dp))
    }
}

@Composable
private fun onMessageOnce(key: Any, message: String, onMessage: (String) -> Unit) {
    LaunchedEffect(key, message) { onMessage(message) }
}

/** Larger pictures are shown smaller: the full size would not fit in memory. */
private const val MAX_PREVIEW_PX = 4096
