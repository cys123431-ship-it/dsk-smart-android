package com.dskapp.ui.image

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.image.decodeBitmap
import com.dskapp.data.ai.Capability
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.media.ImageSpec
import com.dskapp.data.media.ImageStyle
import com.dskapp.data.work.WorkItem
import com.dskapp.data.work.WorkState
import com.dskapp.ui.components.ModelPickerSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ImageStudioScreen(
    viewModel: ImageStudioViewModel,
    onOpenWork: (Long) -> Unit,
    onOpenLibrary: () -> Unit,
    onBack: () -> Unit,
    startWith: Long? = null,
    conversationId: Long? = null,
) {
    val images by viewModel.images.collectAsStateWithLifecycle()
    val activeJob by viewModel.job.collectAsStateWithLifecycle()
    val resultPictures by viewModel.pictures.collectAsStateWithLifecycle()
    val working by viewModel.working.collectAsStateWithLifecycle()
    val operationMessage by viewModel.message.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var selectedId by rememberSaveable { mutableLongStateOf(startWith ?: -1L) }
    var selected by remember { mutableStateOf<LibraryItem?>(null) }
    var fullPicture by remember { mutableStateOf<LibraryItem?>(null) }
    var pickerTarget by rememberSaveable { mutableStateOf("") }
    var maskSource by remember { mutableStateOf<LibraryItem?>(null) }
    var maskPathForWish by rememberSaveable { mutableStateOf<String?>(null) }
    var maskWish by rememberSaveable { mutableStateOf("") }
    var backgroundDialog by rememberSaveable { mutableStateOf(false) }
    var backgroundWish by rememberSaveable { mutableStateOf("") }
    var freeDialog by rememberSaveable { mutableStateOf(false) }
    var freeWish by rememberSaveable { mutableStateOf("") }
    var upscaleDialog by rememberSaveable { mutableStateOf(false) }
    var comparePair by remember { mutableStateOf<Pair<LibraryItem, LibraryItem>?>(null) }

    var wish by rememberSaveable { mutableStateOf("") }
    var styleName by rememberSaveable { mutableStateOf(ImageStyle.AUTO.name) }
    val style = ImageStyle.entries.firstOrNull { it.name == styleName } ?: ImageStyle.AUTO
    var ratioChoice by rememberSaveable { mutableStateOf("자동") }
    var customSize by rememberSaveable { mutableStateOf("") }
    var qualityName by rememberSaveable { mutableStateOf("자동") }
    var count by rememberSaveable { mutableIntStateOf(1) }
    var transparent by rememberSaveable { mutableStateOf(false) }
    var improve by rememberSaveable { mutableStateOf(true) }
    var refinedPrompt by rememberSaveable { mutableStateOf<String?>(null) }
    var previewDraft by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedModel by rememberSaveable { mutableStateOf<String?>(null) }
    var compareModels by rememberSaveable { mutableStateOf(false) }
    var comparedModels by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var modelPicker by rememberSaveable { mutableStateOf(false) }
    var references by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }

    var outpaintDirection by rememberSaveable { mutableStateOf(OutpaintDirection.RIGHT.name) }
    var outpaintPercent by rememberSaveable { mutableIntStateOf(50) }
    var cropEnabled by rememberSaveable { mutableStateOf(false) }
    var cropRatioName by rememberSaveable { mutableStateOf("1:1") }
    var crop by rememberSaveable(
        stateSaver = listSaver(save = { listOf(it.left, it.top, it.right, it.bottom) }, restore = { EditorCrop(it[0], it[1], it[2], it[3]) })
    ) { mutableStateOf(EditorCrop(0f, 0f, 1f, 1f)) }
    var rotation by rememberSaveable { mutableIntStateOf(0) }
    var flipHorizontal by rememberSaveable { mutableStateOf(false) }
    var brightness by rememberSaveable { mutableFloatStateOf(0f) }
    var contrast by rememberSaveable { mutableFloatStateOf(1f) }
    var saturation by rememberSaveable { mutableFloatStateOf(1f) }

    fun selectPicture(item: LibraryItem?) {
        selected = item
        selectedId = item?.id ?: -1L
        comparePair = null
        crop = EditorCrop(0f, 0f, 1f, 1f)
        cropEnabled = false
        rotation = 0
        flipHorizontal = false
        brightness = 0f
        contrast = 1f
        saturation = 1f
    }

    fun startEdit(source: LibraryItem, text: String, useTransparency: Boolean = false, mask: String? = null) {
        viewModel.start(
            ImageSpec(
                wish = text,
                style = ImageStyle.AUTO,
                count = 1,
                models = listOfNotNull(viewModel.media.modelFor(Capability.IMAGE_EDIT)),
                transparent = useTransparency,
                improve = true,
                references = listOf(source.id),
                mask = mask,
            ),
            conversationId,
        )
    }

    LaunchedEffect(selectedId, images) {
        if (selectedId <= 0L) {
            selected = null
        } else {
            val found = images.firstOrNull { it.id == selectedId }
            if (found != null) selected = found
            else if (selected?.id != selectedId) viewModel.loadItem(selectedId) { selected = it }
        }
    }

    LaunchedEffect(startWith) {
        if (startWith != null) {
            tab = 1
            selectedId = startWith
        }
    }

    LaunchedEffect(operationMessage) {
        operationMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    LaunchedEffect(compareModels, references) {
        if (compareModels) {
            val capability = if (references.isEmpty()) Capability.IMAGE_GEN else Capability.IMAGE_EDIT
            if (comparedModels.isEmpty()) {
                comparedModels = listOfNotNull(viewModel.media.modelFor(capability)).take(3)
            }
        }
    }

    val phoneReferencePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && references.size < 4) {
            viewModel.importImage(uri) { item ->
                if (item.id !in references && references.size < 4) references = references + item.id
            }
        }
    }
    val phoneEditPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { viewModel.importImage(it) { item -> selectPicture(item) } }
    }

    val currentMaskSource = maskSource
    if (currentMaskSource != null) {
        MaskEditor(
            item = currentMaskSource,
            onDone = { path ->
                maskSource = null
                maskWish = ""
                maskPathForWish = path
            },
            onCancel = { maskSource = null },
        )
        return
    }

    val capability = if (references.isEmpty()) Capability.IMAGE_GEN else Capability.IMAGE_EDIT
    val availableModels = viewModel.media.models(capability)
    val effectiveModel = selectedModel?.takeIf { key -> availableModels.any { it.first == key } }
        ?: viewModel.media.modelFor(capability)
    val modelCount = if (compareModels) comparedModels.size else if (effectiveModel == null) 0 else 1
    val parsedSize = parseImageSize(customSize)
    val sizeIsValid = ratioChoice != "직접" || parsedSize != null
    val size = when (ratioChoice) {
        "정사각 1024x1024" -> "1024x1024"
        "가로 1536x1024" -> "1536x1024"
        "세로 1024x1536" -> "1024x1536"
        "직접" -> parsedSize?.let { "${it.first}x${it.second}" }
        else -> null
    }
    val quality = when (qualityName) {
        "빠르게" -> "low"
        "보통" -> "medium"
        "높게" -> "high"
        else -> null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("그림 작업실") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenLibrary) {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = "보관함")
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "tabs") {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("만들기") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("고치기") })
                }
            }

            activeJob?.let { item ->
                item(key = "active-job") {
                    WorkProgressCard(
                        item = item,
                        onOpen = { onOpenWork(item.id) },
                        onCancel = viewModel::cancelWork,
                        onResume = viewModel::resumeWork,
                    )
                }
            }

            if (resultPictures.isNotEmpty()) {
                item(key = "result-title") {
                    Text("만든 그림", style = MaterialTheme.typography.titleMedium)
                }
                item(key = "picture-grid") {
                    PictureGrid(pictures = resultPictures, onOpen = { fullPicture = it })
                }
            }

            if (tab == 0) {
                item(key = "wish") {
                    OutlinedTextField(
                        value = wish,
                        onValueChange = {
                            wish = it
                            refinedPrompt = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("어떤 그림을 만들까요?") },
                        minLines = 3,
                        maxLines = 6,
                    )
                }
                item(key = "styles") {
                    OptionGroup(title = "스타일") {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ImageStyle.entries.forEach { option ->
                                FilterChip(
                                    selected = style == option,
                                    onClick = {
                                        styleName = option.name
                                        refinedPrompt = null
                                    },
                                    label = { Text(option.label) },
                                )
                            }
                        }
                    }
                }
                item(key = "ratios") {
                    OptionGroup(title = "그림 크기") {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("자동", "정사각 1024x1024", "가로 1536x1024", "세로 1024x1536", "직접").forEach { option ->
                                FilterChip(selected = ratioChoice == option, onClick = { ratioChoice = option }, label = { Text(option) })
                            }
                        }
                        if (ratioChoice == "직접") {
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                value = customSize,
                                onValueChange = { customSize = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("가로x세로") },
                                placeholder = { Text("1024x1024") },
                                isError = !sizeIsValid,
                                singleLine = true,
                            )
                            Text(
                                text = if (sizeIsValid) "가로와 세로는 256에서 4096 사이로 적어 주세요."
                                else "256에서 4096 사이의 크기를 1024x768처럼 적어 주세요.",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (sizeIsValid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
                item(key = "quality-count") {
                    OptionGroup(title = "품질과 장수") {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("자동", "빠르게", "보통", "높게").forEach { option ->
                                FilterChip(selected = qualityName == option, onClick = { qualityName = option }, label = { Text(option) })
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("그림 수", modifier = Modifier.weight(1f))
                            IconButton(onClick = { count-- }, enabled = count > 1) {
                                Icon(Icons.Filled.Remove, contentDescription = "한 장 줄이기")
                            }
                            Text("${count}장", style = MaterialTheme.typography.titleMedium)
                            IconButton(onClick = { count++ }, enabled = count < 4) {
                                Icon(Icons.Filled.Add, contentDescription = "한 장 늘리기")
                            }
                        }
                    }
                }
                item(key = "switches") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("투명 배경")
                                    Explanation("배경 없는 그림이 필요할 때 켜세요.")
                                }
                                Switch(checked = transparent, onCheckedChange = { transparent = it })
                            }
                            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("지시문 자동으로 다듬기")
                                    Explanation("원하는 내용은 그대로 두고 표현을 구체화합니다.")
                                }
                                Switch(
                                    checked = improve,
                                    onCheckedChange = {
                                        improve = it
                                        if (!it) refinedPrompt = null
                                    },
                                )
                            }
                            if (improve) {
                                    TextButton(
                                    onClick = { viewModel.improvePrompt(wish.trim(), style, references.isNotEmpty()) { previewDraft = it } },
                                    enabled = wish.isNotBlank() && !working,
                                ) { Text("미리 보기") }
                            }
                            refinedPrompt?.let {
                                Explanation("다듬은 지시문을 사용합니다. 추가 수정과 스타일 지정은 다시 넣지 않습니다.")
                            }
                        }
                    }
                }
                item(key = "models") {
                    OptionGroup(title = "그릴 모델") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = comparedModels.takeIf { compareModels }?.joinToString(", ")
                                    ?: effectiveModel
                                    ?: "모델 없음",
                                modifier = Modifier.weight(1f),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextButton(onClick = { modelPicker = true }) { Text("바꾸기") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("여러 모델로 비교")
                                Explanation("같은 내용을 최대 3개 모델로 그립니다.")
                            }
                            Switch(checked = compareModels, onCheckedChange = { compareModels = it })
                        }
                        if (compareModels) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                availableModels.forEach { (key, _) ->
                                    val checked = key in comparedModels
                                    FilterChip(
                                        selected = checked,
                                        onClick = {
                                            comparedModels = if (checked) comparedModels - key
                                            else if (comparedModels.size < 3) comparedModels + key
                                            else comparedModels
                                        },
                                        enabled = checked || comparedModels.size < 3,
                                        label = { Text(key, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    )
                                }
                            }
                        }
                        if (modelCount == 0) {
                            Explanation("등록한 서버에서 그림을 다루는 모델을 찾지 못했습니다. 설정 > 모델에서 모델을 정하거나 다른 서버를 추가해 주세요.")
                        }
                        Explanation("비용은 서버가 알려 주면 통계에 기록됩니다")
                        Explanation("그림 ${count}장 × 모델 ${modelCount}개로 모두 ${count * modelCount}장을 만듭니다.")
                    }
                }
                item(key = "references") {
                    OptionGroup(title = "참고 그림") {
                        Explanation("그림의 분위기나 내용을 참고합니다. 최대 4장까지 고를 수 있으며, 참고 그림이 있으면 그림 고치기 모델을 사용합니다.")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { pickerTarget = "references" }, enabled = references.size < 4) {
                                Text("보관함에서 고르기")
                            }
                            OutlinedButton(
                                onClick = { phoneReferencePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                enabled = references.size < 4,
                            ) { Text("휴드폰에서 고르기") }
                        }
                        references.forEach { id ->
                            val item = images.firstOrNull { it.id == id }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    item?.name ?: "그림 $id",
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                IconButton(onClick = { references = references - id }, modifier = Modifier.size(40.dp)) {
                                    Icon(Icons.Filled.Close, contentDescription = "참고 그림 빼기")
                                }
                            }
                        }
                    }
                }
                item(key = "generate") {
                    Button(
                        onClick = {
                            val useRefined = improve && refinedPrompt != null
                            viewModel.start(
                                ImageSpec(
                                    wish = if (useRefined) refinedPrompt.orEmpty() else wish.trim(),
                                    style = if (useRefined) ImageStyle.AUTO else style,
                                    size = size,
                                    quality = quality,
                                    count = count,
                                    models = if (compareModels) comparedModels else listOfNotNull(selectedModel),
                                    transparent = transparent,
                                    improve = improve && !useRefined,
                                    references = references,
                                ),
                                conversationId,
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !working && wish.isNotBlank() && sizeIsValid && modelCount > 0,
                    ) { Text(if (working) "준비하고 있습니다" else "그림 만들기") }
                }
            } else {
                item(key = "edit-source") {
                    OptionGroup(title = "고칠 그림") {
                        selected?.let { source ->
                            LibraryImage(
                                item = source,
                                maxDimension = 2_048,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                                contentScale = ContentScale.Fit,
                            )
                            Text(source.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        } ?: Explanation("보관함이나 휴드폰에서 그림을 골라 주세요.")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { pickerTarget = "editor" }) { Text("보관함에서 고르기") }
                            OutlinedButton(
                                onClick = { phoneEditPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                            ) { Text("휴드폰에서 고르기") }
                        }
                        if (images.isNotEmpty()) {
                            Text("최근 그림", style = MaterialTheme.typography.labelLarge)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(images.take(30), key = { it.id }) { item ->
                                    Card(onClick = { selectPicture(item) }, modifier = Modifier.width(112.dp)) {
                                        LibraryImage(item = item, maxDimension = 384, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                                        Text(
                                            item.name,
                                            modifier = Modifier.padding(6.dp),
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                selected?.let { source ->
                    item(key = "edit-bitmap") {
                        val bitmap = rememberLibraryBitmap(source, 2_048)
                        val turned = remember(bitmap, rotation, flipHorizontal) { bitmap?.let { turnedBitmap(it, rotation, flipHorizontal) } }
                        turned?.let {
                            LocalEditPreview(
                                bitmap = it,
                                cropEnabled = cropEnabled,
                                crop = crop,
                                ratioName = cropRatioName,
                                onCrop = { crop = it },
                                onRatio = { name, ratio ->
                                    cropRatioName = name
                                    crop = cropForRatio(it.width, it.height, ratio)
                                },
                                brightness = brightness,
                                contrast = contrast,
                                saturation = saturation,
                            )
                        }
                    }
                    item(key = "quick-edits") {
                        OptionGroup(title = "빠르게 고치기") {
                            Explanation("원본은 지우지 않습니다. 마스크와 투명 영역이 필요한 작업은 그림 고치기 모델이 처리합니다.")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(onClick = { maskSource = source }) { Text("부분 고치기") }
                                OutlinedButton(
                                    onClick = {
                                        startEdit(source, "Remove the background completely, keep the main subject unchanged", true)
                                    }
                                ) { Text("배경 지우기") }
                                OutlinedButton(onClick = { backgroundWish = ""; backgroundDialog = true }) { Text("배경 바꾸기") }
                                OutlinedButton(onClick = { upscaleDialog = true }) { Text("고화질로") }
                                OutlinedButton(onClick = { freeWish = ""; freeDialog = true }) { Text("자유롭게 고치기") }
                            }
                            Explanation("바깥으로 넓히기")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutpaintDirection.entries.forEach { direction ->
                                    FilterChip(
                                        selected = outpaintDirection == direction.name,
                                        onClick = { outpaintDirection = direction.name },
                                        label = { Text(direction.label) },
                                    )
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(25, 50, 100).forEach { percent ->
                                    FilterChip(
                                        selected = outpaintPercent == percent,
                                        onClick = { outpaintPercent = percent },
                                        label = { Text("$percent%") },
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = {
                                    viewModel.outpaint(
                                        source,
                                        OutpaintDirection.valueOf(outpaintDirection),
                                        outpaintPercent,
                                        conversationId,
                                    )
                                },
                                enabled = !working,
                            ) { Text("투명하게 넓힌 뒤 자연스럽게 채우기") }
                        }
                    }
                    item(key = "local-tools") {
                        OptionGroup(title = "휴드폰에서 바로 편집") {
                            Explanation("서버를 사용하지 않으며 저장할 때 새 그림이 생깁니다.")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = cropEnabled,
                                    onClick = {
                                        cropEnabled = !cropEnabled
                                        if (cropEnabled) {
                                            crop = EditorCrop(0f, 0f, 1f, 1f)
                                            cropRatioName = "자유"
                                        }
                                    },
                                    label = { Text("자르기") },
                                )
                                OutlinedButton(onClick = {
                                    rotation = (rotation + 1) % 4
                                    crop = EditorCrop(0f, 0f, 1f, 1f)
                                    cropRatioName = "자유"
                                }) { Text("90° 돌리기") }
                                FilterChip(selected = flipHorizontal, onClick = { flipHorizontal = !flipHorizontal }, label = { Text("좌우 뒤집기") })
                            }
                            AdjustmentSlider("밝기", brightness, -100f..100f, { brightness = it }, "${brightness.roundToInt()}")
                            AdjustmentSlider("대비", contrast, 0.5f..1.5f, { contrast = it }, "${(contrast * 100).roundToInt()}%")
                            AdjustmentSlider("채도", saturation, 0f..2f, { saturation = it }, "${(saturation * 100).roundToInt()}%")
                            Button(
                                onClick = {
                                    viewModel.editLocally(
                                        source = source,
                                        crop = crop.takeIf { cropEnabled },
                                        rotation = rotation,
                                        flipHorizontal = flipHorizontal,
                                        brightness = brightness,
                                        contrast = contrast,
                                        saturation = saturation,
                                        onSaved = { saved -> comparePair = source to saved },
                                    )
                                },
                                enabled = !working,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("새 그림으로 저장") }
                        }
                    }
                    comparePair?.let { pair ->
                        if (pair.first.id == source.id) {
                            item(key = "before-after-${pair.second.id}") {
                                BeforeAfterCard(pair.first, pair.second)
                            }
                        }
                    }
                }
            }
        }
    }

    fullPicture?.let { item ->
        FullPictureDialog(
            item = item,
            viewModel = viewModel,
            onDismiss = { fullPicture = null },
            onEdit = {
                fullPicture = null
                selectPicture(item)
                tab = 1
            },
            onSimilar = {
                fullPicture = null
                viewModel.start(
                    ImageSpec(
                        wish = item.prompt?.takeIf { it.isNotBlank() }
                            ?: "Create a similar picture with the same subject, composition and mood",
                        style = ImageStyle.AUTO,
                        count = 1,
                        models = listOfNotNull(viewModel.media.modelFor(Capability.IMAGE_EDIT)),
                        improve = true,
                        references = listOf(item.id),
                    ),
                    conversationId,
                )
            },
        )
    }

    if (pickerTarget.isNotEmpty()) {
        LibraryPickerDialog(
            images = images,
            onDismiss = { pickerTarget = "" },
            onPick = { item ->
                if (pickerTarget == "references") {
                    if (item.id !in references && references.size < 4) references = references + item.id
                } else {
                    selectPicture(item)
                }
                pickerTarget = ""
            },
        )
    }

    previewDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { previewDraft = null },
            title = { Text("다듬은 지시문") },
            text = {
                Column {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { previewDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 5,
                        maxLines = 10,
                    )
                    Explanation("내용을 고쳐서 사용할 수도 있습니다.")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        refinedPrompt = draft.trim()
                        previewDraft = null
                    },
                    enabled = draft.isNotBlank(),
                ) { Text("이 지시문 사용") }
            },
            dismissButton = { TextButton(onClick = { previewDraft = null }) { Text("취소") } },
        )
    }

    if (modelPicker) {
        ModelPickerSheet(
            title = "그림 모델",
            selected = selectedModel,
            onSelect = {
                selectedModel = it
                modelPicker = false
            },
            onDismiss = { modelPicker = false },
            defaultLabel = "설정의 기본 모델",
            showAuto = true,
            needs = capability,
        )
    }

    maskPathForWish?.let { path ->
        AlertDialog(
            onDismissRequest = { maskPathForWish = null },
            title = { Text("칠한 부분을 어떻게 고칠까요?") },
            text = {
                OutlinedTextField(
                    value = maskWish,
                    onValueChange = { maskWish = it },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 6,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        selected?.let {
                            startEdit(it, "Change only the transparent masked area as follows: ${maskWish.trim()}. Keep everything else unchanged.", mask = path)
                        }
                        maskPathForWish = null
                    },
                    enabled = maskWish.isNotBlank(),
                ) { Text("부분 고치기 시작") }
            },
            dismissButton = { TextButton(onClick = { maskPathForWish = null }) { Text("취소") } },
        )
    }

    if (backgroundDialog) {
        AlertDialog(
            onDismissRequest = { backgroundDialog = false },
            title = { Text("새 배경") },
            text = {
                OutlinedTextField(
                    value = backgroundWish,
                    onValueChange = { backgroundWish = it },
                    label = { Text("어떤 배경으로 바꿀까요?") },
                    minLines = 2,
                    maxLines = 5,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        selected?.let { startEdit(it, "Replace the background with ${backgroundWish.trim()}. Keep the main subject unchanged.") }
                        backgroundDialog = false
                    },
                    enabled = backgroundWish.isNotBlank(),
                ) { Text("배경 바꾸기") }
            },
            dismissButton = { TextButton(onClick = { backgroundDialog = false }) { Text("취소") } },
        )
    }

    if (freeDialog) {
        AlertDialog(
            onDismissRequest = { freeDialog = false },
            title = { Text("자유롭게 고치기") },
            text = {
                OutlinedTextField(
                    value = freeWish,
                    onValueChange = { freeWish = it },
                    label = { Text("바꾸고 싶은 내용") },
                    minLines = 3,
                    maxLines = 6,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        selected?.let { startEdit(it, freeWish.trim()) }
                        freeDialog = false
                    },
                    enabled = freeWish.isNotBlank(),
                ) { Text("고치기 시작") }
            },
            dismissButton = { TextButton(onClick = { freeDialog = false }) { Text("취소") } },
        )
    }

    if (upscaleDialog) {
        AlertDialog(
            onDismissRequest = { upscaleDialog = false },
            title = { Text("고화질로 만들기") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("휴드폰에서 두 배로 키우거나 그림 고치기 모델에 맡길 수 있습니다.")
                    Button(
                        onClick = {
                            selected?.let { source ->
                                viewModel.upscaleLocally(source) { saved -> comparePair = source to saved }
                            }
                            upscaleDialog = false
                        },
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("휴드폰에서 묵료로 두 배로") }
                    OutlinedButton(
                        onClick = {
                            selected?.let { startEdit(it, "Sharpen fine details and make the picture clearer while preserving its content and composition") }
                            upscaleDialog = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("AI로 선명하게") }
                }
            },
            confirmButton = { TextButton(onClick = { upscaleDialog = false }) { Text("취소") } },
        )
    }
}

