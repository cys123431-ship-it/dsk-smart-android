@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.dskapp.ui.audio

import android.Manifest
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
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.ai.Capability
import com.dskapp.data.audio.AudioEdit
import com.dskapp.data.audio.AudioSpec
import com.dskapp.data.audio.NoteKind
import com.dskapp.data.audio.Span
import com.dskapp.data.audio.Speaker
import com.dskapp.data.audio.VoiceChoice
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryKind
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.work.WorkPayload
import com.dskapp.data.work.WorkState
import com.dskapp.ui.components.MarkdownText
import com.dskapp.ui.components.ModelPickerSheet
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val TAB_EDIT = 0
private const val TAB_TRANSCRIBE = 1
private const val TAB_SPEECH = 2

@Composable
fun AudioStudioScreen(
    viewModel: AudioStudioViewModel,
    onOpenWork: (Long) -> Unit,
    onOpenLibrary: () -> Unit,
    onBack: () -> Unit,
    startWith: Long? = null,
    conversationId: Long? = null,
) = CompositionLocalProvider(LocalStudioActions provides viewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val library by viewModel.libraryItems.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableStateOf(TAB_EDIT) }
    var libraryPicker by remember { mutableStateOf(false) }
    var pendingSave by remember { mutableStateOf<LibraryItem?>(null) }
    val currentTab = rememberUpdatedState(tab)
    val lifecycleOwner = LocalLifecycleOwner.current
    val view = LocalView.current

    val phonePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> viewModel.importSources(uris, currentTab.value != TAB_EDIT) }
    val savePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val item = pendingSave
        pendingSave = null
        if (uri != null && item != null) viewModel.save(item, uri)
    }
    val microphonePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.startRecording(currentTab.value != TAB_EDIT)
        } else {
            viewModel.showMessage("녹음하려면 마이크 사용을 허용해 주세요.")
        }
    }

    LaunchedEffect(startWith) { viewModel.loadInitial(startWith) }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.stopRecording(currentTab.value != TAB_EDIT)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.stopRecording(currentTab.value != TAB_EDIT)
            viewModel.stopPlayback()
        }
    }
    DisposableEffect(state.recorder.isRecording) {
        view.keepScreenOn = state.recorder.isRecording
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("음성 작업") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
                actions = { TextButton(onClick = onOpenLibrary) { Text("보관함") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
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
            item(key = "tabs") {
                TabRow(selectedTabIndex = tab) {
                    listOf("편집", "받아쓰기·정리", "글을 음성으로").forEachIndexed { index, label ->
                        Tab(
                            selected = tab == index,
                            onClick = { tab = index },
                            text = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }

            state.job?.let { item ->
                item(key = "job:${item.id}") {
                    WorkCard(
                        item = item,
                        files = state.jobFiles,
                        onCancel = { viewModel.cancelJob(item.id) },
                        onResume = { viewModel.resumeJob(item.id) },
                        onOpen = { onOpenWork(item.id) },
                        onPlay = viewModel::playResult,
                        onSave = { file ->
                            pendingSave = file
                            savePicker.launch(file.name)
                        },
                        onShare = viewModel::share,
                    )
                }
            }

            when (tab) {
                TAB_EDIT -> item(key = "editor") {
                    EditorPanel(
                        state = state,
                        library = library,
                        onChooseLibrary = { libraryPicker = true },
                        onChoosePhone = { phonePicker.launch(arrayOf("audio/*", "video/*")) },
                        onRecord = { microphonePermission.launch(Manifest.permission.RECORD_AUDIO) },
                        onStart = { viewModel.start(it, conversationId) },
                    )
                }
                TAB_TRANSCRIBE -> item(key = "transcribe") {
                    TranscribePanel(
                        state = state,
                        defaultModel = viewModel.modelFor(Capability.TRANSCRIBE),
                        onChooseLibrary = { libraryPicker = true },
                        onChoosePhone = { phonePicker.launch(arrayOf("audio/*", "video/*")) },
                        onRecord = { microphonePermission.launch(Manifest.permission.RECORD_AUDIO) },
                        onStart = { viewModel.start(it, conversationId) },
                    )
                }
                else -> item(key = "speech") {
                    SpeechPanel(
                        state = state,
                        library = library,
                        onStart = { viewModel.start(it, conversationId) },
                    )
                }
            }
        }
    }

    if (libraryPicker) {
        LibraryPickerDialog(
            title = "소리나 영상 파일 선택",
            items = library.filter {
                it.kind == LibraryKind.AUDIO.name || it.kind == LibraryKind.VIDEO.name
            },
            emptyText = "소리나 영상 파일이 없습니다. 휴드폰에서 파일을 가져와 주세요.",
            onSelect = {
                viewModel.addLibraryItem(it, tab != TAB_EDIT)
                libraryPicker = false
            },
            onDismiss = { libraryPicker = false },
        )
    }
}

@Composable
private fun SourceSection(
    state: AudioStudioUiState,
    single: Boolean,
    onChooseLibrary: () -> Unit,
    onChoosePhone: () -> Unit,
    onRecord: () -> Unit,
) {
    val vmActions = LocalStudioActions.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("원본 파일", style = MaterialTheme.typography.titleSmall)
        Text(
            text = if (single) {
                "소리나 영상 파일 하나를 골라 주세요. 여러 파일을 가져오면 마지막 파일을 사용합니다."
            } else {
                "여러 파일을 고른 순서대로 이어 붙입니다. 순서는 아래에서 바꿀 수 있습니다."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onChooseLibrary,
                enabled = !state.importing && !state.recorder.isRecording,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("보관함에서 선택") }
            OutlinedButton(
                onClick = onChoosePhone,
                enabled = !state.importing && !state.recorder.isRecording,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text(if (state.importing) "가져오는 중…" else "휴드폰에서 가져오기")
            }
            if (!state.recorder.isRecording) {
                Button(
                    onClick = onRecord,
                    enabled = !state.importing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text("녹음하기") }
            }
        }
        if (state.importing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        state.sources.forEachIndexed { index, item ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (state.sources.size > 1) "${index + 1}. ${item.name}" else item.name,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!single) {
                        IconButton(
                            onClick = { vmActions.moveSource(item.id, -1) },
                            enabled = index > 0,
                            modifier = Modifier.size(44.dp),
                        ) { Icon(Icons.Filled.ArrowUpward, contentDescription = "앞으로 이동") }
                        IconButton(
                            onClick = { vmActions.moveSource(item.id, 1) },
                            enabled = index < state.sources.lastIndex,
                            modifier = Modifier.size(44.dp),
                        ) { Icon(Icons.Filled.ArrowDownward, contentDescription = "뒤로 이동") }
                    }
                    IconButton(
                        onClick = { vmActions.removeSource(item.id) },
                        modifier = Modifier.size(44.dp),
                    ) { Icon(Icons.Filled.Close, contentDescription = "${item.name} 빼기") }
                }
            }
        }
        if (state.recorder.isRecording) {
            RecordingCard(state = state, single = single)
        }
    }
}

