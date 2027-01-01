package com.dskapp.data.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.io.File

/**
 * Renders markdown to PDF with the platform [PdfDocument] API.
 *
 * StaticLayout does the line-breaking and wrapping, which handles Korean correctly
 * (unlike manual glyph measurement). Long documents flow across pages automatically:
 * every text block is cut at line boundaries, so nothing is drawn past the page bottom.
 */
object PdfWriter {

    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 48f
    private const val CONTENT_WIDTH = PAGE_WIDTH - MARGIN * 2
    private const val CONTENT_HEIGHT = PAGE_HEIGHT - MARGIN * 2
    private const val CODE_BACKGROUND = 0xFFF1F5F9.toInt()
    private const val CODE_PADDING = 8f

    private data class TocEntry(val level: Int, val text: String)

    fun write(target: File, title: String, blocks: List<MdBlock>, options: ExportOptions = ExportOptions()) {
        val tocEntries = blocks.mapNotNull { block ->
            (block as? MdBlock.Heading)
                ?.takeIf { it.level in 1..3 }
                ?.let { TocEntry(it.level, MarkdownParser.stripInline(it.text)) }
        }

        // The measuring pass includes the contents pages, so recorded body pages already
        // contain the offset introduced by the contents itself.
        val headingPages = if (options.tableOfContents) {
            val measuringFlow = Flow(document = null, showPageNumbers = false)
            renderDocument(measuringFlow, title, blocks, options, tocEntries, emptyList()).also {
                measuringFlow.finish()
            }
        } else {
            emptyList()
        }

        val document = PdfDocument()
        try {
            val flow = Flow(document, options.pageNumbers)
            renderDocument(flow, title, blocks, options, tocEntries, headingPages)
            flow.finish()
            target.parentFile?.mkdirs()
            target.outputStream().use { document.writeTo(it) }
        } finally {
            document.close()
        }
    }

    private fun renderDocument(
        flow: Flow,
        title: String,
        blocks: List<MdBlock>,
        options: ExportOptions,
        tocEntries: List<TocEntry>,
        headingPages: List<Int>
    ): List<Int> {
        val measuredHeadingPages = mutableListOf<Int>()

        drawText(
            flow = flow,
            text = title,
            paint = paint(size = 20f, bold = true, color = 0xFF1E3A8A.toInt()),
            spacingAfter = 18f
        )

        if (options.tableOfContents) {
            drawTableOfContents(flow, tocEntries, headingPages)
        }

        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    val startPage = drawText(
                        flow = flow,
                        text = MarkdownParser.stripInline(block.text),
                        paint = paint(
                            size = when (block.level) {
                                1 -> 17f
                                2 -> 15f
                                else -> 13.5f
                            },
                            bold = true,
                            color = if (block.level == 1) 0xFF1E3A8A.toInt() else 0xFF1D4ED8.toInt()
                        ),
                        spacingAfter = 10f,
                        keepTogether = true
                    )
                    if (block.level in 1..3) measuredHeadingPages.add(startPage)
                }

                is MdBlock.Paragraph -> drawText(
                    flow = flow,
                    text = MarkdownParser.stripInline(block.text),
                    paint = paint(11.5f, color = 0xFF1E293B.toInt()),
                    spacingAfter = 10f
                )

                is MdBlock.Quote -> drawText(
                    flow = flow,
                    text = "“${MarkdownParser.stripInline(block.text)}”",
                    paint = paint(11f, italic = true, color = 0xFF475569.toInt()),
                    spacingAfter = 10f,
                    leftIndent = 16f,
                    keepTogether = true
                )

                is MdBlock.Bullet -> block.items.forEachIndexed { index, item ->
                    val marker = if (block.ordered) "${block.start + index}." else "•"
                    drawText(
                        flow = flow,
                        text = "$marker  ${MarkdownParser.stripInline(item)}",
                        paint = paint(11.5f, color = 0xFF1E293B.toInt()),
                        spacingAfter = 6f,
                        leftIndent = 14f + 16f * block.level,
                        keepTogether = true
                    )
                }

                is MdBlock.Code -> drawText(
                    flow = flow,
                    text = block.code,
                    paint = paint(9.5f, mono = true, color = 0xFF0F172A.toInt()),
                    spacingAfter = 12f,
                    leftIndent = CODE_PADDING,
                    background = CODE_BACKGROUND,
                    keepTogether = true
                )