@Composable
private fun OptionGroup(title: String, content: @Composable () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

@Composable
private fun Explanation(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun WorkProgressCard(item: WorkItem, onOpen: () -> Unit, onCancel: () -> Unit, onResume: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.title, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(item.workState.label, color = MaterialTheme.colorScheme.primary)
            }
            if (item.workState == WorkState.RUNNING || item.workState == WorkState.QUEUED) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                ElapsedStatus(item)
                Row {
                    TextButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("멈추기") }
                    TextButton(onClick = onOpen, modifier = Modifier.weight(1f)) { Text("작업 보기") }
                }
            } else if (item.workState == WorkState.PAUSED || item.workState == WorkState.FAILED || item.workState == WorkState.CANCELLED) {
                Text(item.error ?: item.status ?: "그림 작업을 계속하지 못했습니다.", color = MaterialTheme.colorScheme.error)
                Row {
                    TextButton(onClick = onResume, modifier = Modifier.weight(1f)) { Text("다시 시도") }
                    TextButton(onClick = onOpen, modifier = Modifier.weight(1f)) { Text("작업 보기") }
                }
            } else if (item.workState == WorkState.DONE) {
                Explanation(item.status ?: "그림이 준비되었습니다.")
                TextButton(onClick = onOpen) { Text("작업 보기") }
            } else {
                Explanation(item.status ?: "다음 단계를 확인해 주세요.")
                TextButton(onClick = onOpen) { Text("작업 보기") }
            }
        }
    }
}

