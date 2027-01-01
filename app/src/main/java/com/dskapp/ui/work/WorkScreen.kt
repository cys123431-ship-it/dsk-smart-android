package com.dskapp.ui.work

import com.dskapp.data.work.TaskHandler
import com.dskapp.data.github.CodeHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.work.StepState
import com.dskapp.data.work.WorkItem
import com.dskapp.data.work.WorkPayload
import com.dskapp.data.work.WorkState
import com.dskapp.data.work.WorkStep
import com.dskapp.ui.components.MarkdownText
import com.dskapp.ui.components.ModelPickerSheet
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class WorkFilter(val label: String) {
    ALL("전체"),
    ACTIVE("진행 중"),
    REVIEW("확인 필요"),
    FINISHED("끝남");

    fun accepts(item: WorkItem): Boolean = when (this) {
        ALL -> true
        ACTIVE -> item.workState == WorkState.QUEUED ||
            item.workState == WorkState.RUNNING ||
            item.workState == WorkState.PAUSED
        REVIEW -> item.workState == WorkState.REVIEW
        FINISHED -> item.workState.isFinished
    }
}

private data class EditableStep(
    val id: Long,
    val title: String,
    val brief: String,
    val model: String?,
)

private data class EditablePlan(
    val title: String,
    val steps: List<EditableStep>,
    val maxCost: String,
    val nextId: Long,
) {
    fun applyTo(base: WorkPayload, review: Boolean, maxCostUsd: Double?): WorkPayload {
        val originals = base.steps.mapIndexed { index, step -> index.toLong() to step }.toMap()
        val chosen = if (review) steps.filter { it.title.isNotBlank() } else steps
        return base.copy(
            title = if (review) title.trim() else base.title,
            steps = chosen.map { edited ->
                val original = originals[edited.id] ?: WorkStep(title = edited.title)
                if (review) {
                    original.copy(
                        title = edited.title.trim(),
                        brief = edited.brief.trim(),
                        model = edited.model,
                    )
                } else {
                    original.copy(model = edited.model)
                }
            },
            maxCostUsd = maxCostUsd,
        )
    }

    companion object {
        fun from(payload: WorkPayload?, itemTitle: String): EditablePlan {
            val steps = payload?.steps.orEmpty()
            val payloadTitle = payload?.title.orEmpty()
            return EditablePlan(
                title = if (payloadTitle.isBlank()) itemTitle else payloadTitle,
                steps = steps.mapIndexed { index, step ->
                    EditableStep(index.toLong(), step.title, step.brief, step.model)
                },
                maxCost = payload?.maxCostUsd?.toString().orEmpty(),
                nextId = steps.size.toLong(),
            )
        }
    }
}

