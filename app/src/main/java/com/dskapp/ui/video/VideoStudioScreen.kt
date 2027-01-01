package com.dskapp.ui.video

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.ai.Capability
import com.dskapp.data.audio.Span
import com.dskapp.data.audio.Speaker
import com.dskapp.data.audio.VoiceChoice
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryKind
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.video.VideoGoal
import com.dskapp.data.video.VideoSpec
import com.dskapp.data.work.WorkItem
import com.dskapp.data.work.WorkPayload
import com.dskapp.data.work.WorkState
import com.dskapp.ui.components.MarkdownText
import com.dskapp.ui.components.ModelPickerSheet
import kotlinx.coroutines.delay
import java.util.Locale

private const val TEXT_SEPARATOR = "\u001F"

private enum class PickTarget { SOURCES, SOUND, MUSIC, SUBTITLE }

private data class PickRequest(
    val target: PickTarget,
    val kinds: Set<LibraryKind>,
    val single: Boolean,
    val subtitlesOnly: Boolean = false,
)

private data class PartDraft(val start: String = "", val end: String = "")

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VideoStudioScreen(
    viewModel: VideoStudioViewModel,
    onOpenWork: (Long) -> Unit,
    onOpenLibrary: () -> Unit,
    onBack: () -> Unit,
    startWith: Long? = null,
    conversationId: Long? = null,
) {
    val uiState by viewModel.state.collectAsStateWithLifecycle()
    val allItems by viewModel.libraryItems.collectAsStateWithLifecycle(initialValue = emptyList())
    viewModel.settingsState.collectAsStateWithLifecycle()
    val itemsById = remember(allItems) { allItems.associateBy(LibraryItem::id) }
    val snackbarHostState = remember { SnackbarHostState() }

    var goalName by rememberSaveable { mutableStateOf("") }
    var sourceText by rememberSaveable { mutableStateOf("") }
    var activeWorkId by rememberSaveable { mutableStateOf(0L) }
    var initialApplied by rememberSaveable { mutableStateOf(false) }
    var previewId by rememberSaveable { mutableStateOf(0L) }

    var partsText by rememberSaveable { mutableStateOf("") }
    var separate by rememberSaveable { mutableStateOf(false) }
    var wish by rememberSaveable { mutableStateOf("") }
    var soundMode by rememberSaveable { mutableStateOf("none") }
    var soundId by rememberSaveable { mutableStateOf(0L) }
    var soundOffset by rememberSaveable { mutableStateOf("0") }
    var rotate by rememberSaveable { mutableStateOf(0) }
    var heightChoice by rememberSaveable { mutableStateOf(0) }
    var hevc by rememberSaveable { mutableStateOf(false) }

    var language by rememberSaveable { mutableStateOf("auto") }
    var translateChoice by rememberSaveable { mutableStateOf("") }
    var ownLanguage by rememberSaveable { mutableStateOf("") }
    var subtitleBurnIn by rememberSaveable { mutableStateOf(false) }
    var subtitleFileId by rememberSaveable { mutableStateOf(0L) }

    var prompt by rememberSaveable { mutableStateOf("") }
    var secondsChoice by rememberSaveable { mutableStateOf(4) }
    var videoSize by rememberSaveable { mutableStateOf("1280x720") }
    var selectedVideoModel by rememberSaveable { mutableStateOf<String?>(null) }
    var showGenerateModelPicker by remember { mutableStateOf(false) }
    var confirmGenerate by rememberSaveable { mutableStateOf(false) }

    var slideTextsText by rememberSaveable { mutableStateOf("") }
    var slideServerVoice by rememberSaveable { mutableStateOf(false) }
    var selectedSpeechModel by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedVoice by rememberSaveable { mutableStateOf(Speaker.DEFAULT_VOICE) }
    var musicId by rememberSaveable { mutableStateOf(0L) }
    var slidesBurnIn by rememberSaveable { mutableStateOf(false) }
    var showSpeechModelPicker by remember { mutableStateOf(false) }

    var pickRequest by remember { mutableStateOf<PickRequest?>(null) }
    var phoneTarget by remember { mutableStateOf(PickTarget.SOURCES) }
    var phoneKinds by remember { mutableStateOf(setOf(LibraryKind.VIDEO)) }
    var phoneSubtitlesOnly by remember { mutableStateOf(false) }

    val goal = VideoGoal.entries.firstOrNull { it.name == goalName }
    val sourceIds = decodeIds(sourceText)
    val sources = sourceIds.mapNotNull(itemsById::get)
    val singleSource = goal == VideoGoal.SUBTITLES || goal == VideoGoal.SUMMARY ||
        goal == VideoGoal.GENERATE
    val sourceKinds = when (goal) {
        VideoGoal.GENERATE, VideoGoal.SLIDES -> setOf(LibraryKind.IMAGE)
        else -> setOf(LibraryKind.VIDEO)
    }
    val parts = decodeParts(partsText)
    val slideTexts = decodeTexts(slideTextsText)
    val busy = uiState.importing || uiState.starting

    fun setSources(ids: List<Long>) {
        sourceText = encodeIds(ids.distinct())
        if (previewId !in ids) previewId = ids.firstOrNull() ?: 0L
    }

    fun addSources(ids: List<Long>) {
        if (ids.isEmpty()) return
        setSources(if (singleSource) listOf(ids.first()) else sourceIds + ids)
    }

    fun removeSource(index: Int) {
        val changed = sourceIds.toMutableList().apply { removeAt(index) }
        setSources(changed)
        if (goal == VideoGoal.SLIDES) {
            slideTextsText = encodeTexts(
                MutableList(sourceIds.size) { slideTexts.getOrElse(it) { "" } }.apply {
                    removeAt(index)
                }
            )
        }
    }

    fun moveSource(index: Int, delta: Int) {
        val target = index + delta
        if (target !in sourceIds.indices) return
        val changed = sourceIds.toMutableList()
        val moved = changed.removeAt(index)
        changed.add(target, moved)
        setSources(changed)
        if (goal == VideoGoal.SLIDES) {
            val texts = MutableList(sourceIds.size) { slideTexts.getOrElse(it) { "" } }
            val movedText = texts.removeAt(index)
            texts.add(target, movedText)
            slideTextsText = encodeTexts(texts)
        }
    }

    fun updateSlideText(index: Int, text: String) {
        val changed = MutableList(sources.size.coerceAtLeast(index + 1)) {
            slideTexts.getOrElse(it) { "" }
        }
        changed[index] = text
        slideTextsText = encodeTexts(changed)
    }

    fun chooseGoal(next: VideoGoal) {
        // A video the screen was opened with stays chosen when the first goal can use it.
        val opened = startWith?.takeIf { goal == null && sourceIds == listOf(it) }?.let(itemsById::get)
        val wanted = if (next == VideoGoal.GENERATE || next == VideoGoal.SLIDES) LibraryKind.IMAGE else LibraryKind.VIDEO
        val kept = opened?.takeIf { LibraryKind.of(it.mime) == wanted }
        goalName = next.name
        sourceText = kept?.let { encodeIds(listOf(it.id)) }.orEmpty()
        activeWorkId = 0L
        previewId = kept?.id ?: 0L
        secondsChoice = 4
        partsText = ""
        wish = ""
        soundId = 0L
        subtitleFileId = 0L
        prompt = ""
        slideTextsText = ""
        musicId = 0L
        confirmGenerate = false
    }

    fun begin(spec: VideoSpec, title: String) {
        viewModel.start(spec.copy(title = title), title, conversationId)
    }

    val phonePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.importSources(uris, phoneKinds, phoneSubtitlesOnly) { imported ->
            when (phoneTarget) {
                PickTarget.SOURCES -> addSources(imported)
                PickTarget.SOUND -> imported.firstOrNull()?.let { soundId = it }
                PickTarget.MUSIC -> imported.firstOrNull()?.let { musicId = it }
                PickTarget.SUBTITLE -> imported.firstOrNull()?.let { subtitleFileId = it }
            }
        }
    }

    fun launchPhone(
        target: PickTarget,
        kinds: Set<LibraryKind>,
        subtitlesOnly: Boolean = false,
    ) {
        phoneTarget = target
        phoneKinds = kinds
        phoneSubtitlesOnly = subtitlesOnly
        phonePicker.launch(
            when {
                subtitlesOnly -> arrayOf("*/*")
                LibraryKind.VIDEO in kinds -> arrayOf("video/*")
                LibraryKind.AUDIO in kinds -> arrayOf("audio/*")
                else -> arrayOf("image/*")
            }
        )
    }

    // Files deleted elsewhere leave the choices too; one that is only just arriving stays.
    var known by remember { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(allItems) {
        val gone = known - itemsById.keys
        known = itemsById.keys
        if (gone.isEmpty()) return@LaunchedEffect
        sourceIds.indices.reversed().filter { sourceIds[it] in gone }.let { lost ->
            if (lost.isNotEmpty()) {
                if (goal == VideoGoal.SLIDES) {
                    slideTextsText = encodeTexts(
                        MutableList(sourceIds.size) { slideTexts.getOrElse(it) { "" } }.apply { lost.forEach { removeAt(it) } }
                    )
                }
                setSources(sourceIds.filterNot { it in gone })
            }
        }
        if (soundId in gone) soundId = 0L
        if (musicId in gone) musicId = 0L
        if (subtitleFileId in gone) subtitleFileId = 0L
    }
    LaunchedEffect(startWith) {
        if (!initialApplied && startWith != null) {
            initialApplied = true
            sourceText = encodeIds(listOf(startWith))
            previewId = startWith
        }
    }
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    LaunchedEffect(uiState.startedWorkId) {
        uiState.startedWorkId?.let {
            activeWorkId = it
            viewModel.consumeStarted()
        }
    }
    LaunchedEffect(sourceText, goal) {
        if (goal == VideoGoal.EDIT && sourceIds.isNotEmpty()) {
            viewModel.loadLengths(sourceIds)
        }
    }

    val videoModel = selectedVideoModel ?: viewModel.modelFor(Capability.VIDEO_GEN)
    val speechModel = selectedSpeechModel ?: viewModel.modelFor(Capability.SPEECH)
    val transcribeAvailable = viewModel.modelFor(Capability.TRANSCRIBE) != null
    val translateTo = when (translateChoice) {
        "own" -> ownLanguage.trim().ifBlank { null }
        "" -> null
        else -> translateChoice
    }
    val parsedOffset = soundOffset.toDoubleOrNull()
    val partsValid = parts.all {
        val start = parsePartTime(it.start)
        val end = parsePartTime(it.end)
        start != null && end != null && end > start
    }
    val soundValid = soundMode == "none" || soundId != 0L
    val editValid = sources.isNotEmpty() && partsValid && soundValid &&
        (parts.isNotEmpty() || wish.isNotBlank()) &&
        (soundMode == "none" || parsedOffset != null)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        goal?.label ?: "영상 작업실",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (goal == null) onBack() else {
                                goalName = ""
                                activeWorkId = 0L
                            }
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenLibrary) {
                        Icon(Icons.Filled.Folder, contentDescription = "파일 보관함")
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (goal == null) {
                item(key = "intro") {
                    Text(
                        text = "먼저 하고 싶은 일을 골라 주세요. 작업을 시작하면 앱을 나가도 계속 진행됩니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                items(VideoGoal.entries, key = { "goal:${it.name}" }) { entry ->
                    GoalCard(entry) { chooseGoal(entry) }
                }
            } else {
                item(key = "source-heading") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = when (goal) {
                                VideoGoal.GENERATE -> "첫 그림을 고를 수 있습니다"
                                VideoGoal.SLIDES -> "영상에 넣을 그림"
                                VideoGoal.SOUND -> "소리를 꺼낼 영상"
                                else -> "원본 영상"
                            },
                            style = MaterialTheme.typography.titleSmall,
                        )
                        OutlinedButton(
                            onClick = {
                                pickRequest = PickRequest(
                                    PickTarget.SOURCES,
                                    sourceKinds,
                                    singleSource,
                                )
                            },
                            enabled = !busy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Filled.Folder, contentDescription = null)
                            Text(
                                "파일 보관함에서 고르기",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        OutlinedButton(
                            onClick = { launchPhone(PickTarget.SOURCES, sourceKinds) },
                            enabled = !busy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null)
                            Text(
                                if (uiState.importing) "파일을 가져오는 중…" else "휴지폰에서 가져오기",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = when (goal) {
                                VideoGoal.GENERATE ->
                                    "그림을 고륾면 그 장면에서 영상이 시작합니다. 고르지 않아도 만들 수 있습니다."
                                VideoGoal.SLIDES ->
                                    "그림은 아래 순서대로 나옵니다. 그림마다 읽을 글을 적을 수 있습니다."
                                VideoGoal.EDIT ->
                                    "영상이 여러 개면 아래 순서대로 이어 붙인 뒤 시간을 계산합니다."
                                VideoGoal.SOUND ->
                                    "영상마다 m4a 소리 파일을 하나씩 만듭니다."
                                else -> "영상을 하나 골라 주세요."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                items(
                    items = sources.withIndex().toList(),
                    key = { (index, item) -> "source:$index:${item.id}" },
                ) { (index, item) ->
                    if (goal == VideoGoal.SLIDES) {
                        SlideSourceCard(
                            item = item,
                            index = index,
                            count = sources.size,
                            text = slideTexts.getOrElse(index) { "" },
                            enabled = !busy,
                            onText = { updateSlideText(index, it) },
                            onMove = { moveSource(index, it) },
                            onRemove = { removeSource(index) },
                        )
                    } else {
                        SourceCard(
                            item = item,
                            index = index,
                            count = sources.size,
                            enabled = !busy,
                            onMove = { moveSource(index, it) },
                            onRemove = { removeSource(index) },
                            onPlay = { previewId = item.id },
                        )
                    }
                }

                when (goal) {
                    VideoGoal.EDIT -> {
                        val previewItem = sources.firstOrNull { it.id == previewId }
                            ?: sources.firstOrNull()
                        if (previewItem != null) {
                            item(key = "edit-player") {
                                val handle = rememberSaveable(
                                    previewItem.id,
                                    saver = playerHandleSaver(),
                                ) { PlayerHandle() }
                                val before = sourceIds.takeWhile { it != previewItem.id }.sumOf {
                                    uiState.lengths[it] ?: 0.0
                                }
                                val joinedPosition = before + handle.positionMs / 1000.0
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "재생 중: ${previewItem.name}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    VideoPlayer(
                                        file = java.io.File(previewItem.path),
                                        modifier = Modifier.fillMaxWidth(),
                                        state = handle,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                partsText = encodeParts(
                                                    parts + PartDraft(start = formatPartTime(joinedPosition))
                                                )
                                            },
                                            enabled = !busy,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Text("여기부터", maxLines = 1)
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                val last = parts.lastOrNull()
                                                if (last == null || last.end.isNotBlank()) {
                                                    viewModel.showMessage("먼저 ‘여기부터’를 눌러 시작 시간을 정해 주세요.")
                                                } else {
                                                    partsText = encodeParts(
                                                        parts.dropLast(1) + last.copy(
                                                            end = formatPartTime(joinedPosition)
                                                        )
                                                    )
                                                }
                                            },
                                            enabled = !busy && parts.lastOrNull()?.end?.isBlank() == true,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Text("여기까지", maxLines = 1)
                                        }
                                    }
                                    Text(
                                        text = "재생 위치를 눌러 남길 조각의 시작과 끝을 정할 수 있습니다.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        item(key = "edit-parts") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("남길 조각", style = MaterialTheme.typography.titleSmall)
                                if (parts.isEmpty()) {
                                    Text(
                                        text = "정한 조각이 없으면 부탁한 내용을 바탕으로 자를 곳을 정합니다.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                parts.forEachIndexed { index, part ->
                                    PartCard(
                                        part = part,
                                        index = index,
                                        count = parts.size,
                                        enabled = !busy,
                                        onChange = { changed ->
                                            partsText = encodeParts(
                                                parts.mapIndexed { i, old ->
                                                    if (i == index) changed else old
                                                }
                                            )
                                        },
                                        onMove = { delta ->
                                            val target = index + delta
                                            if (target in parts.indices) {
                                                val changed = parts.toMutableList()
                                                val moved = changed.removeAt(index)
                                                changed.add(target, moved)
                                                partsText = encodeParts(changed)
                                            }
                                        },
                                        onRemove = {
                                            partsText = encodeParts(
                                                parts.filterIndexed { i, _ -> i != index }
                                            )
                                        },
                                    )
                                }
                                if (parts.isNotEmpty() && !partsValid) {
                                    Text(
                                        text = "각 조각의 끝은 시작보다 늦어야 합니다.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                                OptionSwitch(
                                    title = "조각마다 따로 저장",
                                    description = "켜면 남긴 조각을 순서대로 하나씩 따로 저장하고, 끄면 모두 이어 붙입니다.",
                                    checked = separate,
                                    onCheckedChange = { separate = it },
                                    enabled = !busy && parts.isNotEmpty(),
                                )
                            }
                        }

                        if (parts.isEmpty()) {
                            item(key = "edit-wish") {
                                OutlinedTextField(
                                    value = wish,
                                    onValueChange = { wish = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !busy,
                                    label = { Text("말로 부탁하기") },
                                    supportingText = {
                                        Text("예: 앞 5초와 마지막 10초를 잘라 줘")
                                    },
                                    minLines = 2,
                                    maxLines = 5,
                                )
                            }
                        }

                        item(key = "edit-sound") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("소리", style = MaterialTheme.typography.titleSmall)
                                ChoiceChips(
                                    choices = listOf(
                                        "none" to "원래 소리 그대로",
                                        "replace" to "다른 소리로 바꾸기",
                                        "add" to "소리 더하기",
                                    ),
                                    selected = soundMode,
                                    enabled = !busy,
                                    onSelect = { soundMode = it },
                                )
                                if (soundMode != "none") {
                                    SelectedFileCard(
                                        item = itemsById[soundId],
                                        emptyText = "넣을 소리를 골라 주세요.",
                                        enabled = !busy,
                                        onLibrary = {
                                            pickRequest = PickRequest(
                                                PickTarget.SOUND,
                                                setOf(LibraryKind.AUDIO),
                                                true,
                                            )
                                        },
                                        onPhone = {
                                            launchPhone(PickTarget.SOUND, setOf(LibraryKind.AUDIO))
                                        },
                                        onRemove = { soundId = 0L },
                                    )
                                    OutlinedTextField(
                                        value = soundOffset,
                                        onValueChange = { input ->
                                            soundOffset = input.filter {
                                                it.isDigit() || it == '.' || it == '-'
                                            }.take(10)
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !busy,
                                        label = { Text("소리 시간 조절(초)") },
                                        supportingText = {
                                            Text("소리를 늦게 하려면 양수, 소리를 일찍 하려면 음수로 적어 주세요. 그림과 소리가 맞지 않을 때 사용합니다.")
                                        },
                                        isError = parsedOffset == null,
                                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                            keyboardType = KeyboardType.Decimal
                                        ),
                                        singleLine = true,
                                    )
                                }
                            }
                        }

                        item(key = "edit-picture") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("화면과 파일", style = MaterialTheme.typography.titleSmall)
                                Text("회전", style = MaterialTheme.typography.bodyMedium)
                                ChoiceChips(
                                    choices = listOf(0, 90, 180, 270).map { it to "${it}도" },
                                    selected = rotate,
                                    enabled = !busy,
                                    onSelect = { rotate = it },
                                )
                                Text("세로 해상도", style = MaterialTheme.typography.bodyMedium)
                                ChoiceChips(
                                    choices = listOf(
                                        0 to "원본",
                                        1080 to "1080",
                                        720 to "720",
                                        480 to "480",
                                    ),
                                    selected = heightChoice,
                                    enabled = !busy,
                                    onSelect = { heightChoice = it },
                                )
                                OptionSwitch(
                                    title = "용량 줄이기(HEVC)",
                                    description = "파일 크기를 줄이지만 오래된 기기에서는 재생되지 않을 수 있습니다.",
                                    checked = hevc,
                                    onCheckedChange = { hevc = it },
                                    enabled = !busy,
                                )
                            }
                        }

                        item(key = "edit-start") {
                            StartSection(
                                note = "조각은 적힌 순서대로 이어 붙이며, 편집은 휴지폰에서 진행됩니다.",
                                starting = uiState.starting,
                                enabled = editValid && !busy,
                                onClick = {
                                    val title = sources.first().name.substringBeforeLast('.')
                                        .ifBlank { "영상 편집" }
                                    begin(
                                        VideoSpec(
                                            goal = VideoGoal.EDIT,
                                            sources = sourceIds,
                                            keep = parts.map {
                                                Span(parsePartTime(it.start)!!, parsePartTime(it.end)!!)
                                            },
                                            separate = separate && parts.isNotEmpty(),
                                            wish = wish.trim(),
                                            sound = if (soundMode == "none") null else soundId,
                                            keepOwnSound = soundMode != "replace",
                                            soundOffset = parsedOffset ?: 0.0,
                                            height = heightChoice.takeIf { it != 0 },
                                            rotate = rotate,
                                            hevc = hevc,
                                        ),
                                        title,
                                    )
                                },
                            )
                        }
                    }

                    VideoGoal.SOUND -> {
                        item(key = "sound-start") {
                            StartSection(
                                note = "화면 없이 소리만 꺼내 m4a 파일로 저장합니다. 휴지폰에서 진행됩니다.",
                                starting = uiState.starting,
                                enabled = sources.isNotEmpty() && !busy,
                                onClick = {
                                    begin(
                                        VideoSpec(goal = VideoGoal.SOUND, sources = sourceIds),
                                        "영상 소리 꺼내기",
                                    )
                                },
                            )
                        }
                    }

                    VideoGoal.SUBTITLES -> {
                        item(key = "subtitle-options") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("말소리 언어", style = MaterialTheme.typography.titleSmall)
                                ChoiceChips(
                                    choices = listOf(
                                        "auto" to "자동",
                                        "ko" to "한국어",
                                        "en" to "영어",
                                        "ja" to "일본어",
                                        "zh" to "중국어",
                                    ),
                                    selected = language,
                                    enabled = !busy,
                                    onSelect = { language = it },
                                )
                                Text("번역", style = MaterialTheme.typography.titleSmall)
                                ChoiceChips(
                                    choices = listOf(
                                        "" to "없음",
                                        "한국어" to "한국어",
                                        "영어" to "영어",
                                        "일본어" to "일본어",
                                        "중국어" to "중국어",
                                        "own" to "직접 입력",
                                    ),
                                    selected = translateChoice,
                                    enabled = !busy,
                                    onSelect = { translateChoice = it },
                                )
                                if (translateChoice == "own") {
                                    OutlinedTextField(
                                        value = ownLanguage,
                                        onValueChange = { ownLanguage = it.take(30) },
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !busy,
                                        label = { Text("번역할 언어") },
                                        singleLine = true,
                                    )
                                }
                                OptionSwitch(
                                    title = "영상에 자막 넣기",
                                    description = "자막 파일과 함께 자막이 보이는 영상도 만듭니다.",
                                    checked = subtitleBurnIn,
                                    onCheckedChange = { subtitleBurnIn = it },
                                    enabled = !busy,
                                )
                                SelectedFileCard(
                                    item = itemsById[subtitleFileId],
                                    emptyText = "직접 만든 srt 자막이 있으면 골라 주세요.",
                                    enabled = !busy,
                                    onLibrary = {
                                        pickRequest = PickRequest(
                                            PickTarget.SUBTITLE,
                                            emptySet(),
                                            true,
                                            subtitlesOnly = true,
                                        )
                                    },
                                    onPhone = {
                                        launchPhone(
                                            PickTarget.SUBTITLE,
                                            emptySet(),
                                            subtitlesOnly = true,
                                        )
                                    },
                                    onRemove = { subtitleFileId = 0L },
                                    optional = true,
                                )
                                Text(
                                    text = if (subtitleFileId == 0L) {
                                        "말소리를 알아듣기 위해 소리가 음성 인식 서버로 전송됩니다. 직접 고른 srt 파일을 사용하면 소리를 복내지 않습니다."
                                    } else {
                                        "선택한 srt 파일의 자막을 사용합니다. 번역을 고륾면 자막 글만 서버로 전송됩니다."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!transcribeAvailable && subtitleFileId == 0L) {
                                    Text(
                                        text = "말소리를 알아들을 수 있는 모델이 없습니다. 설정에서 음성 인식 모델을 연결하거나 srt 파일을 골라 주세요.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        item(key = "subtitle-start") {
                            StartSection(
                                note = "자막 파일을 만들고, 선택했다면 번역본과 자막이 들어간 영상도 만듭니다.",
                                starting = uiState.starting,
                                enabled = sources.size == 1 && !busy &&
                                    (transcribeAvailable || subtitleFileId != 0L) &&
                                    (translateChoice != "own" || translateTo != null),
                                onClick = {
                                    val title = sources.first().name.substringBeforeLast('.')
                                        .ifBlank { "영상 자막" }
                                    begin(
                                        VideoSpec(
                                            goal = VideoGoal.SUBTITLES,
                                            sources = sourceIds,
                                            language = language.takeIf { it != "auto" },
                                            translateTo = translateTo,
                                            burnIn = subtitleBurnIn,
                                            subtitleFile = subtitleFileId.takeIf { it != 0L },
                                        ),
                                        title,
                                    )
                                },
                            )
                        }
                    }

                    VideoGoal.SUMMARY -> {
                        item(key = "summary-note") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "장면의 그림과 영상의 소리가 내용을 이해하는 AI 서버로 전송됩니다.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "전체 내용, 시간순 장면과 중요한 말을 정리한 문서를 만듭니다.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        item(key = "summary-start") {
                            StartSection(
                                note = "영상이 길수록 장면을 살피는 데 시간이 더 걸립니다.",
                                starting = uiState.starting,
                                enabled = sources.size == 1 && !busy,
                                onClick = {
                                    val title = sources.first().name.substringBeforeLast('.')
                                        .ifBlank { "영상 요약" }
                                    begin(
                                        VideoSpec(goal = VideoGoal.SUMMARY, sources = sourceIds),
                                        title,
                                    )
                                },
                            )
                        }
                    }

                    VideoGoal.GENERATE -> {
                        item(key = "generate-prompt") {
                            OutlinedTextField(
                                value = prompt,
                                onValueChange = { prompt = it },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !busy,
                                label = { Text("어떤 일이 일어나는 영상인가요?") },
                                supportingText = {
                                    Text("보이는 장면, 움직임과 분위기를 구체적으로 적어 주세요.")
                                },
                                minLines = 4,
                                maxLines = 10,
                            )
                        }
                        item(key = "generate-options") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("영상 길이", style = MaterialTheme.typography.titleSmall)
                                ChoiceChips(
                                    choices = listOf(4, 8, 12).map { it to "$it 초" },
                                    selected = secondsChoice,
                                    enabled = !busy,
                                    onSelect = { secondsChoice = it },
                                )
                                Text("화면 크기", style = MaterialTheme.typography.titleSmall)
                                ChoiceChips(
                                    choices = listOf(
                                        "1280x720" to "가로 1280x720",
                                        "720x1280" to "세로 720x1280",
                                    ),
                                    selected = videoSize,
                                    enabled = !busy,
                                    onSelect = { videoSize = it },
                                )
                                ModelSelectionCard(
                                    title = "영상을 만들 모델",
                                    selected = selectedVideoModel,
                                    defaultModel = viewModel.modelFor(Capability.VIDEO_GEN),
                                    enabled = !busy,
                                    onClick = { showGenerateModelPicker = true },
                                )
                                Text(
                                    text = "영상 만들기는 글을 생성하는 것보다 서버 사용료가 훨씬 많이 듭니다. 시작하기 전에 길이와 크기를 확인해 주세요.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (videoModel == null) {
                                    Text(
                                        text = "영상을 만들 수 있는 모델이 없습니다. 설정에서 영상 만들기를 지원하는 서버와 모델을 연결해 주세요.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        item(key = "generate-start") {
                            StartSection(
                                note = "서버에서 영상이 완성될 때까지 기다린 뒤 파일 보관함에 저장합니다.",
                                starting = uiState.starting,
                                enabled = prompt.isNotBlank() && videoModel != null && !busy,
                                onClick = { confirmGenerate = true },
                            )
                        }
                    }

                    VideoGoal.SLIDES -> {
                        item(key = "slides-options") {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    text = "글이 없는 그림을 보여 줄 시간",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                ChoiceChips(
                                    choices = listOf(2, 4, 6, 8).map { it to "$it 초" },
                                    selected = secondsChoice,
                                    enabled = !busy,
                                    onSelect = { secondsChoice = it },
                                )
                                Text("글을 읽을 목소리", style = MaterialTheme.typography.titleSmall)
                                ChoiceChips(
                                    choices = listOf(false to "휴지폰 목소리(묚료)", true to "서버 목소리"),
                                    selected = slideServerVoice,
                                    enabled = !busy && (speechModel != null || !slideServerVoice),
                                    onSelect = { slideServerVoice = it },
                                )
                                if (slideServerVoice) {
                                    ModelSelectionCard(
                                        title = "목소리를 만들 모델",
                                        selected = selectedSpeechModel,
                                        defaultModel = viewModel.modelFor(Capability.SPEECH),
                                        enabled = !busy,
                                        onClick = { showSpeechModelPicker = true },
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Speaker.SERVER_VOICES.forEach { voice ->
                                            FilterChip(
                                                selected = selectedVoice == voice,
                                                onClick = { selectedVoice = voice },
                                                enabled = !busy,
                                                label = {
                                                    Text(
                                                        voice,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                },
                                                modifier = Modifier.heightIn(min = 40.dp),
                                            )
                                        }
                                    }
                                }
                                if (slideServerVoice && speechModel == null) {
                                    Text(
                                        text = "글을 읽을 수 있는 서버 모델이 없습니다. 설정에서 음성 모델을 연결하거나 휴지폰 목소리를 골라 주세요.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                SelectedFileCard(
                                    item = itemsById[musicId],
                                    emptyText = "배경 음악을 넣으려면 소리 파일을 골라 주세요.",
                                    enabled = !busy,
                                    onLibrary = {
                                        pickRequest = PickRequest(
                                            PickTarget.MUSIC,
                                            setOf(LibraryKind.AUDIO),
                                            true,
                                        )
                                    },
                                    onPhone = {
                                        launchPhone(PickTarget.MUSIC, setOf(LibraryKind.AUDIO))
                                    },
                                    onRemove = { musicId = 0L },
                                    optional = true,
                                )
                                OptionSwitch(
                                    title = "글을 자막으로 넣기",
                                    description = "그림에 적은 글을 읽는 동안 화면 아래에도 보여 줍니다.",
                                    checked = slidesBurnIn,
                                    onCheckedChange = { slidesBurnIn = it },
                                    enabled = !busy,
                                )
                                Text(
                                    text = if (slideServerVoice) {
                                        "서버 목소리를 쓰면 읽을 글이 음성 서버로 전송됩니다."
                                    } else {
                                        "휴지폰 목소리를 사용하면 그림과 글이 밖으로 전송되지 않고 모두 휴지폰에서 영상으로 만들어집니다."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        item(key = "slides-start") {
                            StartSection(
                                note = "그림이 글을 읽는 동안 보이며, 글이 없는 그림은 고른 시간만큼 보여 줍니다.",
                                starting = uiState.starting,
                                enabled = sources.isNotEmpty() && !busy &&
                                    (!slideServerVoice || speechModel != null),
                                onClick = {
                                    begin(
                                        VideoSpec(
                                            goal = VideoGoal.SLIDES,
                                            sources = sourceIds,
                                            texts = List(sources.size) {
                                                slideTexts.getOrElse(it) { "" }
                                            },
                                            seconds = secondsChoice,
                                            voice = VoiceChoice(
                                                model = if (slideServerVoice) speechModel else null,
                                                voice = selectedVoice,
                                            ),
                                            sound = musicId.takeIf { it != 0L },
                                            burnIn = slidesBurnIn,
                                        ),
                                        "그림과 글로 만든 영상",
                                    )
                                },
                            )
                        }
                    }
                }

                if (activeWorkId != 0L) {
                    item(key = "active-work") {
                        val workFlow = remember(activeWorkId) { viewModel.observeWork(activeWorkId) }
                        val workItem by workFlow.collectAsStateWithLifecycle(initialValue = null)
                        workItem?.let { item ->
                            WorkStatusCard(
                                item = item,
                                viewModel = viewModel,
                                onOpenWork = { onOpenWork(item.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    pickRequest?.let { request ->
        LibraryPickerSheet(
            title = when (request.target) {
                PickTarget.SOURCES -> if (LibraryKind.IMAGE in request.kinds) "그림 고르기" else "영상 고르기"
                PickTarget.SOUND, PickTarget.MUSIC -> "소리 고르기"
                PickTarget.SUBTITLE -> "srt 자막 고르기"
            },
            items = allItems.filter { item ->
                if (request.subtitlesOnly) {
                    item.name.endsWith(".srt", ignoreCase = true)
                } else {
                    LibraryKind.of(item.mime) in request.kinds
                }
            },
            onDismiss = { pickRequest = null },
            onSelect = { item ->
                when (request.target) {
                    PickTarget.SOURCES -> addSources(listOf(item.id))
                    PickTarget.SOUND -> soundId = item.id
                    PickTarget.MUSIC -> musicId = item.id
                    PickTarget.SUBTITLE -> subtitleFileId = item.id
                }
                pickRequest = null
            },
        )
    }

    if (showGenerateModelPicker) {
        ModelPickerSheet(
            title = "영상을 만들 모델 선택",
            selected = selectedVideoModel,
            onSelect = {
                selectedVideoModel = it?.ifBlank { null }
                showGenerateModelPicker = false
            },
            onDismiss = { showGenerateModelPicker = false },
            defaultLabel = viewModel.modelFor(Capability.VIDEO_GEN)?.let {
                "기본 모델 (${ServerPresets.display(it)})"
            } ?: "사용할 수 있는 모델 없음",
            showAuto = true,
            needs = Capability.VIDEO_GEN,
        )
    }

    if (showSpeechModelPicker) {
        ModelPickerSheet(
            title = "목소리를 만들 모델 선택",
            selected = selectedSpeechModel,
            onSelect = {
                selectedSpeechModel = it?.ifBlank { null }
                showSpeechModelPicker = false
            },
            onDismiss = { showSpeechModelPicker = false },
            defaultLabel = viewModel.modelFor(Capability.SPEECH)?.let {
                "기본 모델 (${ServerPresets.display(it)})"
            } ?: "사용할 수 있는 모델 없음",
            showAuto = true,
            needs = Capability.SPEECH,
        )
    }

    if (confirmGenerate && videoModel != null) {
        AlertDialog(
            onDismissRequest = { confirmGenerate = false },
            title = { Text("이대로 영상을 만들까요?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "모델: ${ServerPresets.display(videoModel)}",
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("길이: $secondsChoice 초")
                    Text(
                        "크기: ${if (videoSize == "1280x720") "가로" else "세로"} $videoSize"
                    )
                    Text(
                        text = "서버 사용료가 발생하며 영상은 글보다 비용이 훨씬 많이 들 수 있습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmGenerate = false
                        begin(
                            VideoSpec(
                                goal = VideoGoal.GENERATE,
                                sources = sourceIds,
                                prompt = prompt.trim(),
                                seconds = secondsChoice,
                                size = videoSize,
                                model = videoModel,
                            ),
                            prompt.trim().lineSequence().firstOrNull().orEmpty().take(40)
                                .ifBlank { "새 영상" },
                        )
                    }
                ) {
                    Text("만들기")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmGenerate = false }) {
                    Text("취소")
                }
            },
        )
    }
}

@Composable
private fun GoalCard(goal: VideoGoal, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(goal.label, style = MaterialTheme.typography.titleMedium)
            Text(
                text = when (goal) {
                    VideoGoal.EDIT -> "여러 영상을 이어 붙이고 원하는 부분만 남기거나 화면과 소리를 고칩니다."
                    VideoGoal.SOUND -> "영상에서 화면을 빼고 소리만 파일로 저장합니다."
                    VideoGoal.SUBTITLES -> "말소리를 받아 적고 번역하거나 영상에 자막을 넣습니다."
                    VideoGoal.SUMMARY -> "장면과 말소리를 살펴 전체 내용과 중요한 부분을 정리합니다."
                    VideoGoal.GENERATE -> "설명한 장면이 움직이는 새 영상을 AI 서버에서 만듭니다."
                    VideoGoal.SLIDES -> "그림과 읽을 글을 순서대로 넣어 목소리가 있는 영상을 만듭니다."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SourceCard(
    item: LibraryItem,
    index: Int,
    count: Int,
    enabled: Boolean,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
    onPlay: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${index + 1}. ${item.name}",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(
                onClick = onPlay,
                enabled = enabled,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "${item.name} 재생")
            }
            IconButton(
                onClick = { onMove(-1) },
                enabled = enabled && index > 0,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "앞으로 옮기기")
            }
            IconButton(
                onClick = { onMove(1) },
                enabled = enabled && index < count - 1,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "뒤로 옮기기")
            }
            IconButton(
                onClick = onRemove,
                enabled = enabled,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = "${item.name} 빼기")
            }
        }
    }
}

@Composable
private fun SlideSourceCard(
    item: LibraryItem,
    index: Int,
    count: Int,
    text: String,
    enabled: Boolean,
    onText: (String) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "${index + 1}. ${item.name}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = { onMove(-1) },
                    enabled = enabled && index > 0,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "앞으로 옮기기")
                }
                IconButton(
                    onClick = { onMove(1) },
                    enabled = enabled && index < count - 1,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "뒤로 옮기기")
                }
                IconButton(
                    onClick = onRemove,
                    enabled = enabled,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "${item.name} 빼기")
                }
            }
            OutlinedTextField(
                value = text,
                onValueChange = onText,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp),
                enabled = enabled,
                label = { Text("이 그림에서 읽을 글") },
                supportingText = { Text("비우면 읽지 않고 고른 시간만큼 그림을 보여 줍니다.") },
                minLines = 2,
                maxLines = 6,
            )
        }
    }
}

@Composable
private fun PartCard(
    part: PartDraft,
    index: Int,
    count: Int,
    enabled: Boolean,
    onChange: (PartDraft) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "조각 ${index + 1}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                IconButton(
                    onClick = { onMove(-1) },
                    enabled = enabled && index > 0,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "조각을 앞으로 옮기기")
                }
                IconButton(
                    onClick = { onMove(1) },
                    enabled = enabled && index < count - 1,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "조각을 뒤로 옮기기")
                }
                IconButton(
                    onClick = onRemove,
                    enabled = enabled,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "조각 삭제")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = part.start,
                    onValueChange = { onChange(part.copy(start = it.take(16))) },
                    modifier = Modifier.weight(1f),
                    enabled = enabled,
                    label = { Text("시작", maxLines = 1) },
                    supportingText = { Text("분:초.소수") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Decimal
                    ),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = part.end,
                    onValueChange = { onChange(part.copy(end = it.take(16))) },
                    modifier = Modifier.weight(1f),
                    enabled = enabled,
                    label = { Text("끝", maxLines = 1) },
                    supportingText = { Text("분:초.소수") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Decimal
                    ),
                    singleLine = true,
                )
            }
        }
    }
}