                is MdBlock.Table -> {
                    val headerPaint = paint(10.5f, bold = true, color = 0xFF1E3A8A.toInt())
                    val rowPaint = paint(10.5f, color = 0xFF1E293B.toInt())
                    // A row that does not fit moves to the next page; a row taller than a page
                    // is still split by drawText so no cell text is lost.
                    drawText(
                        flow = flow,
                        text = block.header.joinToString("   |   ", transform = MarkdownParser::stripInline),
                        paint = headerPaint,
                        spacingAfter = 6f,
                        keepTogether = true
                    )
                    block.rows.forEach { row ->
                        drawText(
                            flow = flow,
                            text = row.joinToString("   |   ", transform = MarkdownParser::stripInline),
                            paint = rowPaint,
                            spacingAfter = 4f,
                            keepTogether = true
                        )
                    }
                    flow.advance(8f)
                }

                is MdBlock.Image -> {
                    val bytes = ExportImages.bytes(block)
                    if (bytes == null) {
                        drawMissingPicture(flow, MarkdownParser.stripInline(block.alt))
                    } else {
                        drawPicture(flow, bytes, MarkdownParser.stripInline(block.alt))
                    }
                }

                is MdBlock.Chart -> {
                    val bytes = runCatching { ChartRenderer.png(block.chart) }.getOrNull()
                    val caption = block.chart.title.ifBlank { "차트" }
                    if (bytes == null) {
                        drawMissingPicture(flow, caption)
                    } else {
                        drawPicture(flow, bytes, caption)
                    }
                }

