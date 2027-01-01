package com.dskapp.ui.document

import android.content.Context
import android.net.Uri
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.dskapp.data.ai.Capability
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.attachment.DocumentImporter
import com.dskapp.data.chat.Attachment
import com.dskapp.data.chat.AttachmentKind
import com.dskapp.data.document.DocumentHandler
import com.dskapp.data.document.DocumentSpec
import com.dskapp.data.export.DocumentWriter
import com.dskapp.data.export.ExportFormat
import com.dskapp.data.export.ExportOptions
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.work.WorkPayload
import com.dskapp.di.ServiceLocator
import com.dskapp.ui.components.ModelPickerSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MODE_NEW = "new"
private const val MODE_EDIT = "edit"
private const val MODE_BATCH = "batch"

private const val EDIT_REWRITE =
    "첨부한 문서를 더 자연스럽고 알기 쉽게 고쳐 써 주세요. 원문의 뜻은 유지해 주세요."
private const val EDIT_SUMMARY =
    "첨부한 문서의 핵심 내용을 빠뜨리지 않고 간결하게 요약해 주세요."
private const val EDIT_TRANSLATE =
    "첨부한 문서를 자연스러운 한국어로 번역해 주세요."
private const val EDIT_FORMAT =
    "첨부한 문서의 내용과 순서를 바꾸지 않고 선택한 파일 형식으로 저장해 주세요."

data class DocumentUiState(
    val sources: List<Attachment> = emptyList(),
    val importing: Boolean = false,
    val starting: Boolean = false,
    val converting: Boolean = false,
    val message: String? = null,
    val startedWorkId: Long? = null,
    val openLibrary: Boolean = false,
)

class DocumentViewModel(context: Context) : ViewModel() {
    private val appContext = context.applicationContext
    private val work = ServiceLocator.work(appContext)
    private val library = ServiceLocator.library(appContext)
    private val settings = ServiceLocator.settings(appContext)

    private val _state = MutableStateFlow(DocumentUiState())
    val state = _state.asStateFlow()
    val settingsState = settings.state
    val modelsByServer = settings.modelInfo.models

    private var initialized = false

    fun setInitialSources(sources: List<Attachment>) {
        if (initialized) return
        initialized = true
        val hasPictures = sources.any { it.kind == AttachmentKind.IMAGE }
        _state.update {
            it.copy(
                sources = sources.filter { source ->
                    source.kind == AttachmentKind.TEXT_FILE
                }.distinctBy(Attachment::localPath),
                message = if (hasPictures) {
                    "사진은 여기에서 문서 자료로 사용할 수 없습니다. 글을 읽을 수 있는 파일을 사용해 주세요."
                } else {
                    null
                },
            )
        }
    }

