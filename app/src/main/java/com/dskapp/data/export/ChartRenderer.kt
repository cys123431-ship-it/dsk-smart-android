package com.dskapp.data.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Pictures used by all writers. Names come from the document text, so only plain file names inside [dir] are read. */
object ExportImages {
    @Volatile
    var dir: File? = null

    fun bytes(image: MdBlock.Image): ByteArray? {
        val root = dir ?: return null
        val name = image.path ?: return null
        if (name.isBlank() || name.contains("..") || name.contains('/') || name.contains('\\')) return null
        return runCatching {
            val canonicalRoot = root.canonicalFile
            val file = File(canonicalRoot, name).canonicalFile
            if (file.parentFile != canonicalRoot || !file.isFile) return null
            val length = file.length()
            if (length < 0L || length > 20L * 1024L * 1024L) return null
            file.readBytes()
        }.getOrNull()
    }

    fun size(bytes: ByteArray): Pair<Int, Int>? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth > 0 && options.outHeight > 0) {
                options.outWidth to options.outHeight
            } else {
                null
            }
        }.getOrNull()
    }
}

object ChartRenderer {
    private val PALETTE = intArrayOf(
        0xFF0072B2.toInt(),
        0xFFE69F00.toInt(),
        0xFF009E73.toInt(),
        0xFFD55E00.toInt(),
        0xFF56B4E9.toInt(),
        0xFFCC79A7.toInt(),
        0xFFF0E442.toInt(),
        0xFF332288.toInt()
    )
    private const val TEXT_COLOR = 0xFF334155.toInt()
    private const val GRID_COLOR = 0xFFE2E8F0.toInt()
    private const val AXIS_COLOR = 0xFF94A3B8.toInt()

    private data class LegendEntry(val color: Int, val text: String)
    private data class YScale(val min: Double, val max: Double, val ticks: List<Double>)