@Composable
private fun <T> ChoiceChips(
    choices: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean,
    onSelect: (T) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        choices.forEach { (value, label) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                enabled = enabled,
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.heightIn(min = 40.dp),
            )
        }
    }
}

@Composable
private fun OptionSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SelectedFileCard(
    item: LibraryItem?,
    emptyText: String,
    enabled: Boolean,
    onLibrary: () -> Unit,
    onPhone: () -> Unit,
    onRemove: () -> Unit,
    optional: Boolean = false,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (item == null) {
                Text(
                    emptyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.name,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    IconButton(onClick = onRemove, enabled = enabled) {
                        Icon(Icons.Filled.Close, contentDescription = "선택한 파일 빼기")
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onLibrary,
                    enabled = enabled,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp),
                ) {
                    Text("보관함", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onPhone,
                    enabled = enabled,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp),
                ) {
                    Text("휴지폰", maxLines = 1)
                }
            }
            if (optional) {
                Text(
                    "고르지 않아도 됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ModelSelectionCard(
    title: String,
    selected: String?,
    defaultModel: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Card(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = selected?.let(ServerPresets::display)
                        ?: defaultModel?.let { "기본 모델 (${ServerPresets.display(it)})" }
                        ?: "사용할 수 있는 모델 없음",
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "모델 선택")
            }
        }
    }
}