    fun importSources(uris: List<Uri>) {
        if (uris.isEmpty() || _state.value.importing) return
        viewModelScope.launch {
            _state.update { it.copy(importing = true) }
            try {
                val imported = mutableListOf<Attachment>()
                val ignored = mutableListOf<Attachment>()
                var failed = 0
                withContext(Dispatchers.IO) {
                    uris.forEach { uri ->
                        val result = DocumentImporter.import(appContext, uri)
                        val attachments = result.getOrNull()
                        if (attachments == null) {
                            failed += 1
                        } else {
                            attachments.forEach { attachment ->
                                if (attachment.kind == AttachmentKind.TEXT_FILE) {
                                    imported += attachment
                                } else {
                                    ignored += attachment
                                }
                            }
                        }
                    }
                    if (ignored.isNotEmpty()) {
                        AttachmentStore.deleteAll(ignored)
                    }
                }

                val pictures = ignored.count { it.kind == AttachmentKind.IMAGE }
                val otherUnsupported = ignored.size - pictures
                val notes = mutableListOf<String>()
                if (imported.isNotEmpty()) {
                    notes += "자료 ${imported.size}개를 추가했습니다."
                }
                if (pictures > 0) {
                    notes += "사진은 여기에서 문서 자료로 사용할 수 없어 제외했습니다."
                }
                if (otherUnsupported > 0) {
                    notes += "글을 읽을 수 있는 파일만 자료로 사용할 수 있습니다."
                }
                if (failed > 0) {
                    notes += "가져오지 못한 파일이 있습니다. 파일을 확인하고 다시 시도해 주세요."
                }
                if (notes.isEmpty() && imported.isEmpty()) {
                    notes += "추가할 수 있는 문서 자료가 없습니다."
                }
                _state.update { current ->
                    current.copy(
                        sources = (current.sources + imported)
                            .distinctBy(Attachment::localPath),
                        message = notes.joinToString(" "),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update {
                    it.copy(message = "자료를 가져오지 못했습니다. 잠시 후 다시 시도해 주세요.")
                }
            } finally {
                _state.update { it.copy(importing = false) }
            }
        }
    }

    fun removeSource(source: Attachment) {
        _state.update { current ->
            current.copy(sources = current.sources.filterNot {
                it.localPath == source.localPath
            })
        }
    }

    fun start(specs: List<DocumentSpec>, conversationId: Long?) {
        if (specs.isEmpty() || _state.value.starting) return
        viewModelScope.launch {
            _state.update { it.copy(starting = true) }
            try {
                val ids = withContext(Dispatchers.IO) {
                    specs.map { spec ->
                        val title = spec.request.lineSequence()
                            .firstOrNull()
                            .orEmpty()
                            .trim()
                            .take(40)
                            .ifBlank { "새 문서" }
                        work.add(
                            DocumentHandler.KIND,
                            title,
                            WorkPayload(spec = spec.encode()),
                            conversationId,
                        )
                    }
                }
                _state.update { it.copy(startedWorkId = ids.first()) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update {
                    it.copy(message = "문서 만들기를 시작하지 못했습니다. 다시 시도해 주세요.")
                }
            } finally {
                _state.update { it.copy(starting = false) }
            }
        }
    }

    fun convertWithoutModel(spec: DocumentSpec) {
        if (spec.sources.isEmpty() || spec.formats.isEmpty() || _state.value.converting) return
        viewModelScope.launch {
            _state.update { it.copy(converting = true) }
            try {
                withContext(Dispatchers.IO) {
                    val created = mutableListOf<LibraryItem>()
                    spec.sources.forEach { source ->
                        val markdown = AttachmentStore.readText(source)
                        val title = source.displayName.substringBeforeLast('.')
                            .ifBlank { "문서" }
                        spec.formats.forEach { format ->
                            val fileName = "$title.${format.extension}"
                            created += library.create(fileName, format.mimeType, "형식 바꾸기") { target ->
                                DocumentWriter.write(
                                    target = target,
                                    title = title,
                                    markdown = markdown,
                                    format = format,
                                    options = ExportOptions(
                                        tableOfContents = spec.tableOfContents,
                                        pageNumbers = spec.pageNumbers,
                                    ),
                                )
                            }
                        }
                    }
                    if (spec.zip && created.size > 1) {
                        library.zip(created, "문서 묶음.zip")
                    }
                }
                _state.update { it.copy(openLibrary = true) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update {
                    it.copy(message = "파일 형식을 바꾸지 못했습니다. 원본 파일을 확인하고 다시 시도해 주세요.")
                }
            } finally {
                _state.update { it.copy(converting = false) }
            }
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    fun consumeStarted() {
        _state.update { it.copy(startedWorkId = null) }
    }

    fun consumeOpenLibrary() {
        _state.update { it.copy(openLibrary = false) }
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(DocumentViewModel::class.java)) {
                        "Unknown ViewModel class"
                    }
                    @Suppress("UNCHECKED_CAST")
                    return DocumentViewModel(context.applicationContext) as T
                }
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DocumentScreen(
    viewModel: DocumentViewModel,
    onStarted: (workId: Long) -> Unit,
    onOpenLibrary: () -> Unit,
    onBack: () -> Unit,
    conversationId: Long? = null,
    initialRequest: String = "",
    initialSources: List<Attachment> = emptyList(),
) {
    val uiState by viewModel.state.collectAsStateWithLifecycle()
    val settingsState by viewModel.settingsState.collectAsStateWithLifecycle()
    val modelsByServer by viewModel.modelsByServer.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var mode by rememberSaveable { mutableStateOf(MODE_NEW) }
    var request by rememberSaveable { mutableStateOf(initialRequest) }
    var directFormat by rememberSaveable { mutableStateOf(false) }
    var lengthChoice by rememberSaveable { mutableStateOf("auto") }
    var customLength by rememberSaveable { mutableStateOf("5000") }
    var formatNames by rememberSaveable { mutableStateOf(ExportFormat.WORD.name) }
    var selectedModel by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewPlan by rememberSaveable { mutableStateOf(true) }
    var deepCheck by rememberSaveable { mutableStateOf(true) }
    var tableOfContents by rememberSaveable { mutableStateOf(true) }
    var pageNumbers by rememberSaveable { mutableStateOf(true) }
    var pictures by rememberSaveable { mutableStateOf(false) }
    var zipTogether by rememberSaveable { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.setInitialSources(initialSources)
    }
    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    LaunchedEffect(uiState.startedWorkId) {
        uiState.startedWorkId?.let {
            onStarted(it)
            viewModel.consumeStarted()
        }
    }
    LaunchedEffect(uiState.openLibrary) {
        if (uiState.openLibrary) {
            onOpenLibrary()
            viewModel.consumeOpenLibrary()
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        viewModel.importSources(uris)
    }

    val selectedFormats = formatNames.split(',').mapNotNull { name ->
        ExportFormat.entries.firstOrNull { it.name == name }
    }
    val batchRequests = request.lines().map(String::trim).filter(String::isNotEmpty)
    val parsedLength = when (lengthChoice) {
        "auto" -> null
        "custom" -> customLength.toIntOrNull()
        else -> lengthChoice.toIntOrNull()
    }
    val lengthValid = directFormat || when (lengthChoice) {
        "auto" -> true
        "custom" -> parsedLength != null && parsedLength in 500..300_000
        else -> parsedLength != null
    }
    val requestValid = if (mode == MODE_BATCH) {
        batchRequests.size in 2..20
    } else {
        request.isNotBlank()
    }
    val sourcesValid = mode != MODE_EDIT || uiState.sources.isNotEmpty()
    val busy = uiState.importing || uiState.starting || uiState.converting
    val canStart = !busy && requestValid && sourcesValid && lengthValid &&
        selectedFormats.isNotEmpty()
    val pictureModelAvailable = settingsState.servers.any { server ->
        server.isReady && modelsByServer[server.id].orEmpty().any { info ->
            info.can(Capability.IMAGE_GEN)
        }
    }
    val defaultModelLabel = "기본 모델 (${ServerPresets.display(settingsState.model)})"

    fun chooseMode(newMode: String) {
        mode = newMode
        directFormat = false
        reviewPlan = newMode != MODE_BATCH
    }

    fun setEditRequest(text: String, direct: Boolean = false) {
        request = text
        directFormat = direct
    }

    fun updateFormats(formats: List<ExportFormat>) {
        formatNames = formats.joinToString(",") { it.name }
        if (formats.size <= 1) zipTogether = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("문서 만들기") },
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
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "modes") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        MODE_NEW to "새 문서",
                        MODE_EDIT to "기존 문서 고치기",
                        MODE_BATCH to "여러 문서 한꺼번에",
                    ).forEach { (value, label) ->
                        FilterChip(
                            selected = mode == value,
                            onClick = { chooseMode(value) },
                            enabled = !busy,
                            label = {
                                Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            modifier = Modifier.heightIn(min = 40.dp),
                        )
                    }
                }
            }

            if (mode == MODE_EDIT) {
                item(key = "edit-actions") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("어떻게 고칠까요?", style = MaterialTheme.typography.titleSmall)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(
                                Triple("고쳐 쓰기", EDIT_REWRITE, false),
                                Triple("요약", EDIT_SUMMARY, false),
                                Triple("번역", EDIT_TRANSLATE, false),
                                Triple("형식만 바꾸기", EDIT_FORMAT, true),
                            ).forEach { (label, text, direct) ->
                                FilterChip(
                                    selected = directFormat == direct && request == text,
                                    onClick = { setEditRequest(text, direct) },
                                    enabled = !busy,
                                    label = {
                                        Text(
                                            label,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 40.dp),
                                )
                            }
                        }
                        Text(
                            text = "선택한 문장은 아래에서 직접 고칠 수 있습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            item(key = "request") {
                OutlinedTextField(
                    value = request,
                    onValueChange = {
                        request = it
                        // An instruction of the user's own needs the model.
                        directFormat = directFormat && it == EDIT_FORMAT
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !busy,
                    label = {
                        Text(
                            if (mode == MODE_BATCH) {
                                "만들 문서를 한 줄에 하나씩 적어 주세요"
                            } else {
                                "무슨 문서가 필요한가요?"
                            }
                        )
                    },
                    supportingText = {
                        Text(
                            text = when (mode) {
                                MODE_BATCH ->
                                    "현재 문서 ${batchRequests.size}개 · 2개부터 20개까지 가능하며 문서마다 비용이 따로 듭니다."
                                MODE_EDIT ->
                                    "어떻게 바꿀지 구체적으로 적으면 원하는 결과에 가까워집니다."
                                else ->
                                    "예: 우리 동네 텃밭 행사를 알리는 한 페이지 안내문을 만들어 주세요."
                            },
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    minLines = if (mode == MODE_BATCH) 6 else 3,
                    maxLines = if (mode == MODE_BATCH) 16 else 8,
                )
            }

            item(key = "source-picker") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (mode == MODE_EDIT) "고칠 문서" else "참고 자료",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    OutlinedButton(
                        onClick = { picker.launch(arrayOf("*/*")) },
                        enabled = !busy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Text(
                            if (uiState.importing) "자료를 가져오는 중…" else "자료 추가",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (mode == MODE_EDIT && uiState.sources.isEmpty()) {
                            "고치거나 형식을 바꿀 문서를 하나 이상 추가해 주세요."
                        } else {
                            "글을 읽을 수 있는 파일을 고를 수 있습니다. 사진은 여기에서 자료로 사용할 수 없습니다."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            items(
                items = uiState.sources,
                key = { "source:${it.localPath}" },
            ) { source ->
                SourceFileRow(
                    source = source,
                    enabled = !busy,
                    onRemove = { viewModel.removeSource(source) },
                )
            }

            item(key = "length") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("분량", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(
                            "알아서" to "auto",
                            "2,000자" to "2000",
                            "5,000자" to "5000",
                            "10,000자" to "10000",
                            "30,000자" to "30000",
                            "직접 입력" to "custom",
                        ).forEach { (label, value) ->
                            FilterChip(
                                selected = lengthChoice == value,
                                onClick = { lengthChoice = value },
                                enabled = !busy && !directFormat,
                                label = {
                                    Text(
                                        label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier.heightIn(min = 40.dp),
                            )
                        }
                    }
                    if (lengthChoice == "custom" && !directFormat) {
                        OutlinedTextField(
                            value = customLength,
                            onValueChange = { input ->
                                customLength = input.filter(Char::isDigit).take(6)
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            label = { Text("원하는 글자 수") },
                            supportingText = {
                                Text("500자부터 300,000자까지 입력할 수 있습니다.")
                            },
                            isError = !lengthValid,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = KeyboardType.Number
                            ),
                            singleLine = true,
                        )
                    }
                    if (directFormat) {
                        Text(
                            text = "형식만 바꿀 때는 분량과 모델 설정을 사용하지 않습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            item(key = "formats") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("저장할 파일 형식", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ExportFormat.entries.forEach { format ->
                            val selected = format in selectedFormats
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val changed = if (selected) {
                                        if (selectedFormats.size == 1) {
                                            selectedFormats
                                        } else {
                                            selectedFormats - format
                                        }
                                    } else {
                                        selectedFormats + format
                                    }
                                    updateFormats(changed)
                                },
                                enabled = !busy,
                                label = {
                                    Text(
                                        format.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier.heightIn(min = 40.dp),
                            )
                        }
                    }
                    Text(
                        text = "하나 이상 선택해 주세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (selectedFormats.size > 1) {
                        DocumentSwitch(
                            title = "압축 파일로도 묶기",
                            description = "각 파일과 함께 한 번에 내려받을 수 있는 묶음도 만듭니다.",
                            checked = zipTogether,
                            onCheckedChange = { zipTogether = it },
                            enabled = !busy,
                        )
                    }
                }
            }

            item(key = "model") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("문서를 쓸 모델", style = MaterialTheme.typography.titleSmall)
                    Card(
                        onClick = { showModelPicker = true },
                        enabled = !busy && !directFormat,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = selectedModel?.let(ServerPresets::display)
                                    ?: defaultModelLabel,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowDown,
                                contentDescription = "모델 선택",
                            )
                        }
                    }
                    Text(
                        text = if (directFormat) {
                            "모델을 쓰지 않고 원문을 읽어 선택한 형식으로 바로 저장합니다."
                        } else {
                            "기본 모델 대신 이 문서에 사용할 모델을 고를 수 있습니다."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            item(key = "document-options") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("만드는 방법", style = MaterialTheme.typography.titleSmall)
                    if (directFormat) {
                        Text(
                            text = "형식만 바꿀 때는 목차 확인, 추가 검사와 그림 만들기를 하지 않습니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    DocumentSwitch(
                        title = "쓰기 전에 목차 확인하기",
                        description = if (mode == MODE_BATCH) {
                            "문서마다 목차를 확인하려면 켜 주세요. 여러 문서에서는 기본으로 꺼져 있습니다."
                        } else {
                            "본문을 쓰기 전에 목차를 보여 주고, 확인한 뒤 이어서 만듭니다."
                        },
                        checked = reviewPlan,
                        onCheckedChange = { reviewPlan = it },
                        enabled = !busy && !directFormat,
                    )
                    DocumentSwitch(
                        title = "다 쓴 뒤 모델로 한 번 더 검사하기",
                        description = "빠진 내용과 어긋난 내용을 다시 살핍니다. 요청이 한 번 더 추가됩니다.",
                        checked = deepCheck,
                        onCheckedChange = { deepCheck = it },
                        enabled = !busy && !directFormat,
                    )
                    DocumentSwitch(
                        title = "목차 넣기",
                        description = "파일에서 지원하는 경우 문서 앞에 목차를 넣습니다.",
                        checked = tableOfContents,
                        onCheckedChange = { tableOfContents = it },
                        enabled = !busy,
                    )
                    DocumentSwitch(
                        title = "쪽 번호 넣기",
                        description = "파일에서 지원하는 경우 각 쪽에 번호를 넣습니다.",
                        checked = pageNumbers,
                        onCheckedChange = { pageNumbers = it },
                        enabled = !busy,
                    )
                    DocumentSwitch(
                        title = "그림 그려 넣기",
                        description = when {
                            directFormat ->
                                "형식만 바꿀 때는 그림을 새로 그리지 않습니다."
                            pictureModelAvailable ->
                                "내용을 이해하기 좋은 곳에 모델이 그린 그림을 넣습니다."
                            else ->
                                "그림을 그릴 수 있는 모델이 있는 서버를 연결하고 모델 정보를 확인하면 사용할 수 있습니다."
                        },
                        checked = pictures && pictureModelAvailable,
                        onCheckedChange = { pictures = it },
                        enabled = !busy && !directFormat && pictureModelAvailable,
                    )
                }
            }

            item(key = "start") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mode == MODE_BATCH) {
                        Text(
                            text = "문서 ${batchRequests.size}개를 각각 만들며, 문서마다 비용이 따로 듭니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (directFormat && mode == MODE_EDIT) {
                            "저장이 끝나면 파일 보관함을 엽니다."
                        } else {
                            "앱을 나가도 계속 만들고, 끝나면 알림을 볼 수 있습니다."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Button(
                        onClick = {
                            fun specFor(text: String) = DocumentSpec(
                                request = text,
                                formats = selectedFormats,
                                model = if (directFormat) null else selectedModel,
                                length = if (directFormat) null else parsedLength,
                                reviewPlan = if (directFormat) false else reviewPlan,
                                deepCheck = if (directFormat) false else deepCheck,
                                tableOfContents = tableOfContents,
                                pageNumbers = pageNumbers,
                                pictures = !directFormat && pictures && pictureModelAvailable,
                                sources = uiState.sources,
                                zip = zipTogether && selectedFormats.size > 1,
                            )

                            if (mode == MODE_EDIT && directFormat) {
                                viewModel.convertWithoutModel(specFor(request.trim()))
                            } else {
                                val specs = if (mode == MODE_BATCH) {
                                    batchRequests.map(::specFor)
                                } else {
                                    listOf(specFor(request.trim()))
                                }
                                viewModel.start(specs, conversationId)
                            }
                        },
                        enabled = canStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = when {
                                uiState.converting -> "파일로 저장하는 중…"
                                uiState.starting -> "만들기를 시작하는 중…"
                                else -> "만들기"
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    if (showModelPicker) {
        ModelPickerSheet(
            title = "문서를 쓸 모델 선택",
            selected = selectedModel,
            onSelect = { model ->
                selectedModel = model?.ifBlank { null }
                showModelPicker = false
            },
            onDismiss = { showModelPicker = false },
            defaultLabel = defaultModelLabel,
            showAuto = true,
        )
    }
}

@Composable
private fun SourceFileRow(
    source: Attachment,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = source.displayName,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(
                onClick = onRemove,
                enabled = enabled,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "${source.displayName} 삭제",
                )
            }
        }
    }
}

@Composable
private fun DocumentSwitch(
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
                text = title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
            )
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
