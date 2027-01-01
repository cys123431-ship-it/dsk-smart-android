package com.dskapp.ui.audio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dskapp.data.audio.TimeRange
import kotlin.math.max
import kotlin.math.min

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaveformEditor(
    points: FloatArray,
    seconds: Double,
    silent: List<TimeRange>,
    selection: ClosedFloatingPointRange<Float>?,
    position: Double,
    onSelect: (ClosedFloatingPointRange<Float>?) -> Unit,
    onSeek: (Double) -> Unit,
) {
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var dragStart by remember { mutableStateOf<Float?>(null) }
    val scroll = rememberScrollState()
    val primary = MaterialTheme.colorScheme.primary
    val silentColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f)
    val selectedColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    val handleColor = MaterialTheme.colorScheme.secondary
    val trackColor = MaterialTheme.colorScheme.surfaceVariant

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                "화면 확대 ${zoom.toInt()}배",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            IconButton(
                onClick = { zoom = (zoom / 1.5f).coerceAtLeast(1f) },
                enabled = zoom > 1f,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Filled.Remove, contentDescription = "파형 축소")
            }
            IconButton(
                onClick = { zoom = (zoom * 1.5f).coerceAtMost(50f) },
                enabled = zoom < 50f,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Filled.Add, contentDescription = "파형 확대")
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val visibleWidth = maxWidth
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(scroll),
            ) {
                Canvas(
                    modifier = Modifier
                        .width(visibleWidth * zoom)
                        .height(180.dp)
                        .background(trackColor)
                        .pointerInput(seconds) {
                            detectTapGestures { offset ->
                                if (seconds > 0.0 && size.width > 0) {
                                    onSeek((offset.x / size.width * seconds).coerceIn(0.0, seconds))
                                }
                            }
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, _, change, _ ->
                                zoom = (zoom * change).coerceIn(1f, 50f)
                            }
                        }
                        .pointerInput(seconds) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    if (size.width > 0) {
                                        dragStart = (offset.x / size.width).coerceIn(0f, 1f)
                                        dragStart?.let { onSelect(it..it) }
                                    }
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val start = dragStart ?: return@detectDragGestures
                                    val end = (change.position.x / size.width).coerceIn(0f, 1f)
                                    onSelect(min(start, end)..max(start, end))
                                },
                                onDragEnd = {
                                    val start = dragStart
                                    if (start != null && selection != null &&
                                        selection.endInclusive - selection.start < 0.001f
                                    ) {
                                        onSelect(null)
                                    }
                                    dragStart = null
                                },
                                onDragCancel = { dragStart = null },
                            )
                        },
                ) {
                    drawWave(
                        points = points,
                        seconds = seconds,
                        silent = silent,
                        silentColor = silentColor,
                        waveColor = primary,
                    )
                    selection?.let { range ->
                        val left = range.start.coerceIn(0f, 1f) * size.width
                        val right = range.endInclusive.coerceIn(0f, 1f) * size.width
                        drawRect(selectedColor, Offset(left, 0f), Size(right - left, size.height))
                        listOf(left, right).forEach { x ->
                            drawLine(handleColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 5f)
                            drawCircle(handleColor, radius = 9f, center = Offset(x, size.height / 2f))
                        }
                    }
                    if (seconds > 0.0) {
                        val x = (position / seconds).toFloat().coerceIn(0f, 1f) * size.width
                        drawLine(
                            color = primary,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 3f,
                        )
                        drawLine(
                            color = primary,
                            start = Offset(0f, 0f),
                            end = Offset(size.width, 0f),
                            strokeWidth = Stroke.HairlineWidth,
                        )
                    }
                }
            }
        }
        Text(
            text = "짧게 눌러 위치를 옮기고 끌어서 구간을 고릅니다. 두 손가락으로 확대할 수 있습니다.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SelectionTimeFields(
            seconds = seconds,
            selection = selection,
            onSelect = onSelect,
        )
    }
}

private fun DrawScope.drawWave(
    points: FloatArray,
    seconds: Double,
    silent: List<TimeRange>,
    silentColor: Color,
    waveColor: Color,
) {
    if (seconds > 0.0) {
        silent.forEach { range ->
            val left = (range.start / seconds).toFloat().coerceIn(0f, 1f) * size.width
            val right = (range.end / seconds).toFloat().coerceIn(0f, 1f) * size.width
            drawRect(silentColor, Offset(left, 0f), Size((right - left).coerceAtLeast(1f), size.height))
        }
    }
    if (points.isEmpty()) return
    val step = size.width / points.size
    val middle = size.height / 2f
    points.forEachIndexed { index, point ->
        val x = index * step
        val height = point.coerceIn(0f, 1f) * size.height * 0.92f
        drawLine(
            color = waveColor,
            start = Offset(x, middle - height / 2f),
            end = Offset(x, middle + height / 2f),
            strokeWidth = step.coerceIn(1f, 4f),
        )
    }
}

@Composable
private fun SelectionTimeFields(
    seconds: Double,
    selection: ClosedFloatingPointRange<Float>?,
    onSelect: (ClosedFloatingPointRange<Float>?) -> Unit,
) {
    var startText by rememberSaveable { mutableStateOf("") }
    var endText by rememberSaveable { mutableStateOf("") }

    LaunchedEffect(selection, seconds) {
        startText = selection?.let { waveformTime(it.start * seconds) }.orEmpty()
        endText = selection?.let { waveformTime(it.endInclusive * seconds) }.orEmpty()
    }

    fun applyTimes() {
        val start = parseWaveformTime(startText) ?: return
        val end = parseWaveformTime(endText) ?: return
        if (end <= start || start < 0.0 || seconds <= 0.0) return
        val boundedStart = start.coerceIn(0.0, seconds)
        val boundedEnd = end.coerceIn(0.0, seconds)
        if (boundedEnd > boundedStart) {
            onSelect((boundedStart / seconds).toFloat()..(boundedEnd / seconds).toFloat())
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = startText,
            onValueChange = { startText = it },
            modifier = Modifier.weight(1f),
            label = { Text("시작") },
            placeholder = { Text("0:00.00") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { applyTimes() }),
            trailingIcon = {
                IconButton(onClick = { applyTimes() }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Check, contentDescription = "구간 적용")
                }
            },
        )
        OutlinedTextField(
            value = endText,
            onValueChange = { endText = it },
            modifier = Modifier.weight(1f),
            label = { Text("끝") },
            placeholder = { Text("0:00.00") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { applyTimes() }),
            trailingIcon = {
                IconButton(onClick = { applyTimes() }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Filled.Check, contentDescription = "구간 적용")
                }
            },
        )
    }
}

private fun waveformTime(seconds: Double): String {
    val whole = (seconds * 100).toLong()
    return "%d:%05.2f".format(whole / 6_000, (whole % 6_000) / 100.0)
}

private fun parseWaveformTime(text: String): Double? {
    val value = text.trim()
    if (value.isEmpty()) return null
    val parts = value.split(':')
    return when (parts.size) {
        1 -> parts[0].toDoubleOrNull()
        2 -> {
            val minutes = parts[0].toDoubleOrNull() ?: return null
            val seconds = parts[1].toDoubleOrNull() ?: return null
            minutes * 60 + seconds
        }
        else -> null
    }
}