@Composable
private fun StartSection(
    note: String,
    starting: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            note,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text(if (starting) "작업을 시작하는 중…" else "만들기", maxLines = 1)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryPickerSheet(
    title: String,
    items: List<LibraryItem>,
    onSelect: (LibraryItem) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "title") {
                Text(title, style = MaterialTheme.typography.titleLarge)
            }
            if (items.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "고를 수 있는 파일이 없습니다. 휴지폰에서 파일을 먼저 가져와 주세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            items(items, key = { "library:${it.id}" }) { item ->
                Card(onClick = { onSelect(item) }, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            item.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = item.kind,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkStatusCard(
    item: WorkItem,
    viewModel: VideoStudioViewModel,
    onOpenWork: () -> Unit,
) {
    val payload = remember(item.payload) { WorkPayload.decodeOrNull(item.payload) }
    var now by remember(item.id) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(item.id, item.state) {
        if (item.workState == WorkState.RUNNING) {
            while (true) {
                delay(1000)
                now = System.currentTimeMillis()
            }
        }
    }
    val elapsed = item.workedMs + if (item.workState == WorkState.RUNNING) {
        (now - item.updatedAt).coerceAtLeast(0L)
    } else {
        0L
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "${item.title} · ${item.workState.label}",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            item.status?.takeIf(String::isNotBlank)?.let { status ->
                Text(
                    status,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "작업 시간 ${formatElapsed(elapsed)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (item.workState == WorkState.RUNNING) {
                if (item.total > 0) {
                    LinearProgressIndicator(
                        progress = { item.done.toFloat() / item.total.toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            when (item.workState) {
                WorkState.RUNNING, WorkState.QUEUED -> {
                    OutlinedButton(
                        onClick = { viewModel.cancel(item.id) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null)
                        Text("멈추기")
                    }
                }
                WorkState.DONE -> {
                    DoneFiles(payload, item.id, viewModel)
                    val result = payload?.result.orEmpty()
                    if (result.isNotBlank()) {
                        Text("내용 정리", style = MaterialTheme.typography.titleSmall)
                        MarkdownText(result)
                    }
                }
                WorkState.PAUSED, WorkState.FAILED, WorkState.CANCELLED, WorkState.REVIEW -> {
                    Text(
                        text = item.error ?: item.status ?: "작업을 계속할 수 없는 상태입니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                    )
                    OutlinedButton(
                        onClick = { viewModel.resume(item.id) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null)
                        Text(if (item.workState == WorkState.REVIEW) "계속하기" else "다시 시도")
                    }
                }
            }
            TextButton(onClick = onOpenWork, modifier = Modifier.heightIn(min = 44.dp)) {
                Text("작업 자세히 보기")
            }
        }
    }
}

@Composable
private fun DoneFiles(
    payload: WorkPayload?,
    workId: Long,
    viewModel: VideoStudioViewModel,
) {
    val ids = payload?.files.orEmpty()
    val key = ids.joinToString(",")
    var files by remember(workId, key) { mutableStateOf<List<LibraryItem>>(emptyList()) }
    val uiState by viewModel.state.collectAsStateWithLifecycle()
    var loaded by remember(workId, key) { mutableStateOf(false) }
    LaunchedEffect(workId, key) {
        files = viewModel.workFiles(ids)
        loaded = true
    }
    if (ids.isNotEmpty() && files.isEmpty()) {
        Text(
            if (loaded) "만든 파일을 찾을 수 없습니다. 파일 보관함에서 지웠을 수 있습니다." else "만든 파일을 불러오는 중…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    files.forEach { file ->
        DoneFileCard(file, uiState.savingId == file.id, uiState.savingId == null, viewModel)
    }
}

@Composable
private fun DoneFileCard(
    item: LibraryItem,
    saving: Boolean,
    canSave: Boolean,
    viewModel: VideoStudioViewModel,
) {
    var playing by rememberSaveable(item.id) { mutableStateOf(false) }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(item.mime.ifBlank { "*/*" })
    ) { target ->
        if (target != null) viewModel.save(item, target)
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                item.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (LibraryKind.of(item.mime) == LibraryKind.VIDEO ||
                    LibraryKind.of(item.mime) == LibraryKind.AUDIO
                ) {
                    TextButton(
                        onClick = { playing = !playing },
                        modifier = Modifier.heightIn(min = 44.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Text(if (playing) "재생 닫기" else "재생", maxLines = 1)
                    }
                }
                TextButton(
                    onClick = { saveLauncher.launch(item.name) },
                    enabled = canSave,
                    modifier = Modifier.heightIn(min = 44.dp),
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null)
                    Text(if (saving) "저장 중…" else "저장", maxLines = 1)
                }
                TextButton(
                    onClick = { viewModel.share(item) },
                    modifier = Modifier.heightIn(min = 44.dp),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null)
                    Text("공유", maxLines = 1)
                }
            }
            if (playing) {
                VideoPlayer(
                    file = java.io.File(item.path),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun playerHandleSaver(): Saver<PlayerHandle, Long> = Saver(
    save = { it.positionMs },
    restore = { PlayerHandle().apply { seekTo(it) } },
)

private fun encodeIds(ids: List<Long>): String = ids.joinToString(",")

private fun decodeIds(text: String): List<Long> =
    text.split(',').mapNotNull { it.trim().toLongOrNull() }.filter { it != 0L }

private fun encodeParts(parts: List<PartDraft>): String =
    parts.joinToString(";") { "${it.start},${it.end}" }

private fun decodeParts(text: String): List<PartDraft> {
    if (text.isBlank()) return emptyList()
    return text.split(';').map { encoded ->
        PartDraft(
            start = encoded.substringBefore(','),
            end = encoded.substringAfter(',', ""),
        )
    }
}

private fun encodeTexts(texts: List<String>): String = texts.joinToString(TEXT_SEPARATOR)

private fun decodeTexts(text: String): List<String> =
    if (text.isEmpty()) emptyList() else text.split(TEXT_SEPARATOR)

private fun parsePartTime(text: String): Double? {
    val value = text.trim()
    val result = if (':' in value) {
        val pieces = value.split(':')
        if (pieces.size != 2) return null
        val minutes = pieces[0].toDoubleOrNull() ?: return null
        val seconds = pieces[1].toDoubleOrNull() ?: return null
        if (minutes < 0.0 || seconds < 0.0 || seconds >= 60.0) return null
        minutes * 60.0 + seconds
    } else {
        value.toDoubleOrNull()
    }
    return result?.takeIf { it.isFinite() && it >= 0.0 }
}

private fun formatPartTime(seconds: Double): String {
    val safe = seconds.coerceAtLeast(0.0)
    // Rounded first: 59.96 is 1:00.0, never 0:60.0.
    val tenths = Math.round(safe * 10.0)
    return String.format(Locale.US, "%d:%04.1f", tenths / 600, (tenths % 600) / 10.0)
}

private fun formatElapsed(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0L) / 1000L
    val hours = seconds / 3600L
    val minutes = seconds % 3600L / 60L
    val remainder = seconds % 60L
    return if (hours > 0) {
        "${hours}시간 ${minutes}분 ${remainder}초"
    } else if (minutes > 0) {
        "${minutes}분 ${remainder}초"
    } else {
        "${remainder}초"
    }
}
