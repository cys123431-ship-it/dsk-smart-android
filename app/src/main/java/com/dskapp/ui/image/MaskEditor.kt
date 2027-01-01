package com.dskapp.ui.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dskapp.data.image.decodeBitmap
import com.dskapp.data.image.pngBytes
import com.dskapp.data.image.recycleAll
import com.dskapp.data.library.LibraryItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.max

private data class MaskStroke(
    val points: List<Offset>,
    val radius: Float,
    val erase: Boolean,
)

/** Paints an alpha mask in source-pixel coordinates, independent of zoom. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MaskEditor(item: LibraryItem, onDone: (String) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember(item.id) { mutableStateOf<Bitmap?>(null) }
    var loadError by remember(item.id) { mutableStateOf<String?>(null) }
    var saveError by remember { mutableStateOf<String?>(null) }
    var saving by rememberSaveable { mutableStateOf(false) }
    var brush by rememberSaveable { mutableFloatStateOf(56f) }
    var eraser by rememberSaveable { mutableStateOf(false) }
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var panX by rememberSaveable { mutableFloatStateOf(0f) }
    var panY by rememberSaveable { mutableFloatStateOf(0f) }
    var positioned by remember { mutableStateOf(false) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val current = remember { mutableStateListOf<Offset>() }
    val strokes = rememberSaveable(
        saver = listSaver(
            save = { list: List<MaskStroke> -> list.map(::encodeStroke) },
            restore = { saved: List<String> ->
                mutableStateListOf<MaskStroke>().apply { saved.mapNotNull(::decodeStroke).forEach(::add) }
            },
        )
    ) { mutableStateListOf<MaskStroke>() }

    LaunchedBitmap(item, onBitmap = { bitmap = it }, onError = { loadError = it })

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("부분 고치기", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onCancel, enabled = !saving) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
            )
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            Text(
                "바꿀 곳을 손가락으로 칠하세요. 두 손가락으로 확대하고 옮길 수 있습니다.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                val source = bitmap
                when {
                    source != null -> MaskCanvas(
                        bitmap = source,
                        strokes = strokes,
                        current = current,
                        brush = brush,
                        eraser = eraser,
                        zoom = zoom,
                        pan = Offset(panX, panY),
                        onTransform = { newZoom, newPan ->
                            zoom = newZoom
                            panX = newPan.x
                            panY = newPan.y
                        },
                        onStroke = { strokes.add(it) },
                        onSize = { size, centre ->
                            canvasSize = size
                            if (!positioned) {
                                panX = centre.x
                                panY = centre.y
                                positioned = true
                            }
                        },
                        canvasSize = canvasSize,
                    )
                    loadError != null -> Text(loadError.orEmpty(), color = MaterialTheme.colorScheme.error)
                    else -> CircularProgressIndicator()
                }
            }
            Card(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("붓 크기 ${brush.toInt()}", modifier = Modifier.weight(1f))
                        FilterChip(selected = eraser, onClick = { eraser = !eraser }, label = { Text("지우개") })
                    }
                    Slider(value = brush, onValueChange = { brush = it }, valueRange = 8f..160f)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) },
                            enabled = strokes.isNotEmpty() && !saving,
                        ) { Text("되돌리기") }
                        TextButton(onClick = { strokes.clear(); current.clear() }, enabled = strokes.isNotEmpty() && !saving) {
                            Text("전체 지우기")
                        }
                        Button(
                            onClick = {
                                val snapshot = strokes.toList()
                                saving = true
                                saveError = null
                                scope.launch {
                                    try {
                                        val path = withContext(Dispatchers.IO) { writeMask(context, item, snapshot) }
                                        onDone(path)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        saveError = error.message ?: "마스크를 저장하지 못했습니다."
                                    } finally {
                                        saving = false
                                    }
                                }
                            },
                            enabled = strokes.isNotEmpty() && !saving,
                        ) { Text(if (saving) "저장하고 있습니다" else "이 마스크 사용") }
                    }
                    saveError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun LaunchedBitmap(item: LibraryItem, onBitmap: (Bitmap) -> Unit, onError: (String) -> Unit) {
    val loaded by produceState<Bitmap?>(initialValue = null, item.id, item.sizeBytes) {
        value = try {
            withContext(Dispatchers.IO) { decodeBitmap(File(item.path), 2_048) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            onError(error.message ?: "그림을 읽지 못했습니다.")
            null
        }
    }
    DisposableEffect(loaded) {
        loaded?.let(onBitmap)
        onDispose { }
    }
}

@Suppress("LongParameterList")
@Composable
private fun MaskCanvas(
    bitmap: Bitmap,
    strokes: List<MaskStroke>,
    current: MutableList<Offset>,
    brush: Float,
    eraser: Boolean,
    zoom: Float,
    pan: Offset,
    onTransform: (Float, Offset) -> Unit,
    onStroke: (MaskStroke) -> Unit,
    onSize: (IntSize, Offset) -> Unit,
    canvasSize: IntSize,
) {
    // The gesture below outlives many recompositions, so it reads these instead of its first values.
    val latestZoom by rememberUpdatedState(zoom)
    val latestPan by rememberUpdatedState(pan)
    val latestSize by rememberUpdatedState(canvasSize)
    var multiTouch by remember { mutableStateOf(false) }
    var drawing by remember { mutableStateOf(false) }
    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { size ->
                val base = size.width.toFloat() / bitmap.width
                val imageHeight = bitmap.height * base
                onSize(size, Offset(0f, (size.height - imageHeight) / 2f))
            }
            .pointerInput(bitmap.width, bitmap.height, brush, eraser) {
                awaitEachGesture {
                    drawing = false
                    multiTouch = false
                    current.clear()
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            if (drawing && current.isNotEmpty()) onStroke(MaskStroke(current.toList(), brush, eraser))
                            current.clear()
                            drawing = false
                            multiTouch = false
                            break
                        }
                        if (pressed.size >= 2 || multiTouch) {
                            if (pressed.size >= 2) {
                                multiTouch = true
                                drawing = false
                                current.clear()
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val nextZoom = (latestZoom * zoomChange).coerceIn(1f, 6f)
                                val centre = event.calculateCentroid()
                                // The spot between the fingers stays between the fingers.
                                onTransform(nextZoom, centre - (centre - latestPan) * (nextZoom / latestZoom) + panChange)
                                pressed.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                            }
                        } else {
                            val change = pressed.first()
                            val point = canvasToBitmap(change.position, bitmap, latestSize, latestZoom, latestPan)
                            if (point != null) {
                                if (!drawing) drawing = true
                                if (current.lastOrNull() != point) current.add(point)
                                change.consume()
                            }
                        }
                        if (event.changes.all { it.changedToUp() && !it.pressed } && drawing && current.isNotEmpty()) {
                            onStroke(MaskStroke(current.toList(), brush, eraser))
                            current.clear()
                        }
                    }
                }
            }
    ) {
        val base = size.width / bitmap.width
        val displayScale = base * zoom
        val left = pan.x
        val top = pan.y
        val right = left + bitmap.width * displayScale
        val bottom = top + bitmap.height * displayScale
        drawIntoCanvas { composeCanvas ->
            val native = composeCanvas.nativeCanvas
            native.drawBitmap(
                bitmap,
                Rect(0, 0, bitmap.width, bitmap.height),
                Rect(left.toInt(), top.toInt(), right.toInt(), bottom.toInt()),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            // A separate layer lets the eraser remove red without erasing the picture preview.
            val layer = native.saveLayer(RectF(0f, 0f, size.width, size.height), null)
            val visible = strokes + if (current.isEmpty()) emptyList() else listOf(MaskStroke(current.toList(), brush, eraser))
            visible.forEach { stroke ->
                drawStroke(native, stroke, left, top, displayScale, preview = true)
            }
            native.restoreToCount(layer)
        }
    }
}

private fun canvasToBitmap(position: Offset, bitmap: Bitmap, size: IntSize, zoom: Float, pan: Offset): Offset? {
    if (size.width <= 0) return null
    val scale = size.width.toFloat() / bitmap.width * zoom
    if (scale <= 0f) return null
    val x = (position.x - pan.x) / scale
    val y = (position.y - pan.y) / scale
    if (x < 0f || y < 0f || x > bitmap.width || y > bitmap.height) return null
    return Offset(x, y)
}

private fun drawStroke(
    canvas: android.graphics.Canvas,
    stroke: MaskStroke,
    left: Float,
    top: Float,
    scale: Float,
    preview: Boolean,
) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (preview) Color.argb(120, 255, 40, 40) else Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = stroke.radius * 2f * if (preview) scale else 1f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        xfermode = if (stroke.erase) {
            if (preview) PorterDuffXfermode(PorterDuff.Mode.CLEAR) else null
        } else {
            PorterDuffXfermode(if (preview) PorterDuff.Mode.SRC_OVER else PorterDuff.Mode.CLEAR)
        }
    }
    if (stroke.points.size == 1) {
        val point = stroke.points.first()
        canvas.drawCircle(left + point.x * scale, top + point.y * scale, stroke.radius * if (preview) scale else 1f, paint)
    } else if (stroke.points.isNotEmpty()) {
        val path = Path()
        val first = stroke.points.first()
        path.moveTo(left + first.x * scale, top + first.y * scale)
        stroke.points.drop(1).forEach { path.lineTo(left + it.x * scale, top + it.y * scale) }
        canvas.drawPath(path, paint)
    }
}

/** The PNG keeps original colour where opaque and paints alpha into the mask. */
private fun writeMask(context: Context, item: LibraryItem, strokes: List<MaskStroke>): String {
    val source = decodeBitmap(File(item.path), 2_048)
    var mask: Bitmap? = null
    var output: Bitmap? = null
    try {
        mask = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(mask)
        canvas.drawColor(Color.WHITE)
        strokes.forEach { drawStroke(canvas, it, 0f, 0f, 1f, preview = false) }

        val sourcePixels = IntArray(source.width * source.height)
        val maskPixels = IntArray(source.width * source.height)
        source.getPixels(sourcePixels, 0, source.width, 0, 0, source.width, source.height)
        mask.getPixels(maskPixels, 0, source.width, 0, 0, source.width, source.height)
        for (index in sourcePixels.indices) {
            sourcePixels[index] = if (Color.alpha(maskPixels[index]) == 0) {
                Color.TRANSPARENT
            } else {
                val pixel = sourcePixels[index]
                Color.rgb(Color.red(pixel), Color.green(pixel), Color.blue(pixel))
            }
        }
        output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        output.setPixels(sourcePixels, 0, source.width, 0, 0, source.width, source.height)
        val directory = File(context.filesDir, "masks").apply {
            if (!exists() && !mkdirs()) throw IllegalArgumentException("마스크 폴더를 만들지 못했습니다.")
        }
        val target = File(directory, "${UUID.randomUUID()}.png")
        target.outputStream().use { it.write(pngBytes(output)) }
        return target.absolutePath
    } finally {
        recycleAll(source, mask, output)
    }
}

private fun encodeStroke(stroke: MaskStroke): String =
    "${stroke.radius}|${if (stroke.erase) 1 else 0}|" + stroke.points.joinToString(";") { "${it.x},${it.y}" }

private fun decodeStroke(text: String): MaskStroke? {
    val parts = text.split('|', limit = 3)
    if (parts.size != 3) return null
    val radius = parts[0].toFloatOrNull()?.coerceIn(8f, 160f) ?: return null
    val points = parts[2].split(';').mapNotNull { encoded ->
        val coordinates = encoded.split(',')
        if (coordinates.size != 2) return@mapNotNull null
        val x = coordinates[0].toFloatOrNull() ?: return@mapNotNull null
        val y = coordinates[1].toFloatOrNull() ?: return@mapNotNull null
        if (!x.isFinite() || !y.isFinite()) null else Offset(max(0f, x), max(0f, y))
    }
    return points.takeIf { it.isNotEmpty() }?.let { MaskStroke(it, radius, parts[1] == "1") }
}