/** Keeps source callbacks without passing every recorder callback through each panel. */
private val LocalStudioActions = androidx.compose.runtime.staticCompositionLocalOf<AudioStudioViewModel> {
    error("작업실 동작이 없습니다.")
}

@Composable
private fun RecordingCard(state: AudioStudioUiState, single: Boolean) {
    val actions = LocalStudioActions.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (state.recorder.isPaused) "녹음을 잠시 멈췄습니다" else "녹음하고 있습니다 · ${elapsedTime(state.recorder.elapsedMs)}",
                style = MaterialTheme.typography.titleSmall,
            )
            LinearProgressIndicator(
                progress = { state.recorder.level },
                modifier = Modifier.fillMaxWidth().heightIn(min = 8.dp),
            )
            Text(
                "화면을 끄거나 앱을 나가면 녹음을 저장하고 멈춥니다",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (state.recorder.isPaused) actions.resumeRecording() else actions.pauseRecording()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        if (state.recorder.isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        contentDescription = null,
                    )
                    Text(if (state.recorder.isPaused) "이어서 녹음" else "잠시 멈추기")
                }
                Button(
                    onClick = { actions.stopRecording(single) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null)
                    Text("저장하고 멈추기")
                }
            }
        }
    }
}

@Composable
private fun EditorPanel(
    state: AudioStudioUiState,
    library: List<LibraryItem>,
    onChooseLibrary: () -> Unit,
    onChoosePhone: () -> Unit,
    onRecord: () -> Unit,
    onStart: (AudioSpec) -> Unit,
) {
    var selectionStart by rememberSaveable { mutableStateOf<Float?>(null) }
    var selectionEnd by rememberSaveable { mutableStateOf<Float?>(null) }
    var wish by rememberSaveable { mutableStateOf("") }
    var silenceDb by rememberSaveable { mutableStateOf(-40f) }
    var silenceLength by rememberSaveable { mutableStateOf(0.7f) }
    var gain by rememberSaveable { mutableStateOf(0f) }
    var denoise by rememberSaveable { mutableStateOf(0.7f) }
    var speed by rememberSaveable { mutableStateOf(1f) }
    var pitch by rememberSaveable { mutableStateOf(0f) }
    var fadeIn by rememberSaveable { mutableStateOf(0f) }
    var fadeOut by rememberSaveable { mutableStateOf(0f) }
    var mixDb by rememberSaveable { mutableStateOf(-18f) }
    var mixPicker by remember { mutableStateOf(false) }
    var output by rememberSaveable { mutableStateOf("m4a") }
    var bitRate by rememberSaveable { mutableStateOf(128_000) }
    var compareResult by rememberSaveable { mutableStateOf(false) }

    val actions = LocalStudioActions.current
    val selection = if (selectionStart != null && selectionEnd != null) {
        selectionStart!!..selectionEnd!!
    } else {
        null
    }
    val setSelection: (ClosedFloatingPointRange<Float>?) -> Unit = {
        selectionStart = it?.start
        selectionEnd = it?.endInclusive
    }
    val sourceKey = state.sources.joinToString(",") { it.id.toString() }
    LaunchedEffect(sourceKey) { setSelection(null) }

    val rangeLocked = state.edits.any {
        it is AudioEdit.Keep || it is AudioEdit.Remove || it is AudioEdit.RemoveSilence || it is AudioEdit.Speed
    }
    val canUseSelection = selection != null && selection.endInclusive > selection.start
    val resultAudio = state.jobFiles.firstOrNull { it.kind == LibraryKind.AUDIO.name }
    val originalPath = state.preparedPath ?: state.sources.singleOrNull()?.path
    LaunchedEffect(resultAudio == null) { if (resultAudio == null) compareResult = false }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SourceSection(
            state = state,
            single = false,
            onChooseLibrary = onChooseLibrary,
            onChoosePhone = onChoosePhone,
            onRecord = onRecord,
        )

        if (state.decoding) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("휴드폰에서 소리 파형을 읽고 있습니다")
                LinearProgressIndicator(
                    progress = { state.decodeProgress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (state.points.isNotEmpty() && state.seconds > 0.0) {
            WaveformEditor(
                points = state.points,
                seconds = state.seconds,
                silent = state.silent,
                selection = selection,
                position = state.positionSeconds,
                onSelect = setSelection,
                onSeek = actions::seek,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (resultAudio != null && originalPath != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !compareResult,
                            onClick = {
                                compareResult = false
                                actions.switchPlayback(originalPath, resultAudio, false)
                            },
                            label = { Text("원본 듣기") },
                            modifier = Modifier.heightIn(min = 40.dp),
                        )
                        FilterChip(
                            selected = compareResult,
                            onClick = {
                                compareResult = true
                                actions.switchPlayback(originalPath, resultAudio, true)
                            },
                            label = { Text("결과 듣기") },
                            modifier = Modifier.heightIn(min = 40.dp),
                        )
                    }
                    Text(
                        "바꿔 들어도 재생 위치를 유지합니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (state.playing) {
                            actions.pausePlayback()
                        } else if (compareResult && resultAudio != null) {
                            actions.playResult(resultAudio)
                        } else {
                            actions.toggleOriginal(if (compareResult) null else selection)
                        }
                    },
                    enabled = !compareResult || resultAudio != null,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = null,
                    )
                    Text(
                        "${if (state.playing) "일시 정지" else if (canUseSelection && !compareResult) "선택 구간 재생" else "재생"} · ${shortTime(state.positionSeconds)}"
                    )
                }
            }
        }

        if (rangeLocked) {
            Text(
                "앞의 편집을 먼저 저장한 뒤 이어서 편집하세요",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("편집 순서", style = MaterialTheme.typography.titleSmall)
        if (state.edits.isEmpty()) {
            Text(
                "아래에서 필요한 편집을 눌러 순서대로 추가하세요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.edits.forEachIndexed { index, edit ->
            InputChip(
                selected = true,
                onClick = { actions.removeEdit(index) },
                label = { Text("${index + 1}. ${edit.label}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "${edit.label} 편집 빼기") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = false,
                enabled = canUseSelection && !rangeLocked,
                onClick = {
                    selection?.let {
                        actions.addEdit(AudioEdit.Keep(listOf(Span(it.start * state.seconds, it.endInclusive * state.seconds))))
                    }
                },
                label = { Text("선택만 남기기") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
            FilterChip(
                selected = false,
                enabled = canUseSelection && !rangeLocked,
                onClick = {
                    selection?.let {
                        actions.addEdit(AudioEdit.Remove(listOf(Span(it.start * state.seconds, it.endInclusive * state.seconds))))
                    }
                },
                label = { Text("선택 지우기") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
            FilterChip(
                selected = false,
                onClick = { actions.addEdit(AudioEdit.Normalize) },
                label = { Text("음량 맞추기") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
            FilterChip(
                selected = false,
                onClick = { actions.addEdit(AudioEdit.Level) },
                label = { Text("작은 소리 키우기") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
            FilterChip(
                selected = false,
                onClick = { actions.addEdit(AudioEdit.Vocals) },
                label = { Text("목소리만") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
            FilterChip(
                selected = false,
                onClick = { actions.addEdit(AudioEdit.Music) },
                label = { Text("반주만") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
        }
        Text(
            "목소리만과 반주만은 스테레오 음원의 가울데 소리를 나누는 방식이라 완전히 분리되지 않을 수 있습니다",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        ParameterAdder(
            title = "무음 지우기",
            summary = "${silenceDb.roundToInt()} 데시벨 이하 · ${"%.1f".format(silenceLength)}초 이상",
            enabled = !rangeLocked,
            onAdd = { actions.addEdit(AudioEdit.RemoveSilence(silenceDb.toDouble(), silenceLength.toDouble())) },
        ) {
            LabeledSlider("조용하다고 볼 세기", silenceDb, { silenceDb = it }, -60f..-20f)
            LabeledSlider("가장 짧은 무음 길이(초)", silenceLength, { silenceLength = it }, 0.2f..3f)
        }
        ParameterAdder("음량", "${gain.roundToInt()} 데시벨", onAdd = {
            actions.addEdit(AudioEdit.Gain(gain.toDouble()))
        }) {
            LabeledSlider("음량 바꾸기", gain, { gain = it }, -20f..20f)
        }
        ParameterAdder("잡음 줄이기", "${(denoise * 100).roundToInt()}%", onAdd = {
            actions.addEdit(AudioEdit.Denoise(denoise.toDouble()))
        }) {
            LabeledSlider("잡음을 줄이는 세기", denoise, { denoise = it }, 0f..1f)
        }
        ParameterAdder("속도", "${"%.2f".format(speed)}배", onAdd = {
            actions.addEdit(AudioEdit.Speed(speed.toDouble()))
        }) {
            LabeledSlider("재생 속도", speed, { speed = it }, 0.5f..3f)
        }
        ParameterAdder("높낮이", "${pitch.roundToInt()} 반음", onAdd = {
            actions.addEdit(AudioEdit.Pitch(pitch.toDouble()))
        }) {
            LabeledSlider("높낮이", pitch, { pitch = it }, -12f..12f)
        }
        ParameterAdder("서서히 켜고 끄기", "${"%.1f".format(fadeIn)}초 · ${"%.1f".format(fadeOut)}초", onAdd = {
            actions.addEdit(AudioEdit.Fade(fadeIn.toDouble(), fadeOut.toDouble()))
        }) {
            LabeledSlider("시작에서 서서히 켜기(초)", fadeIn, { fadeIn = it }, 0f..10f)
            LabeledSlider("끝에서 서서히 끄기(초)", fadeOut, { fadeOut = it }, 0f..10f)
        }
        ParameterAdder("배경음 넣기", "${mixDb.roundToInt()} 데시벨", onAdd = { mixPicker = true }) {
            LabeledSlider("배경음 크기", mixDb, { mixDb = it }, -40f..0f)
        }

        OutlinedButton(
            onClick = { actions.addSplit(state.positionSeconds) },
            enabled = state.seconds > 0.0 && state.positionSeconds > 0.0 &&
                state.positionSeconds < state.seconds && !rangeLocked,
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("여기서 나누기 · ${shortTime(state.positionSeconds)}") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.splitAt.forEach { seconds ->
                InputChip(
                    selected = true,
                    onClick = { actions.removeSplit(seconds) },
                    label = { Text("나누는 위치 ${shortTime(seconds)}") },
                    trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "나누기 빼기") },
                )
            }
        }

        OutlinedTextField(
            value = wish,
            onValueChange = { wish = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("말로 부탁하기") },
            placeholder = { Text("앞 10초를 자르고 잡음을 줄여 줘") },
            supportingText = { Text("추가한 편집과 함께 적용하며, 어려운 부탁은 이유를 알려 드립니다.") },
            minLines = 2,
            maxLines = 5,
        )

        Text("저장 형식", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = output == "m4a",
                onClick = { output = "m4a" },
                label = { Text("M4A") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
            FilterChip(
                selected = output == "wav",
                onClick = { output = "wav" },
                label = { Text("WAV") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
        }
        if (output == "m4a") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(64_000 to "64 kbit", 128_000 to "128 kbit", 192_000 to "192 kbit").forEach { (rate, label) ->
                    FilterChip(
                        selected = bitRate == rate,
                        onClick = { bitRate = rate },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 40.dp),
                    )
                }
            }
        }
        Text(
            "원본 파일은 그대로 두고 새 파일을 만듭니다. 뒤에 추가한 편집은 앞 편집이 끝난 소리에 적용됩니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = {
                onStart(
                    AudioSpec(
                        sources = state.sources.map { it.id },
                        edits = state.edits,
                        wish = wish.trim(),
                        output = output,
                        bitRate = bitRate,
                        splitAt = state.splitAt,
                        title = state.sources.firstOrNull()?.name?.substringBeforeLast('.').orEmpty(),
                    )
                )
            },
            enabled = state.sources.isNotEmpty() && !state.starting && !state.recorder.isRecording,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(if (state.starting) "시작하는 중…" else "만들기") }
    }

    if (mixPicker) {
        LibraryPickerDialog(
            title = "배경음으로 쓸 파일 선택",
            items = library.filter { it.kind == LibraryKind.AUDIO.name },
            emptyText = "배경음으로 쓸 소리 파일이 없습니다.",
            onSelect = {
                actions.addEdit(AudioEdit.Mix(it.id, mixDb.toDouble()))
                mixPicker = false
            },
            onDismiss = { mixPicker = false },
        )
    }
}

@Composable
private fun ParameterAdder(
    title: String,
    summary: String,
    enabled: Boolean = true,
    onAdd: () -> Unit,
    content: @Composable () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
            OutlinedButton(
                onClick = onAdd,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text("$title 추가 · $summary", maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
) {
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Slider(
        value = value,
        onValueChange = onChange,
        valueRange = range,
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
    )
}

@Composable
private fun TranscribePanel(
    state: AudioStudioUiState,
    defaultModel: String?,
    onChooseLibrary: () -> Unit,
    onChoosePhone: () -> Unit,
    onRecord: () -> Unit,
    onStart: (AudioSpec) -> Unit,
) {
    var language by rememberSaveable { mutableStateOf("auto") }
    var otherLanguage by rememberSaveable { mutableStateOf("") }
    var hint by rememberSaveable { mutableStateOf("") }
    var speakers by rememberSaveable { mutableStateOf(false) }
    var subtitles by rememberSaveable { mutableStateOf(false) }
    var translate by rememberSaveable { mutableStateOf("") }
    var otherTranslation by rememberSaveable { mutableStateOf("") }
    var noteName by rememberSaveable { mutableStateOf("") }
    var selectedModel by rememberSaveable { mutableStateOf<String?>(null) }
    var modelPicker by remember { mutableStateOf(false) }

    val model = selectedModel ?: defaultModel
    val notes = NoteKind.entries.firstOrNull { it.name == noteName }
    val languageCode = when (language) {
        "auto" -> null
        "other" -> otherLanguage.trim().ifBlank { null }
        else -> language
    }
    val translateCode = when (translate) {
        "", "none" -> null
        "other" -> otherTranslation.trim().ifBlank { null }
        else -> translate
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SourceSection(
            state = state,
            single = true,
            onChooseLibrary = onChooseLibrary,
            onChoosePhone = onChoosePhone,
            onRecord = onRecord,
        )
        Text("녹음 언어", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("auto" to "자동", "ko" to "한국어", "en" to "영어", "ja" to "일본어", "zh" to "중국어", "other" to "직접 입력").forEach { (code, label) ->
                FilterChip(
                    selected = language == code,
                    onClick = { language = code },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 40.dp),
                )
            }
        }
        if (language == "other") {
            OutlinedTextField(
                value = otherLanguage,
                onValueChange = { otherLanguage = it.take(20) },
                label = { Text("언어 코드") },
                placeholder = { Text("예: es") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedTextField(
            value = hint,
            onValueChange = { hint = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("이름과 전문 용어") },
            supportingText = { Text("사람 이름, 제품 이름처럼 정확히 받아써야 할 말을 적어 주세요.") },
            minLines = 2,
            maxLines = 5,
        )
        StudioSwitch("말한 사람 나누기", "모델이 구분하지 못하면 글의 흐름으로 짐작하므로 틀릴 수 있습니다.", speakers, { speakers = it })
        StudioSwitch("자막 파일 만들기", "받아쓴 글과 함께 시간이 적힌 자막 파일을 만듭니다.", subtitles, { subtitles = it })

        Text("번역", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("none" to "없음", "ko" to "한국어", "en" to "영어", "ja" to "일본어", "zh" to "중국어", "other" to "직접 입력").forEach { (code, label) ->
                FilterChip(
                    selected = translate == code || (translate.isEmpty() && code == "none"),
                    onClick = { translate = code },
                    label = { Text(label) },
                    modifier = Modifier.heightIn(min = 40.dp),
                )
            }
        }
        if (translate == "other") {
            OutlinedTextField(
                value = otherTranslation,
                onValueChange = { otherTranslation = it.take(30) },
                label = { Text("번역할 언어") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Text("정리해서 만들기", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = notes == null,
                onClick = { noteName = "" },
                label = { Text("없음") },
                modifier = Modifier.heightIn(min = 40.dp),
            )
            NoteKind.entries.forEach { kind ->
                FilterChip(
                    selected = notes == kind,
                    onClick = { noteName = kind.name },
                    label = { Text(kind.label) },
                    modifier = Modifier.heightIn(min = 40.dp),
                )
            }
        }

        Text("음성을 글로 바꿀 모델", style = MaterialTheme.typography.titleSmall)
        Card(
            onClick = { modelPicker = true },
            enabled = defaultModel != null || selectedModel != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    model?.let(ServerPresets::display) ?: "사용할 수 있는 모델이 없습니다",
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (model != null) Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "모델 선택")
            }
        }
        if (model == null) {
            Text(
                "등록한 서버에서 음성을 글로 바꾸는 모델을 찾지 못했습니다. 휴드폰에서는 소리 편집과 글 읽기를 계속 사용할 수 있습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                "이 작업에는 녹음이 ${ServerPresets.display(model)} 서버로 전송됩니다. 민감한 내용은 별내지 말아 주세요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Button(
            onClick = {
                onStart(
                    AudioSpec(
                        sources = state.sources.map { it.id },
                        edits = emptyList(),
                        output = null,
                        transcribe = true,
                        language = languageCode,
                        hint = hint.trim(),
                        speakers = speakers,
                        subtitles = subtitles,
                        translateTo = translateCode,
                        notes = notes,
                        transcribeModel = selectedModel,
                        title = state.sources.firstOrNull()?.name?.substringBeforeLast('.').orEmpty(),
                    )
                )
            },
            enabled = state.sources.size == 1 && model != null && !state.starting &&
                !state.importing && !state.recorder.isRecording &&
                (language != "other" || languageCode != null) &&
                (translate != "other" || translateCode != null),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text(if (state.starting) "시작하는 중…" else "받아쓰기 시작") }
    }

    if (modelPicker) {
        ModelPickerSheet(
            title = "음성을 글로 바꿀 모델 선택",
            selected = selectedModel,
            onSelect = {
                selectedModel = it?.ifBlank { null }
                modelPicker = false
            },
            onDismiss = { modelPicker = false },
            defaultLabel = defaultModel?.let { "기본 모델 (${ServerPresets.display(it)})" },
            showAuto = true,
            needs = Capability.TRANSCRIBE,
        )
    }
}

@Composable
private fun SpeechPanel(
    state: AudioStudioUiState,
    library: List<LibraryItem>,
    onStart: (AudioSpec) -> Unit,
) {
    val actions = LocalStudioActions.current
    var text by rememberSaveable { mutableStateOf("") }
    var serverModel by rememberSaveable { mutableStateOf<String?>(null) }
    var voice by rememberSaveable { mutableStateOf("") }
    var speed by rememberSaveable { mutableStateOf(1f) }
    var pitch by rememberSaveable { mutableStateOf(0f) }
    var mood by rememberSaveable { mutableStateOf("") }
    var modelPicker by remember { mutableStateOf(false) }
    var voicePicker by remember { mutableStateOf(false) }
    var textPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { actions.loadPhoneVoices() }
    LaunchedEffect(state.importedText) {
        state.importedText?.let {
            text = it
            actions.consumeImportedText()
        }
    }
    val voices = if (serverModel == null) state.phoneVoices else Speaker.SERVER_VOICES
    val choice = VoiceChoice(
        model = serverModel,
        voice = voice,
        speed = speed.toDouble(),
        pitch = pitch.toDouble(),
        style = mood.trim(),
    )
    val seconds = ceil(text.length / (350.0 * speed) * 60).toLong()

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("읽을 글") },
            supportingText = {
                Text("${text.length}자 · 대략 ${approximateLength(seconds)}")
            },
            minLines = 7,
            maxLines = 18,
        )
        OutlinedButton(
            onClick = { textPicker = true },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text("파일에서 가져오기") }
        Text(
            "긴 글도 문장에 맞춰 나누어 읽고 하나의 파일로 합칩니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Text("읽을 목소리", style = MaterialTheme.typography.titleSmall)
        Card(onClick = { modelPicker = true }, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    serverModel?.let(ServerPresets::display) ?: "휴드폰 음성 (묣료)",
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "음성 모델 선택")
            }
        }
        OutlinedButton(
            onClick = { voicePicker = true },
            enabled = serverModel != null || voices.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(
                voice.ifBlank { if (serverModel == null) "휴드폰 기본 목소리" else "모델 기본 목소리" },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "목소리 선택")
        }
        if (state.voicesLoading) {
            Text("휴드폰 목소리를 확인하고 있습니다", style = MaterialTheme.typography.bodySmall)
        } else if (serverModel == null && voices.isEmpty()) {
            Text(
                "휴드폰에 설치된 기본 목소리로 읽습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LabeledSlider("말하는 속도 · ${"%.2f".format(speed)}배", speed, { speed = it }, 0.5f..2f)
        LabeledSlider("높낮이 · ${pitch.roundToInt()} 반음", pitch, { pitch = it }, -6f..6f)
        if (serverModel != null) {
            OutlinedTextField(
                value = mood,
                onValueChange = { mood = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("읽는 분위기") },
                placeholder = { Text("차분하고 따뜻하게") },
                singleLine = true,
            )
        } else {
            Text(
                "휴드폰 음성은 묣료로 서버 없이 만들며, 분위기 설정은 사용하지 않습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            "미리 듣기는 처음 100자만 읽습니다. 글자 수로 계산한 길이는 실제와 다를 수 있습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { actions.previewSpeech(text, choice) },
                enabled = text.isNotBlank() && !state.previewBusy,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(if (state.previewBusy) "만드는 중…" else "미리 듣기") }
            Button(
                onClick = {
                    onStart(
                        AudioSpec(
                            output = "m4a",
                            speakText = text,
                            voice = choice,
                            title = text.lineSequence().firstOrNull().orEmpty().take(40),
                        )
                    )
                },
                enabled = text.isNotBlank() && !state.starting && !state.previewBusy,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(if (state.starting) "시작하는 중…" else "파일 만들기") }
        }
    }

    if (modelPicker) {
        ModelPickerSheet(
            title = "글을 읽을 모델 선택",
            selected = serverModel,
            onSelect = {
                serverModel = it?.ifBlank { null }
                voice = ""
                modelPicker = false
            },
            onDismiss = { modelPicker = false },
            defaultLabel = "휴드폰 음성 (묣료)",
            showAuto = true,
            needs = Capability.SPEECH,
        )
    }
    if (voicePicker) {
        AlertDialog(
            onDismissRequest = { voicePicker = false },
            title = { Text("목소리 선택") },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 480.dp)) {
                    item(key = "default-voice") {
                        VoiceRow("기본 목소리", voice.isEmpty()) {
                            voice = ""
                            voicePicker = false
                        }
                    }
                    items(items = voices, key = { "voice:$it" }) { name ->
                        VoiceRow(name, voice == name) {
                            voice = name
                            voicePicker = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { voicePicker = false }) { Text("닫기") } },
        )
    }
    if (textPicker) {
        LibraryPickerDialog(
            title = "읽을 글 파일 선택",
            items = library.filter { it.kind == LibraryKind.DOCUMENT.name && it.mime.startsWith("text/") },
            emptyText = "읽을 수 있는 글 파일이 없습니다.",
            onSelect = {
                actions.readLibraryText(it)
                textPicker = false
            },
            onDismiss = { textPicker = false },
        )
    }
}

@Composable
private fun VoiceRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (selected) Icon(Icons.Filled.Check, contentDescription = "선택함")
        }
    }
}

@Composable
private fun StudioSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().clickable { onCheckedChange(!checked) },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, modifier = Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = null)
        }
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun WorkCard(
    item: com.dskapp.data.work.WorkItem,
    files: List<LibraryItem>,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    onOpen: () -> Unit,
    onPlay: (LibraryItem) -> Unit,
    onSave: (LibraryItem) -> Unit,
    onShare: (LibraryItem) -> Unit,
) {
    var now by remember(item.id) { mutableLongStateOf(System.currentTimeMillis()) }
    val payload = remember(item.payload) { WorkPayload.decodeOrNull(item.payload) }
    LaunchedEffect(item.id, item.state) {
        if (item.workState == WorkState.RUNNING) {
            while (true) {
                now = System.currentTimeMillis()
                kotlinx.coroutines.delay(1_000)
            }
        }
    }
    val elapsed = item.workedMs + if (item.workState == WorkState.RUNNING) (now - item.updatedAt).coerceAtLeast(0) else 0
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(item.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            when (item.workState) {
                WorkState.RUNNING, WorkState.QUEUED -> {
                    Text("${item.workState.label} · ${elapsedTime(elapsed)}")
                    Text(item.status ?: "작업이 끝나면 결과가 여기에 나타납니다.")
                    OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("멈추기")
                    }
                }
                WorkState.DONE -> {
                    Text(item.status ?: "작업을 마쳤습니다.")
                    payload?.result?.takeIf { it.isNotBlank() }?.let { MarkdownText(it) }
                    if (files.isEmpty()) {
                        Text(
                            "만든 파일을 찾고 있습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    files.forEach { file ->
                        HorizontalDivider()
                        Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (file.kind == LibraryKind.AUDIO.name) {
                                TextButton(onClick = { onPlay(file) }, modifier = Modifier.heightIn(min = 44.dp)) {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                    Text("재생")
                                }
                            }
                            TextButton(onClick = { onSave(file) }, modifier = Modifier.heightIn(min = 44.dp)) {
                                Icon(Icons.Filled.Save, contentDescription = null)
                                Text("저장")
                            }
                            TextButton(onClick = { onShare(file) }, modifier = Modifier.heightIn(min = 44.dp)) {
                                Icon(Icons.Filled.Share, contentDescription = null)
                                Text("공유")
                            }
                        }
                    }
                }
                else -> {
                    Text(item.error ?: item.status ?: "작업을 끝내지 못했습니다.")
                    OutlinedButton(onClick = onResume, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("다시 시도")
                    }
                }
            }
            TextButton(onClick = onOpen, modifier = Modifier.heightIn(min = 44.dp)) { Text("작업 자세히 보기") }
        }
    }
}

@Composable
private fun LibraryPickerDialog(
    title: String,
    items: List<LibraryItem>,
    emptyText: String,
    onSelect: (LibraryItem) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (items.isEmpty()) {
                Text(emptyText, style = MaterialTheme.typography.bodyMedium)
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 480.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(items = items, key = { "library:${it.id}" }) { item ->
                        Card(onClick = { onSelect(item) }, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(12.dp)) {
                                Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    item.source,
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
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
    )
}

private fun elapsedTime(milliseconds: Long): String {
    val seconds = milliseconds / 1_000
    return "%02d:%02d".format(seconds / 60, seconds % 60)
}

private fun shortTime(seconds: Double): String {
    val whole = seconds.toLong().coerceAtLeast(0)
    return "%d:%02d".format(whole / 60, whole % 60)
}

private fun approximateLength(seconds: Long): String = when {
    seconds < 60 -> "${seconds.coerceAtLeast(1)}초"
    seconds % 60 == 0L -> "${seconds / 60}분"
    else -> "${seconds / 60}분 ${seconds % 60}초"
}