    fun png(chart: ChartSpec, widthPx: Int): ByteArray {
        val width = widthPx.coerceAtLeast(320)
        val height = (width.toLong() * 9L / 16L).toInt().coerceAtLeast(180)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val output = ByteArrayOutputStream()
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val scale = width / 1200f
            val padding = 32f * scale
            val titlePaint = textPaint(32f * scale, bold = true, align = Paint.Align.CENTER)
            val bodyPaint = textPaint(21f * scale)
            var top = padding

            if (chart.title.isNotBlank()) {
                val title = fitText(chart.title, titlePaint, width - padding * 2f)
                canvas.drawText(title, width / 2f, top - titlePaint.ascent(), titlePaint)
                top += titlePaint.textSize * 1.8f
            }

            val pieValues = if (chart.type == "pie") pieValues(chart) else null
            // A slice cannot be negative: such values are shown as zero, and the others still add up.
            val positivePieTotal = pieValues?.sumOf { it.coerceAtLeast(0.0) } ?: 0.0
            val legend = when {
                chart.type == "pie" && pieValues != null && positivePieTotal > 0.0 &&
                    positivePieTotal.isFinite() ->
                    pieValues.mapIndexed { index, value ->
                        val label = chart.labels.getOrElse(index) { "" }.ifBlank { "항목 ${index + 1}" }
                        val percentage = if (positivePieTotal > 0.0) {
                            value.coerceAtLeast(0.0) / positivePieTotal * 100.0
                        } else {
                            0.0
                        }
                        LegendEntry(
                            color(index),
                            "$label ${String.format(Locale.ROOT, "%.1f", percentage)}%"
                        )
                    }

                chart.type != "pie" && chart.series.size > 1 ->
                    chart.series.mapIndexed { index, series ->
                        LegendEntry(color(index), series.name.ifBlank { "값 ${index + 1}" })
                    }

                else -> emptyList()
            }
            if (legend.isNotEmpty()) {
                top += drawLegend(
                    canvas = canvas,
                    entries = legend,
                    left = padding,
                    top = top,
                    width = width - padding * 2f,
                    paint = bodyPaint,
                    swatch = 18f * scale
                ) + 12f * scale
            }

            if (chart.type == "pie") {
                drawPie(
                    canvas = canvas,
                    chart = chart,
                    values = pieValues.orEmpty(),
                    positiveTotal = positivePieTotal,
                    left = padding,
                    top = top,
                    right = width - padding,
                    bottom = height - padding,
                    scale = scale
                )
            } else {
                drawCartesian(chart, canvas, width.toFloat(), height.toFloat(), top, padding, scale)
            }
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        } finally {
            bitmap.recycle()
        }
        return output.toByteArray()
    }

    fun png(chart: ChartSpec): ByteArray = png(chart, 1200)

    private fun drawCartesian(
        chart: ChartSpec,
        canvas: Canvas,
        width: Float,
        height: Float,
        top: Float,
        padding: Float,
        scaleFactor: Float
    ) {
        val values = chart.series.flatMap { it.values }.filter { it.isFinite() }
        val yScale = makeYScale(values)
        val labelPaint = textPaint(19f * scaleFactor, align = Paint.Align.RIGHT)
        val unitPaint = textPaint(19f * scaleFactor)
        val tickWidth = yScale.ticks.maxOfOrNull { labelPaint.measureText(formatNumber(it)) } ?: 0f
        val plotLeft = padding + tickWidth + 18f * scaleFactor
        val plotRight = width - padding
        val plotTop = top + if (chart.unit.isBlank()) 8f * scaleFactor else labelPaint.textSize * 1.8f
        val plotBottom = (height - padding - 48f * scaleFactor).coerceAtLeast(plotTop + 1f)
        val plotHeight = (plotBottom - plotTop).coerceAtLeast(1f)

        if (chart.unit.isNotBlank()) {
            canvas.drawText(chart.unit, padding, top - unitPaint.ascent(), unitPaint)
        }

        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = GRID_COLOR
            strokeWidth = 1f * scaleFactor
        }
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AXIS_COLOR
            strokeWidth = 1.4f * scaleFactor
        }

        fun valueY(value: Double): Float =
            (plotBottom - (value - yScale.min) / (yScale.max - yScale.min) * plotHeight).toFloat()

        yScale.ticks.forEach { tick ->
            val y = valueY(tick)
            canvas.drawLine(plotLeft, y, plotRight, y, if (abs(tick) < 1e-9) axisPaint else gridPaint)
            canvas.drawText(
                formatNumber(tick),
                plotLeft - 10f * scaleFactor,
                y - (labelPaint.ascent() + labelPaint.descent()) / 2f,
                labelPaint
            )
        }
        canvas.drawLine(plotLeft, plotTop, plotLeft, plotBottom, axisPaint)
        canvas.drawLine(plotLeft, plotBottom, plotRight, plotBottom, axisPaint)

        if (chart.type == "line") {
            drawLines(chart, canvas, plotLeft, plotTop, plotRight, plotBottom, ::valueY, scaleFactor)
        } else {
            drawBars(chart, canvas, plotLeft, plotRight, ::valueY, scaleFactor)
        }
        drawXLabels(chart.labels, canvas, labelPaint, plotLeft, plotRight, plotBottom, scaleFactor)
    }

    private fun drawBars(
        chart: ChartSpec,
        canvas: Canvas,
        left: Float,
        right: Float,
        valueY: (Double) -> Float,
        scale: Float
    ) {
        val count = chart.labels.size
        if (count == 0 || chart.series.isEmpty()) return
        val categoryWidth = (right - left) / count
        val groupWidth = categoryWidth * 0.76f
        val barWidth = groupWidth / chart.series.size
        val zeroY = valueY(0.0)
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val valuePaint = textPaint(17f * scale, align = Paint.Align.CENTER)
        val showValues = count * chart.series.size <= 12

        chart.labels.indices.forEach { labelIndex ->
            val groupLeft = left + categoryWidth * labelIndex + (categoryWidth - groupWidth) / 2f
            chart.series.forEachIndexed { seriesIndex, series ->
                val value = series.values.getOrElse(labelIndex) { 0.0 }.takeIf { it.isFinite() } ?: 0.0
                val x1 = groupLeft + barWidth * seriesIndex
                val y = valueY(value)
                barPaint.color = color(seriesIndex)
                canvas.drawRect(x1, min(y, zeroY), x1 + barWidth, maxOf(y, zeroY), barPaint)
                if (showValues) {
                    val baseline = if (value >= 0.0) {
                        y - 5f * scale
                    } else {
                        y + valuePaint.textSize
                    }
                    canvas.drawText(formatNumber(value), x1 + barWidth / 2f, baseline, valuePaint)
                }
            }
        }
    }

    private fun drawLines(
        chart: ChartSpec,
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        valueY: (Double) -> Float,
        scale: Float
    ) {
        val count = chart.labels.size
        if (count == 0) return
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f * scale
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        chart.series.forEachIndexed { seriesIndex, series ->
            val path = Path()
            var started = false
            chart.labels.indices.forEach { index ->
                val value = series.values.getOrElse(index) { 0.0 }.takeIf { it.isFinite() } ?: 0.0
                val x = if (count == 1) (left + right) / 2f else left + (right - left) * index / (count - 1)
                val y = valueY(value).coerceIn(top - 1f, bottom + 1f)
                if (!started) {
                    path.moveTo(x, y)
                    started = true
                } else {
                    path.lineTo(x, y)
                }
            }
            linePaint.color = color(seriesIndex)
            pointPaint.color = color(seriesIndex)
            canvas.drawPath(path, linePaint)
            chart.labels.indices.forEach { index ->
                val value = series.values.getOrElse(index) { 0.0 }.takeIf { it.isFinite() } ?: 0.0
                val x = if (count == 1) (left + right) / 2f else left + (right - left) * index / (count - 1)
                canvas.drawCircle(x, valueY(value).coerceIn(top - 1f, bottom + 1f), 5f * scale, pointPaint)
            }
        }
    }

    private fun drawXLabels(
        labels: List<String>,
        canvas: Canvas,
        paint: Paint,
        left: Float,
        right: Float,
        bottom: Float,
        scale: Float
    ) {
        if (labels.isEmpty()) return
        val categoryWidth = (right - left) / labels.size
        val widest = labels.maxOfOrNull { paint.measureText(it) } ?: 0f
        val every = ceil(widest / (categoryWidth * 0.9f).coerceAtLeast(1f))
            .toInt()
            .coerceAtLeast(1)
        val available = (categoryWidth * every - 6f * scale).coerceAtLeast(1f)
        val previousAlign = paint.textAlign
        paint.textAlign = Paint.Align.CENTER
        labels.forEachIndexed { index, label ->
            if (index % every == 0) {
                val text = fitText(label, paint, available)
                canvas.drawText(
                    text,
                    left + categoryWidth * (index + 0.5f),
                    bottom + paint.textSize * 1.45f,
                    paint
                )
            }
        }
        paint.textAlign = previousAlign
    }

    private fun drawPie(
        canvas: Canvas,
        chart: ChartSpec,
        values: List<Double>,
        positiveTotal: Double,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        scale: Float
    ) {
        val paint = textPaint(24f * scale, align = Paint.Align.CENTER)
        if (values.isEmpty() || positiveTotal <= 0.0 || !positiveTotal.isFinite()
        ) {
            canvas.drawText(
                "표시할 값이 없습니다",
                (left + right) / 2f,
                (top + bottom) / 2f,
                paint
            )
            return
        }

        val radius = min(right - left, bottom - top) * 0.36f
        if (radius <= 0f) return
        val centerX = (left + right) / 2f
        val centerY = (top + bottom) / 2f
        val bounds = RectF(centerX - radius, centerY - radius, centerX + radius, centerY + radius)
        val slicePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL_AND_STROKE
            strokeWidth = 1.5f * scale
        }
        var start = -90f
        values.forEachIndexed { index, rawValue ->
            val value = rawValue.coerceAtLeast(0.0)
            val sweep = (value / positiveTotal * 360.0).toFloat()
            if (sweep > 0f) {
                slicePaint.color = color(index)
                canvas.drawArc(bounds, start, sweep, true, slicePaint)
                start += sweep
            }
        }
    }

    private fun pieValues(chart: ChartSpec): List<Double> =
        chart.labels.indices.map { index ->
            chart.series.sumOf { series -> series.values.getOrElse(index) { 0.0 } }
        }

    private fun drawLegend(
        canvas: Canvas,
        entries: List<LegendEntry>,
        left: Float,
        top: Float,
        width: Float,
        paint: Paint,
        swatch: Float
    ): Float {
        if (entries.isEmpty()) return 0f
        val rowHeight = paint.textSize * 1.65f
        val gap = 8f
        val itemGap = 24f
        val maxTextWidth = (width / 2f - swatch - gap - itemGap).coerceAtLeast(paint.textSize * 2f)
        val fitted = entries.map { fitText(it.text, paint, maxTextWidth) }
        val itemWidths = fitted.map { text -> swatch + gap + paint.measureText(text) + itemGap }
        val swatchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        var x = left
        var row = 0

        entries.forEachIndexed { index, entry ->
            if (x > left && x + itemWidths[index] > left + width) {
                row++
                x = left
            }
            val rowTop = top + row * rowHeight
            swatchPaint.color = entry.color
            canvas.drawRect(x, rowTop + (rowHeight - swatch) / 2f, x + swatch, rowTop + (rowHeight + swatch) / 2f, swatchPaint)
            canvas.drawText(
                fitted[index],
                x + swatch + gap,
                rowTop + rowHeight / 2f - (paint.ascent() + paint.descent()) / 2f,
                paint
            )
            x += itemWidths[index]
        }
        return (row + 1) * rowHeight
    }

    private fun makeYScale(values: List<Double>): YScale {
        val dataMin = minOf(0.0, values.minOrNull() ?: 0.0)
        var dataMax = maxOf(0.0, values.maxOrNull() ?: 0.0)
        if (dataMax == dataMin) dataMax = dataMin + 1.0
        val rawStep = (dataMax - dataMin) / 4.0
        if (rawStep <= 0.0 || !rawStep.isFinite()) {
            return YScale(0.0, 1.0, listOf(0.0, 0.25, 0.5, 0.75, 1.0))
        }

        var step = niceStep(rawStep)
        var ticks = ticksAround(dataMin, dataMax, step)
        var guard = 0
        while (ticks.size < 4 && guard++ < 12) {
            step /= 2.0
            ticks = ticksAround(dataMin, dataMax, step)
        }
        guard = 0
        while (ticks.size > 6 && guard++ < 12) {
            step *= 2.0
            ticks = ticksAround(dataMin, dataMax, step)
        }
        return YScale(ticks.first(), ticks.last(), ticks)
    }

    private fun ticksAround(min: Double, max: Double, step: Double): List<Double> {
        val lower = floor(min / step) * step
        var upper = ceil(max / step) * step
        if (upper <= lower) upper = lower + step
        val intervals = ((upper - lower) / step).roundToInt().coerceIn(1, 100)
        return (0..intervals).map { index ->
            val value = lower + index * step
            if (abs(value) < step * 1e-9) 0.0 else value
        }
    }

    private fun niceStep(raw: Double): Double {
        val magnitude = 10.0.pow(floor(log10(raw)))
        val normalized = raw / magnitude
        val nice = when {
            normalized <= 1.0 -> 1.0
            normalized <= 2.0 -> 2.0
            normalized <= 5.0 -> 5.0
            else -> 10.0
        }
        return nice * magnitude
    }

    private fun formatNumber(value: Double): String {
        if (abs(value) < 1e-10) return "0"
        val absolute = abs(value)
        if (value == floor(value) && absolute < 1e15) return value.toLong().toString()
        if (absolute >= 1e12 || absolute < 0.01) {
            return String.format(Locale.ROOT, "%.1e", value)
        }
        return String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
    }

    private fun textPaint(
        size: Float,
        bold: Boolean = false,
        align: Paint.Align = Paint.Align.LEFT
    ): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TEXT_COLOR
        textSize = size
        textAlign = align
        typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun fitText(text: String, paint: Paint, available: Float): String {
        if (paint.measureText(text) <= available) return text
        var low = 0
        var high = text.length
        while (low < high) {
            val middle = (low + high + 1) / 2
            val candidate = text.substring(0, middle) + "…"
            if (paint.measureText(candidate) <= available) low = middle else high = middle - 1
        }
        return text.substring(0, low) + "…"
    }

    private fun color(index: Int): Int = PALETTE[index % PALETTE.size]
}