private val EditablePlanSaver = listSaver<EditablePlan, Any>(
    save = { plan ->
        buildList {
            add(plan.title)
            add(plan.maxCost)
            add(plan.nextId)
            plan.steps.forEach { step ->
                add(step.id)
                add(step.title)
                add(step.brief)
                add(step.model.orEmpty())
            }
        }
    },
    restore = { saved ->
        val restoredSteps = saved.drop(3).chunked(4).mapNotNull { values ->
            if (values.size != 4) return@mapNotNull null
            EditableStep(
                id = values[0] as Long,
                title = values[1] as String,
                brief = values[2] as String,
                model = (values[3] as String).ifBlank { null },
            )
        }
        EditablePlan(
            title = saved[0] as String,
            steps = restoredSteps,
            maxCost = saved[1] as String,
            nextId = saved[2] as Long,
        )
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkScreen(
    viewModel: WorkViewModel,
    initialId: Long?,
    onOpenLibrary: () -> Unit,
    onOpenReview: (Long) -> Unit,
    onOpenConversation: (Long) -> Unit,
    onBack: () -> Unit,
) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val selectedId by viewModel.selectedId.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val parallel by viewModel.parallel.collectAsStateWithLifecycle()
    val files by viewModel.files.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val hasRunning = items.any { it.workState == WorkState.RUNNING }

    LaunchedEffect(initialId) {
        if (initialId != null) viewModel.select(initialId)
    }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(it) }
    }
    LaunchedEffect(hasRunning) {
        while (hasRunning) {
            now = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    LaunchedEffect(selected?.id, selected?.payload) {
        val ids = selected?.payload
            ?.let { WorkPayload.decodeOrNull(it) }
            ?.files
            .orEmpty()
        viewModel.loadFiles(ids)
    }

    val showMessage: (String) -> Unit = { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val sideBySide = maxWidth >= 840.dp
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("작업") },
                    navigationIcon = {
                        IconButton(
                            onClick = {
                                if (!sideBySide && selectedId != null) {
                                    viewModel.closeDetail()
                                } else {
                                    onBack()
                                }
                            },
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "뒤로",
                            )
                        }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding(),
            ) {
                if (sideBySide) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        WorkList(
                            items = items,
                            parallel = parallel,
                            now = now,
                            onParallel = viewModel::setParallel,
                            runningSince = viewModel::runningSince,
                            onSelect = viewModel::select,
                            modifier = Modifier.width(360.dp),
                        )
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .width(1.dp)
                                .background(MaterialTheme.colorScheme.outlineVariant),
                        )
                        WorkDetailPane(
                            item = selected,
                            waiting = selectedId != null,
                            files = files,
                            now = now,
                            viewModel = viewModel,
                            onOpenLibrary = onOpenLibrary,
                            onOpenReview = onOpenReview,
                            onOpenConversation = onOpenConversation,
                            onShowMessage = showMessage,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else if (selectedId != null) {
                    WorkDetailPane(
                        item = selected,
                        waiting = true,
                        files = files,
                        now = now,
                        viewModel = viewModel,
                        onOpenLibrary = onOpenLibrary,
                        onOpenReview = onOpenReview,
                        onOpenConversation = onOpenConversation,
                        onShowMessage = showMessage,
                    )
                } else {
                    WorkList(
                        items = items,
                        parallel = parallel,
                        now = now,
                        onParallel = viewModel::setParallel,
                        runningSince = viewModel::runningSince,
                        onSelect = viewModel::select,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun WorkList(
    items: List<WorkItem>,
    parallel: Int,
    now: Long,
    onParallel: (Int) -> Unit,
    runningSince: (Long) -> Long?,
    onSelect: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var filterName by rememberSaveable { mutableStateOf(WorkFilter.ALL.name) }
    val filter = WorkFilter.valueOf(filterName)
    val visible = items.filter(filter::accepts)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "controls") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    WorkFilter.entries.forEach { choice ->
                        FilterChip(
                            selected = filter == choice,
                            onClick = { filterName = choice.name },
                            label = { Text(choice.label) },
                            modifier = Modifier.heightIn(min = 40.dp),
                        )
                    }
                }
                Text(
                    text = "동시에 진행할 작업 수",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    (1..3).forEach { count ->
                        FilterChip(
                            selected = parallel == count,
                            onClick = { onParallel(count) },
                            label = { Text("동시에 ${count}개") },
                            modifier = Modifier.heightIn(min = 40.dp),
                        )
                    }
                }
                Spacer(Modifier.padding(top = 2.dp))
            }
        }
        if (visible.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = if (items.isEmpty()) "아직 작업이 없습니다." else "이 분류의 작업이 없습니다.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            items(visible, key = { it.id }) { item ->
                Card(
                    onClick = { onSelect(item.id) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    WorkSummary(
                        item = item,
                        now = now,
                        runningSince = runningSince(item.id),
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkSummary(item: WorkItem, now: Long, runningSince: Long?, modifier: Modifier = Modifier) {
    val running = item.workState == WorkState.RUNNING
    val workedMs = item.workedMs + if (running) {
        (now - (runningSince ?: now)).coerceAtLeast(0L)
    } else {
        0L
    }
    val stateColor = when (item.workState) {
        WorkState.REVIEW -> MaterialTheme.colorScheme.tertiary
        WorkState.FAILED, WorkState.PAUSED -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = item.workState.label,
            style = MaterialTheme.typography.labelMedium,
            color = stateColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        item.status?.takeIf { it.isNotBlank() }?.let { status ->
            Text(
                text = status,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (item.total > 0) {
            LinearProgressIndicator(
                progress = { (item.done.toFloat() / item.total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "${item.done}/${item.total}단계",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "작업 시간 ${formatDuration(workedMs)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val remainingSteps = (item.total - item.done).coerceAtLeast(0)
        if (!item.workState.isFinished && item.done >= 2 && remainingSteps > 0) {
            val remainingMs = workedMs / item.done * remainingSteps
            Text(
                text = formatRemaining(remainingMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item.costUsd?.let { cost ->
            Text(
                text = "비용 ${String.format(Locale.US, "$%.4f", cost)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item.error?.takeIf { it.isNotBlank() }?.let { error ->
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WorkDetailPane(
    item: WorkItem?,
    waiting: Boolean,
    files: List<LibraryItem>,
    now: Long,
    viewModel: WorkViewModel,
    onOpenLibrary: () -> Unit,
    onOpenReview: (Long) -> Unit,
    onOpenConversation: (Long) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (item != null) {
        WorkDetail(
            item = item,
            files = files,
            now = now,
            viewModel = viewModel,
            onOpenLibrary = onOpenLibrary,
            onOpenReview = onOpenReview,
            onOpenConversation = onOpenConversation,
            onShowMessage = onShowMessage,
            modifier = modifier,
        )
    } else {
        Box(
            modifier = modifier.fillMaxSize().padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (waiting) "작업 정보를 불러오는 중입니다." else "작업을 선택해 주세요.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WorkDetail(
    item: WorkItem,
    files: List<LibraryItem>,
    now: Long,
    viewModel: WorkViewModel,
    onOpenLibrary: () -> Unit,
    onOpenReview: (Long) -> Unit,
    onOpenConversation: (Long) -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val payload = remember(item.payload) { WorkPayload.decodeOrNull(item.payload) }
    val planState = rememberSaveable(item.id, item.workState, stateSaver = EditablePlanSaver) {
        mutableStateOf(EditablePlan.from(payload, item.title))
    }
    var confirmDelete by rememberSaveable(item.id) { mutableStateOf(false) }
    var editPausedModels by rememberSaveable(item.id, item.workState) { mutableStateOf(false) }
    var modelPickerIndex by rememberSaveable(item.id, item.workState) { mutableStateOf<Int?>(null) }
    var logExpanded by rememberSaveable(item.id) { mutableStateOf(false) }
    var actionError by rememberSaveable(item.id) { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current

    fun updateStep(index: Int, change: (EditableStep) -> EditableStep) {
        val plan = planState.value
        planState.value = plan.copy(
            steps = plan.steps.mapIndexed { i, step -> if (i == index) change(step) else step },
        )
    }

    /** The edited plan to go on with, or null with the reason shown. */
    fun editedPayload(review: Boolean): WorkPayload? {
        val base = payload
        if (base == null) {
            actionError = "계획 정보를 읽지 못했습니다."
            return null
        }
        val plan = planState.value
        if (review && plan.steps.none { it.title.isNotBlank() }) {
            actionError = "제목을 입력한 단계가 하나 이상 필요합니다."
            return null
        }
        val limitText = plan.maxCost.trim()
        val limit = if (limitText.isEmpty()) null else limitText.toDoubleOrNull()
        if (limitText.isNotEmpty() && (limit == null || !limit.isFinite() || limit <= 0.0)) {
            actionError = "비용 한도는 0보다 큰 숫자로 입력하거나 비워 두세요."
            return null
        }
        actionError = null
        return plan.applyTo(base, review = review, maxCostUsd = limit)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            WorkSummary(item = item, now = now, runningSince = viewModel.runningSince(item.id), modifier = Modifier.fillMaxWidth())
        }
        item(key = "actions") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (item.workState) {
                        WorkState.RUNNING, WorkState.QUEUED -> {
                            Button(
                                onClick = { viewModel.pause(item.id) },
                                modifier = Modifier.weight(1f),
                            ) { Text("멈춤") }
                            OutlinedButton(
                                onClick = { viewModel.cancel(item.id) },
                                modifier = Modifier.weight(1f),
                            ) { Text("취소") }
                        }
                        WorkState.PAUSED, WorkState.FAILED, WorkState.CANCELLED -> {
                            Button(
                                onClick = {
                                    if (item.workState == WorkState.PAUSED && editPausedModels) {
                                        editedPayload(review = false)?.let { viewModel.resume(item.id, it) }
                                    } else {
                                        actionError = null
                                        viewModel.resume(item.id)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("이어서 진행") }
                            OutlinedButton(
                                onClick = { confirmDelete = true },
                                modifier = Modifier.weight(1f),
                            ) { Text("삭제") }
                        }
                        WorkState.REVIEW -> {
                            Button(
                                onClick = {
                                    val edited = editedPayload(review = true)
                                    if (edited != null) viewModel.resume(item.id, edited)
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("이대로 시작") }
                            OutlinedButton(
                                onClick = { viewModel.cancel(item.id) },
                                modifier = Modifier.weight(1f),
                            ) { Text("취소") }
                        }
                        WorkState.DONE -> {
                            OutlinedButton(
                                onClick = { confirmDelete = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("삭제") }
                        }
                    }
                }
                if (item.workState == WorkState.PAUSED && payload != null) {
                    OutlinedButton(
                        onClick = { editPausedModels = !editPausedModels },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (editPausedModels) "모델·비용 한도 바꾸기 닫기" else "모델·비용 한도 바꾸기")
                    }
                }
                if (item.workState == WorkState.PAUSED && editPausedModels) {
                    OutlinedTextField(
                        value = planState.value.maxCost,
                        onValueChange = { planState.value = planState.value.copy(maxCost = it) },
                        label = { Text("비용 한도 (USD)") },
                        supportingText = { Text("비워 두면 한도 없이 진행합니다. 지금까지 쓴 비용도 한도에 들어갑니다.") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                actionError?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        if (payload == null) {
            item(key = "payload-error") {
                Text(
                    text = "저장된 작업 정보를 읽지 못했습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        } else {
            if (item.workState == WorkState.REVIEW) {
                item(key = "edit-title") {
                    OutlinedTextField(
                        value = planState.value.title,
                        onValueChange = { planState.value = planState.value.copy(title = it) },
                        label = { Text("작업 제목") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                itemsIndexed(
                    items = planState.value.steps,
                    key = { _, step -> "edit-step-${step.id}" },
                ) { index, step ->
                    EditableStepCard(
                        step = step,
                        canMoveUp = index > 0,
                        canMoveDown = index < planState.value.steps.lastIndex,
                        onTitle = { value -> updateStep(index) { it.copy(title = value) } },
                        onBrief = { value -> updateStep(index) { it.copy(brief = value) } },
                        onModel = { modelPickerIndex = index },
                        onMoveUp = {
                            val moved = planState.value.steps.toMutableList()
                            val value = moved.removeAt(index)
                            moved.add(index - 1, value)
                            planState.value = planState.value.copy(steps = moved)
                        },
                        onMoveDown = {
                            val moved = planState.value.steps.toMutableList()
                            val value = moved.removeAt(index)
                            moved.add(index + 1, value)
                            planState.value = planState.value.copy(steps = moved)
                        },
                        onDelete = {
                            planState.value = planState.value.copy(
                                steps = planState.value.steps.filterIndexed { i, _ -> i != index },
                            )
                        },
                    )
                }
                item(key = "add-step") {
                    OutlinedButton(
                        onClick = {
                            val plan = planState.value
                            planState.value = plan.copy(
                                steps = plan.steps + EditableStep(
                                    id = plan.nextId,
                                    title = "",
                                    brief = "",
                                    model = null,
                                ),
                                nextId = plan.nextId + 1,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.size(6.dp))
                        Text("단계 추가")
                    }
                }
                item(key = "cost-limit") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedTextField(
                            value = planState.value.maxCost,
                            onValueChange = { planState.value = planState.value.copy(maxCost = it) },
                            label = { Text("비용 한도 (USD)") },
                            supportingText = { Text("비워 두면 한도 없이 진행합니다.") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "제목이 빈 단계는 시작할 때 제외됩니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (payload.steps.isNotEmpty()) {
                item(key = "steps-heading") {
                    SectionHeading("단계")
                }
                itemsIndexed(
                    items = payload.steps,
                    key = { index, _ -> "step-${item.id}-$index" },
                ) { index, original ->
                    val step = if (item.workState == WorkState.PAUSED && editPausedModels) {
                        planState.value.steps.getOrNull(index)?.let { edited ->
                            original.copy(model = edited.model)
                        } ?: original
                    } else {
                        original
                    }
                    StepCard(
                        itemId = item.id,
                        index = index,
                        step = step,
                        onChangeModel = if (
                            item.workState == WorkState.PAUSED &&
                            editPausedModels &&
                            step.state != StepState.DONE
                        ) {
                            { modelPickerIndex = index }
                        } else {
                            null
                        },
                    )
                }
            }

            if (item.kind == CodeHandler.KIND && item.workState == WorkState.DONE) {
                item(key = "code-review") {
                    Button(onClick = { onOpenReview(item.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text("바뀐 코드 확인하고 커밋하기")
                    }
                }
            }
            if (item.kind == TaskHandler.KIND && !item.workState.isFinished) {
                item(key = "instruct") {
                    var note by rememberSaveable(item.id) { mutableStateOf("") }
                    Column {
                        payload.notes.forEach { Text("덧붙인 지시: $it", style = MaterialTheme.typography.bodySmall) }
                        OutlinedTextField(
                            value = note,
                            onValueChange = { note = it },
                            label = { Text("작업 도중에 지시 덧붙이기") },
                            supportingText = { Text("지금 단계가 끝난 다음 단계부터 따릅니다.") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(
                            enabled = note.isNotBlank(),
                            onClick = {
                                viewModel.instruct(item.id, note) { note = "" }
                            },
                        ) { Text("지시 보내기") }
                    }
                }
            }
            if (payload.findings.isNotEmpty()) {
                item(key = "findings") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionHeading("확인 결과")
                        payload.findings.forEach { finding ->
                            Text(
                                text = "• $finding",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            if (payload.result.isNotBlank()) {
                item(key = "result-heading") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SectionHeading("작업 결과", Modifier.weight(1f))
                        TextButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(payload.result))
                                onShowMessage("결과를 복사했습니다.")
                            },
                        ) {
                            Icon(
                                Icons.Filled.ContentCopy,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(4.dp))
                            Text("복사")
                        }
                    }
                }
                item(key = "result") {
                    SelectionContainer { MarkdownText(payload.result) }
                }
            }
            if (payload.files.isNotEmpty()) {
                item(key = "files-heading") { SectionHeading("만든 파일") }
                items(files, key = { "file-${it.id}" }) { file ->
                    LibraryFileRow(
                        item = file,
                        onOpen = { viewModel.openFile(file) },
                        onShare = { viewModel.shareFile(file) },
                    )
                }
            }
        }

        item(key = "library") {
            OutlinedButton(
                onClick = onOpenLibrary,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("파일 보관함 열기") }
        }
        item.conversationId?.let { conversationId ->
            item(key = "conversation") {
                OutlinedButton(
                    onClick = { onOpenConversation(conversationId) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("대화 열기") }
            }
        }
        if (item.log.isNotBlank()) {
            item(key = "log-heading") {
                TextButton(
                    onClick = { logExpanded = !logExpanded },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (logExpanded) "작업 기록 접기" else "작업 기록 보기")
                    Icon(
                        if (logExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                    )
                }
            }
            if (logExpanded) {
                item(key = "log") {
                    SelectionContainer {
                        Text(
                            text = item.log,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 200,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        item(key = "bottom-space") { HorizontalDivider() }
    }

    val pickerStep = modelPickerIndex?.let(planState.value.steps::getOrNull)
    if (modelPickerIndex != null && pickerStep != null) {
        ModelPickerSheet(
            title = "이 단계의 모델",
            selected = pickerStep.model,
            defaultLabel = "작업 기본 모델",
            onDismiss = { modelPickerIndex = null },
            onSelect = { model ->
                updateStep(modelPickerIndex!!) { it.copy(model = model) }
                modelPickerIndex = null
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("작업을 삭제할까요?") },
            text = { Text("작업 기록만 사라지며 파일 보관함의 파일은 그대로 남습니다.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        viewModel.delete(item.id)
                    },
                ) { Text("삭제") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("닫기") }
            },
        )
    }
}

@Composable
private fun EditableStepCard(
    step: EditableStep,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onTitle: (String) -> Unit,
    onBrief: (String) -> Unit,
    onModel: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = step.title,
                onValueChange = onTitle,
                label = { Text("단계 제목") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = step.brief,
                onValueChange = onBrief,
                label = { Text("단계 설명") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = onModel,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "모델: ${step.model?.let(ServerPresets::display) ?: "작업 기본 모델"}",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                IconButton(onClick = onMoveUp, enabled = canMoveUp) {
                    Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "위로 이동")
                }
                IconButton(onClick = onMoveDown, enabled = canMoveDown) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "아래로 이동")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "단계 삭제")
                }
            }
        }
    }
}

@Composable
private fun StepCard(
    itemId: Long,
    index: Int,
    step: WorkStep,
    onChangeModel: (() -> Unit)?,
) {
    var expanded by rememberSaveable(itemId, index) { mutableStateOf(false) }
    val stateDescription = when (step.state) {
        StepState.PENDING -> "대기 중"
        StepState.RUNNING -> "진행 중"
        StepState.DONE -> "완료"
        StepState.FAILED -> "실패"
    }
    val stateColor = when (step.state) {
        StepState.FAILED -> MaterialTheme.colorScheme.error
        StepState.DONE -> MaterialTheme.colorScheme.primary
        StepState.RUNNING -> MaterialTheme.colorScheme.tertiary
        StepState.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = when (step.state) {
                        StepState.PENDING -> Icons.Filled.RadioButtonUnchecked
                        StepState.RUNNING -> Icons.Filled.PlayCircle
                        StepState.DONE -> Icons.Filled.CheckCircle
                        StepState.FAILED -> Icons.Filled.Error
                    },
                    contentDescription = stateDescription,
                    tint = stateColor,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.size(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    step.role?.takeIf { it.isNotBlank() }?.let { role ->
                        Text(
                            text = role,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = step.model?.let(ServerPresets::display) ?: "작업 기본 모델",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (step.brief.isNotBlank()) {
                Text(
                    text = step.brief,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            step.note?.takeIf { it.isNotBlank() }?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            onChangeModel?.let { changeModel ->
                OutlinedButton(
                    onClick = changeModel,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("모델 바꾸기") }
            }
            if (step.result.isNotBlank()) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "결과 접기" else "결과 보기")
                    Icon(
                        if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                    )
                }
                if (expanded) {
                    SelectionContainer { MarkdownText(step.result) }
                }
            }
        }
    }
}

@Composable
private fun LibraryFileRow(
    item: LibraryItem,
    onOpen: () -> Unit,
    onShare: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = formatSize(item.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(onClick = onOpen) { Text("열기") }
            TextButton(onClick = onShare) { Text("공유") }
        }
    }
}

@Composable
private fun SectionHeading(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun formatDuration(milliseconds: Long): String {
    val seconds = (milliseconds / 1_000L).coerceAtLeast(0L)
    val hours = seconds / 3_600L
    val minutes = seconds % 3_600L / 60L
    val remainder = seconds % 60L
    return if (hours > 0) {
        "${hours}시간 ${minutes}분 ${remainder}초"
    } else {
        "${minutes}분 ${remainder}초"
    }
}

private fun formatRemaining(milliseconds: Long): String {
    val minutes = ceil(milliseconds.coerceAtLeast(0L) / 60_000.0).toLong().coerceAtLeast(1L)
    val hours = minutes / 60L
    val remainder = minutes % 60L
    return when {
        hours == 0L -> "약 ${minutes}분 남음"
        remainder == 0L -> "약 ${hours}시간 남음"
        else -> "약 ${hours}시간 ${remainder}분 남음"
    }
}

private fun formatSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    return when {
        safe < 1_024L -> "${safe}바이트"
        safe < 1_048_576L -> String.format(Locale.KOREA, "%.1f KB", safe / 1_024.0)
        safe < 1_073_741_824L -> String.format(Locale.KOREA, "%.1f MB", safe / 1_048_576.0)
        else -> String.format(Locale.KOREA, "%.1f GB", safe / 1_073_741_824.0)
    }
}