                MdBlock.Rule -> {
                    flow.ensureSpace(16f)
                    if (flow.drawing) {
                        val linePaint = Paint().apply {
                            color = 0xFFCBD5E1.toInt()
                            strokeWidth = 0.8f
                        }
                        flow.canvas.drawLine(MARGIN, flow.y + 6f, PAGE_WIDTH - MARGIN, flow.y + 6f, linePaint)
                    }
                    flow.advance(14f)
                }
            }
        }
        return measuredHeadingPages
    }

    private fun drawMissingPicture(flow: Flow, caption: String) {
        drawText(
            flow = flow,
            text = "[그림: $caption]",
            paint = paint(11f, italic = true, color = 0xFF475569.toInt()),
            spacingAfter = 12f,
            keepTogether = true
        )
    }

    private fun drawPicture(flow: Flow, bytes: ByteArray, caption: String) {
        val bitmap = decodePicture(bytes)
        if (bitmap == null) {
            drawMissingPicture(flow, caption)
            return
        }
        try {
            val captionLayout = if (caption.isBlank()) {
                null
            } else {
                buildLayout(
                    text = caption,
                    paint = paint(9.5f, color = 0xFF64748B.toInt()),
                    width = CONTENT_WIDTH.toInt(),
                    alignment = Layout.Alignment.ALIGN_CENTER,
                    maxLines = 12
                )
            }
            val captionGap = if (captionLayout == null) 0f else 6f
            val captionHeight = captionLayout?.height?.toFloat() ?: 0f
            val maximumHeight = minOf(
                CONTENT_HEIGHT * 0.60f,
                CONTENT_HEIGHT - captionHeight - captionGap - 12f
            ).coerceAtLeast(1f)
            val pictureScale = minOf(
                CONTENT_WIDTH / bitmap.width.toFloat(),
                maximumHeight / bitmap.height.toFloat()
            )
            val pictureWidth = (bitmap.width * pictureScale).coerceAtLeast(1f)
            val pictureHeight = (bitmap.height * pictureScale).coerceAtLeast(1f)
            val totalHeight = pictureHeight + captionGap + captionHeight + ruleSpacingAfterPicture()
            flow.ensureSpace(totalHeight)

            if (flow.drawing) {
                val left = MARGIN + (CONTENT_WIDTH - pictureWidth) / 2f
                val destination = RectF(left, flow.y, left + pictureWidth, flow.y + pictureHeight)
                val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                flow.canvas.drawBitmap(bitmap, null, destination, bitmapPaint)
            }
            flow.advance(pictureHeight)

            if (captionLayout != null) {
                flow.advance(captionGap)
                if (flow.drawing) {
                    flow.canvas.save()
                    flow.canvas.translate(MARGIN, flow.y)
                    captionLayout.draw(flow.canvas)
                    flow.canvas.restore()
                }
                flow.advance(captionHeight)
            }
            flow.advance(12f)
        } finally {
            bitmap.recycle()
        }
    }

    private fun ruleSpacingAfterPicture(): Float = 0f

    private fun decodePicture(bytes: ByteArray): Bitmap? {
        val bounds = ExportImages.size(bytes) ?: return null
        var sampleSize = 1
        while (maxOf(bounds.first, bounds.second) / sampleSize > 1600) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull()
    }

    private fun drawTableOfContents(flow: Flow, entries: List<TocEntry>, pages: List<Int>) {
        drawText(
            flow = flow,
            text = "목차",
            paint = paint(17f, bold = true, color = 0xFF1E3A8A.toInt()),
            spacingAfter = 12f,
            keepTogether = true
        )
        entries.forEachIndexed { index, entry ->
            drawTocEntry(flow, entry, pages.getOrElse(index) { 0 })
        }
        flow.advance(10f)
    }

    private fun drawTocEntry(flow: Flow, entry: TocEntry, pageNumber: Int) {
        val size = when (entry.level) {
            1 -> 11.5f
            2 -> 11f
            else -> 10.5f
        }
        val bold = entry.level == 1
        val lineHeight = size * 1.9f
        val indent = (entry.level - 1) * 16f
        flow.ensureSpace(lineHeight)

        val textPaint = paint(size, bold = bold, color = 0xFF1E293B.toInt())
        val numberPaint = paint(size, bold = bold, color = 0xFF475569.toInt()).apply {
            textAlign = Paint.Align.RIGHT
        }
        val number = if (pageNumber > 0) pageNumber.toString() else ""
        val numberWidth = numberPaint.measureText(number)
        val left = MARGIN + indent
        val right = MARGIN + CONTENT_WIDTH
        val textWidth = (CONTENT_WIDTH - indent - numberWidth - 30f).coerceAtLeast(1f)
        val heading = TextUtils.ellipsize(entry.text, textPaint, textWidth, TextUtils.TruncateAt.END).toString()
        val metrics = textPaint.fontMetrics
        val baseline = flow.y + (lineHeight - (metrics.descent - metrics.ascent)) / 2f - metrics.ascent

        if (flow.drawing) {
            flow.canvas.drawText(heading, left, baseline, textPaint)
            val headingWidth = textPaint.measureText(heading)
            val dotsStart = left + headingWidth + 8f
            val dotsEnd = right - numberWidth - 8f
            val dotsWidth = dotsEnd - dotsStart
            if (pageNumber > 0 && dotsWidth > 0f) {
                val dotPaint = paint(size, color = 0xFF94A3B8.toInt())
                val dotWidth = dotPaint.measureText(".").coerceAtLeast(1f)
                val leaders = ".".repeat((dotsWidth / dotWidth).toInt())
                flow.canvas.drawText(leaders, dotsStart, baseline, dotPaint)
            }
            if (number.isNotEmpty()) {
                flow.canvas.drawText(number, right, baseline, numberPaint)
            }
        }
        flow.advance(lineHeight)
    }

    /**
     * Draws [text] line by line and continues on fresh pages, so lines that do not fit are
     * never drawn past the page bottom and lost.
     *
     * [keepTogether] moves a block that would be cut to the next page when it fits there as a
     * whole; blocks taller than a full page are always split. [background] paints one box per
     * page part, which keeps a code block looking like a block on every page.
     *
     * Returns the page containing the first line so contents entries remain correct when a
     * heading moves to the next page.
     */
    private fun drawText(
        flow: Flow,
        text: String,
        paint: TextPaint,
        spacingAfter: Float,
        leftIndent: Float = 0f,
        background: Int? = null,
        keepTogether: Boolean = false
    ): Int {
        if (text.isBlank()) return flow.currentPage
        val layout = buildLayout(text, paint, (CONTENT_WIDTH - leftIndent).toInt().coerceAtLeast(1))
        if (layout.lineCount == 0) return flow.currentPage

        val left = MARGIN + leftIndent
        val right = MARGIN + CONTENT_WIDTH
        val pageBottom = PAGE_HEIGHT - MARGIN

        if (
            keepTogether &&
            flow.y > MARGIN &&
            layout.height.toFloat() <= CONTENT_HEIGHT &&
            flow.y + layout.height > pageBottom
        ) {
            flow.newPage()
        }
        var startingPage = flow.currentPage

        val backgroundPaint = background?.let { color ->
            Paint().apply {
                this.color = color
                style = Paint.Style.FILL
            }
        }

        var firstLine = 0
        while (firstLine < layout.lineCount) {
            val chunkTop = layout.getLineTop(firstLine)
            var lastLine = firstLine - 1
            var line = firstLine
            while (line < layout.lineCount && flow.y + layout.getLineBottom(line) - chunkTop <= pageBottom) {
                lastLine = line
                line++
            }
            if (lastLine < firstLine) {
                // Not even one line fits: continue on a fresh page unless we are already at its top.
                if (flow.y > MARGIN) {
                    flow.newPage()
                    continue
                }
                // Taller than a whole page: draw it anyway to make progress.
                lastLine = firstLine
            }

            if (firstLine == 0) startingPage = flow.currentPage
            val chunkHeight = (layout.getLineBottom(lastLine) - chunkTop).toFloat()
            if (flow.drawing) {
                if (backgroundPaint != null) {
                    val boxTop = (flow.y - 2f).coerceAtLeast(0f)
                    val boxBottom = (flow.y + chunkHeight + 2f).coerceAtMost(PAGE_HEIGHT.toFloat())
                    flow.canvas.drawRect(MARGIN, boxTop, right, boxBottom, backgroundPaint)
                }
                flow.canvas.save()
                flow.canvas.clipRect(RectF(left, flow.y, right, flow.y + chunkHeight))
                flow.canvas.translate(left, flow.y - chunkTop)
                layout.draw(flow.canvas)
                flow.canvas.restore()
            }

            flow.advance(chunkHeight)
            firstLine = lastLine + 1
        }

        flow.advance(spacingAfter)
        return startingPage
    }

    private fun buildLayout(
        text: String,
        paint: TextPaint,
        width: Int,
        alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
        maxLines: Int? = null
    ): StaticLayout {
        val builder = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width)
            .setLineSpacing(0f, 1.15f)
            .setAlignment(alignment)
        if (maxLines != null) {
            builder.setMaxLines(maxLines)
            builder.setEllipsize(TextUtils.TruncateAt.END)
        }
        return builder.build()
    }

    private fun paint(
        size: Float,
        bold: Boolean = false,
        italic: Boolean = false,
        mono: Boolean = false,
        color: Int = Color.BLACK
    ): TextPaint = TextPaint().apply {
        this.color = color
        textSize = size
        isAntiAlias = true
        typeface = Typeface.create(
            if (mono) Typeface.MONOSPACE else Typeface.SANS_SERIF,
            when {
                bold && italic -> Typeface.BOLD_ITALIC
                bold -> Typeface.BOLD
                italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
        )
    }

    /** Tracks the open page and drawing position. A null document performs a layout-only pass. */
    private class Flow(
        private val document: PdfDocument?,
        private val showPageNumbers: Boolean
    ) {
        private var pageNumber = 0
        private var page: PdfDocument.Page? = null
        private var currentCanvas: Canvas? = null

        var y: Float = MARGIN
            private set

        val canvas: Canvas
            get() = checkNotNull(currentCanvas)

        val drawing: Boolean
            get() = document != null

        val currentPage: Int
            get() = pageNumber

        init {
            newPage()
        }

        fun newPage() {
            page?.let { finished -> document?.finishPage(finished) }
            pageNumber++
            y = MARGIN
            val pdf = document
            if (pdf == null) {
                currentCanvas = null
                return
            }
            val started = pdf.startPage(
                PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            )
            page = started
            currentCanvas = started.canvas
            y = MARGIN
            if (showPageNumbers) {
                val numberPaint = paint(9f, color = 0xFF64748B.toInt()).apply {
                    textAlign = Paint.Align.CENTER
                }
                started.canvas.drawText(
                    pageNumber.toString(),
                    PAGE_WIDTH / 2f,
                    PAGE_HEIGHT - 20f,
                    numberPaint
                )
            }
        }

        /** Starts a new page when the next block does not fit. */
        fun ensureSpace(height: Float) {
            if (y + height <= PAGE_HEIGHT - MARGIN) return
            newPage()
        }

        fun advance(delta: Float) {
            y += delta
        }

        fun finish() {
            page?.let { finished -> document?.finishPage(finished) }
            page = null
            currentCanvas = null
        }
    }
}
