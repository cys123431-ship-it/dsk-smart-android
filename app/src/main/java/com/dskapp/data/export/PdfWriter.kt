package com.dskapp.data.export

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File

/**
 * Renders markdown to PDF with the platform [PdfDocument] API.
 *
 * StaticLayout does the line-breaking and wrapping, which handles Korean correctly
 * (unlike manual glyph measurement). Long documents flow across pages automatically:
 * every text block is cut at line boundaries, so nothing is drawn past the page bottom.
 */
object PdfWriter {

    private const val PAGE_WIDTH = 595   // A4 at 72 dpi
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 48f
    private const val CONTENT_WIDTH = PAGE_WIDTH - MARGIN * 2
    private const val CONTENT_HEIGHT = PAGE_HEIGHT - MARGIN * 2
    private const val CODE_BACKGROUND = 0xFFF1F5F9.toInt()
    private const val CODE_PADDING = 8f

    fun write(target: File, title: String, blocks: List<MdBlock>) {
        val document = PdfDocument()
        val flow = Flow(document)

        // Document title.
        drawText(
            flow = flow,
            text = title,
            paint = paint(size = 20f, bold = true, color = 0xFF1E3A8A.toInt()),
            spacingAfter = 18f
        )

        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> drawText(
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
                    val marker = if (block.ordered) "${index + 1}." else "•"
                    drawText(
                        flow = flow,
                        text = "$marker  ${MarkdownParser.stripInline(item)}",
                        paint = paint(11.5f, color = 0xFF1E293B.toInt()),
                        spacingAfter = 6f,
                        leftIndent = 14f,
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

                MdBlock.Rule -> {
                    flow.ensureSpace(16f)
                    val linePaint = Paint().apply {
                        color = 0xFFCBD5E1.toInt()
                        strokeWidth = 0.8f
                    }
                    flow.canvas.drawLine(MARGIN, flow.y + 6f, PAGE_WIDTH - MARGIN, flow.y + 6f, linePaint)
                    flow.advance(14f)
                }
            }
        }

        flow.finish()
        target.parentFile?.mkdirs()
        target.outputStream().use { document.writeTo(it) }
        document.close()
    }

    /**
     * Draws [text] line by line and continues on fresh pages, so lines that do not fit are
     * never drawn past the page bottom and lost.
     *
     * [keepTogether] moves a block that would be cut to the next page when it fits there as a
     * whole; blocks taller than a full page are always split. [background] paints one box per
     * page part, which keeps a code block looking like a block on every page.
     */
    private fun drawText(
        flow: Flow,
        text: String,
        paint: TextPaint,
        spacingAfter: Float,
        leftIndent: Float = 0f,
        background: Int? = null,
        keepTogether: Boolean = false
    ) {
        if (text.isBlank()) return
        val layout = buildLayout(text, paint, (CONTENT_WIDTH - leftIndent).toInt().coerceAtLeast(1))
        if (layout.lineCount == 0) return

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
                // Taller than a whole page (huge bitmap-free text): draw it anyway to make progress.
                lastLine = firstLine
            }

            val chunkHeight = (layout.getLineBottom(lastLine) - chunkTop).toFloat()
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

            flow.advance(chunkHeight)
            firstLine = lastLine + 1
        }

        flow.advance(spacingAfter)
    }

    private fun buildLayout(text: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width)
            .setLineSpacing(0f, 1.15f)
            .build()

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

    /** Tracks the open page and the current drawing position so blocks can spill over. */
    private class Flow(private val document: PdfDocument) {

        private var pageNumber = 0
        private var page: PdfDocument.Page? = null
        private lateinit var currentCanvas: Canvas

        var y: Float = MARGIN
            private set

        val canvas: Canvas
            get() = currentCanvas

        init {
            newPage()
        }

        fun newPage() {
            page?.let { document.finishPage(it) }
            pageNumber++
            val started = document.startPage(
                PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            )
            page = started
            currentCanvas = started.canvas
            y = MARGIN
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
            page?.let { document.finishPage(it) }
            page = null
        }
    }
}