@Composable
private fun ElapsedStatus(item: WorkItem) {
    var seconds by remember(item.id, item.workState) { mutableLongStateOf(item.workedMs / 1_000) }
    LaunchedEffect(item.id, item.workState) {
        while (isActive && item.workState == WorkState.RUNNING) {
            delay(1_000)
            seconds++
        }
    }
    val elapsed = if (seconds >= 60) "${seconds / 60}분 ${seconds % 60}초" else "${seconds}초"
    Explanation("${item.status ?: "그리고 있습니다"} · $elapsed")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PictureGrid(pictures: List<LibraryItem>, onOpen: (LibraryItem) -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val cardWidth = (maxWidth - 8.dp) / 2
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pictures.forEach { item -> PictureCard(item, cardWidth, onOpen) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PictureCard(item: LibraryItem, width: androidx.compose.ui.unit.Dp, onOpen: (LibraryItem) -> Unit) {
    Card(modifier = Modifier.width(width).combinedClickable(onClick = { onOpen(item) }, onLongClick = { onOpen(item) })) {
        LibraryImage(item = item, maxDimension = 768, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
        Column(modifier = Modifier.padding(8.dp)) {
            Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(
                item.model ?: "기본 모델",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FullPictureDialog(
    item: LibraryItem,
    viewModel: ImageStudioViewModel,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onSimilar: () -> Unit,
) {
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(item.mime)) { uri ->
        uri?.let { viewModel.saveTo(item, it) }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, contentDescription = "닫기") }
                    },
                )
            }
        ) { padding ->
            Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                var zoom by remember(item.id) { mutableFloatStateOf(1f) }
                var pan by remember(item.id) { mutableStateOf(Offset.Zero) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clipToBounds()
                        .pointerInput(item.id) {
                            detectTransformGestures { _, change, amount, _ ->
                                zoom = (zoom * amount).coerceIn(1f, 6f)
                                pan = if (zoom > 1f) pan + change else Offset.Zero
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    LibraryImage(
                        item = item,
                        maxDimension = 2_048,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                            translationX = pan.x
                            translationY = pan.y
                        },
                        contentScale = ContentScale.Fit,
                    )
                }
                Text(
                    item.model ?: "기본 모델",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Button(onClick = { saveLauncher.launch(item.name) }) { Text("저장") }
                    OutlinedButton(onClick = { viewModel.share(item) }) { Text("공유") }
                    OutlinedButton(onClick = onEdit) { Text("이 그림 고치기") }
                    OutlinedButton(onClick = onSimilar) { Text("비슷하게 다시") }
                }
            }
        }
    }
}

@Composable
private fun LibraryPickerDialog(images: List<LibraryItem>, onPick: (LibraryItem) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("보관함의 그림") },
        text = {
            if (images.isEmpty()) {
                Explanation("아직 보관함에 그림이 없습니다. 그림을 만들거나 휴드폰에서 가져와 주세요.")
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(images, key = { it.id }) { item ->
                        Card(onClick = { onPick(item) }, modifier = Modifier.fillMaxWidth()) {
                            Row(modifier = Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                LibraryImage(item = item, maxDimension = 256, modifier = Modifier.size(72.dp))
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        item.model ?: item.source,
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
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("닫기") } },
    )
}

@Composable
private fun rememberLibraryBitmap(item: LibraryItem, maxDimension: Int): Bitmap? {
    var failed by remember(item.id) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(initialValue = null, item.id, item.sizeBytes, maxDimension) {
        value = withContext(Dispatchers.IO) {
            try {
                decodeBitmap(File(item.path), maxDimension)
            } catch (error: Exception) {
                failed = true
                null
            }
        }
    }
    return bitmap.also {
        if (failed) {
            // The surrounding Box reports a missing image rather than decoding on the UI thread.
        }
    }
}

@Composable
private fun LibraryImage(
    item: LibraryItem,
    maxDimension: Int,
    modifier: Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    var failed by remember(item.id) { mutableStateOf(false) }
    val bitmap by produceState<Bitmap?>(initialValue = null, item.id, item.sizeBytes, maxDimension) {
        value = withContext(Dispatchers.IO) {
            try {
                decodeBitmap(File(item.path), maxDimension)
            } catch (error: Exception) {
                failed = true
                null
            }
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        bitmap?.let {
            Image(bitmap = it.asImageBitmap(), contentDescription = item.name, modifier = Modifier.fillMaxSize(), contentScale = contentScale)
        } ?: if (failed) {
            Text("그림을 읽지 못했습니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            CircularProgressIndicator()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalEditPreview(
    bitmap: Bitmap,
    cropEnabled: Boolean,
    crop: EditorCrop,
    ratioName: String,
    onCrop: (EditorCrop) -> Unit,
    onRatio: (String, Float?) -> Unit,
    brightness: Float,
    contrast: Float,
    saturation: Float,
) {
    val filter = remember(brightness, contrast, saturation) {
        ColorFilter.colorMatrix(ColorMatrix(editingColorMatrix(brightness, contrast, saturation).array))
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (cropEnabled) {
            Explanation("상자를 끌어 위치를 옮기고 오른쪽 아래를 끌어 크기를 바꾸세요.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("자유" to null, "1:1" to 1f, "4:3" to 4f / 3f, "3:4" to 3f / 4f, "16:9" to 16f / 9f).forEach { (name, ratio) ->
                    FilterChip(selected = ratioName == name, onClick = { onRatio(name, ratio) }, label = { Text(name) })
                }
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height).clipToBounds()) {
            val density = LocalDensity.current
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "편집 미리 보기",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                colorFilter = filter,
            )
            if (cropEnabled) {
                val ratio = when (ratioName) {
                    "1:1" -> 1f
                    "4:3" -> 4f / 3f
                    "3:4" -> 3f / 4f
                    "16:9" -> 16f / 9f
                    else -> null
                }
                // Read inside the gesture: a new key for every step would end the drag.
                val latestCrop by rememberUpdatedState(crop)
                val frameWidth = ((crop.right - crop.left) * widthPx).coerceAtLeast(1f)
                val frameHeight = ((crop.bottom - crop.top) * heightPx).coerceAtLeast(1f)
                Box(
                    modifier = Modifier
                        .offset { IntOffset((crop.left * widthPx).roundToInt(), (crop.top * heightPx).roundToInt()) }
                        .size(with(density) { frameWidth.toDp() }, with(density) { frameHeight.toDp() })
                        .border(2.dp, MaterialTheme.colorScheme.primary)
                        .pointerInput(widthPx, heightPx) {
                            detectDragGestures { change, amount ->
                                change.consume()
                                val crop = latestCrop
                                val width = crop.right - crop.left
                                val height = crop.bottom - crop.top
                                val left = (crop.left + amount.x / widthPx).coerceIn(0f, 1f - width)
                                val top = (crop.top + amount.y / heightPx).coerceIn(0f, 1f - height)
                                onCrop(EditorCrop(left, top, left + width, top + height))
                            }
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(40.dp)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                            .pointerInput(ratio, widthPx, heightPx) {
                                detectDragGestures { change, amount ->
                                    change.consume()
                                    val crop = latestCrop
                                    val imageAspect = bitmap.width.toFloat() / bitmap.height
                                    var width = (crop.right - crop.left + amount.x / widthPx).coerceIn(0.08f, 1f - crop.left)
                                    val height = if (ratio == null) {
                                        (crop.bottom - crop.top + amount.y / heightPx).coerceIn(0.08f, 1f - crop.top)
                                    } else {
                                        (width * imageAspect / ratio).coerceAtMost(1f - crop.top)
                                    }
                                    if (ratio != null) width = height * ratio / imageAspect
                                    onCrop(EditorCrop(crop.left, crop.top, crop.left + width, crop.top + height))
                                }
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun AdjustmentSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit, shown: String) {
    Column {
        Row {
            Text(label, modifier = Modifier.weight(1f))
            Text(shown, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun BeforeAfterCard(original: LibraryItem, edited: LibraryItem) {
    val before = rememberLibraryBitmap(original, 2_048)
    val after = rememberLibraryBitmap(edited, 2_048)
    var fraction by rememberSaveable(edited.id) { mutableFloatStateOf(0.5f) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("전/후 비교", style = MaterialTheme.typography.titleSmall)
            Explanation("왼쪽이 새 그림, 오른쪽이 원본입니다. 경계를 움직여 비교하세요.")
            if (before != null && after != null) {
                val divider = MaterialTheme.colorScheme.primary
                Canvas(modifier = Modifier.fillMaxWidth().aspectRatio(after.width.toFloat() / after.height)) {
                    val destination = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    drawImage(
                        before.asImageBitmap(),
                        srcSize = IntSize(before.width, before.height),
                        dstSize = destination,
                    )
                    clipRect(right = size.width * fraction) {
                        drawImage(
                            after.asImageBitmap(),
                            srcSize = IntSize(after.width, after.height),
                            dstSize = destination,
                        )
                    }
                    drawLine(divider, Offset(size.width * fraction, 0f), Offset(size.width * fraction, size.height), strokeWidth = 3f)
                }
                Slider(value = fraction, onValueChange = { fraction = it }, valueRange = 0f..1f)
            } else {
                CircularProgressIndicator()
            }
        }
    }
}

private fun cropForRatio(width: Int, height: Int, ratio: Float?): EditorCrop {
    if (ratio == null) return EditorCrop(0f, 0f, 1f, 1f)
    val imageAspect = width.toFloat() / height
    val frameWidth: Float
    val frameHeight: Float
    if (imageAspect > ratio) {
        frameHeight = 1f
        frameWidth = ratio / imageAspect
    } else {
        frameWidth = 1f
        frameHeight = imageAspect / ratio
    }
    val left = (1f - frameWidth) / 2f
    val top = (1f - frameHeight) / 2f
    return EditorCrop(left, top, left + frameWidth, top + frameHeight)
}

private fun parseImageSize(text: String): Pair<Int, Int>? {
    val match = Regex("^\\s*(\\d+)\\s*[xX×]\\s*(\\d+)\\s*$").matchEntire(text) ?: return null
    val width = match.groupValues[1].toIntOrNull() ?: return null
    val height = match.groupValues[2].toIntOrNull() ?: return null
    return if (width in 256..4_096 && height in 256..4_096) width to height else null
}
