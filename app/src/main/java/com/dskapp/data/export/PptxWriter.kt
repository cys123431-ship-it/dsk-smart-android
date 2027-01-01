package com.dskapp.data.export

import com.dskapp.data.export.XmlEscape.text
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Generates a .pptx from parsed markdown, ChatGPT-briefing style: every heading starts a new
 * slide, and the paragraphs/bullets/code beneath it become bullets on that slide.
 *
 * Uses a single blank layout and draws text boxes directly, which keeps the XML small and
 * avoids depending on the default template's layout IDs.
 *
 * Nothing is truncated: a long section continues on further slides that repeat the same
 * title plus " (계속)", and long text is split at sentence/word borders instead of cut.
 */
object PptxWriter {

    private const val SLIDE_WIDTH = 12192000   // 16:9, EMU
    private const val SLIDE_HEIGHT = 6858000
    private const val MAX_BULLETS_PER_SLIDE = 9
    private const val MAX_LINES_PER_SLIDE = 14
    private const val MAX_TITLE_CHARS = 80
    private const val CHARS_PER_LINE = 44

    private const val PICTURE_X = 609600
    private const val PICTURE_Y = 1600200
    private const val PICTURE_WIDTH = SLIDE_WIDTH - 1219200
    private const val PICTURE_HEIGHT = 4114800

    /** A bullet/paragraph longer than this is split into several bullets, never cut. */
    private const val MAX_BULLET_CHARS = 500

    /** Suffix of a slide that continues a section which did not fit on one slide. */
    private const val CONTINUED = " (계속)"

    private const val BODY_FONT = "Malgun Gothic"
    private const val CODE_FONT = "Courier New"

    private val pngSignature = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )
    private val jpegSignature = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())

    fun write(target: File, title: String, blocks: List<MdBlock>) {
        val slides = buildSlides(title, blocks)
        val binary = mutableMapOf<String, ByteArray>()

        val entries = mutableMapOf(
            "[Content_Types].xml" to contentTypes(slides.size),
            "_rels/.rels" to rootRels(),
            "ppt/presentation.xml" to presentation(slides.size),
            "ppt/_rels/presentation.xml.rels" to presentationRels(slides.size),
            "ppt/slideMasters/slideMaster1.xml" to slideMaster(),
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to slideMasterRels(),
            "ppt/slideLayouts/slideLayout1.xml" to slideLayout(),
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to slideLayoutRels(),
            "ppt/theme/theme1.xml" to theme()
        )

        slides.forEachIndexed { index, slide ->
            val number = index + 1
            entries["ppt/slides/slide$number.xml"] = slideXml(slide)
            val picture = slide.picture
            if (picture == null) {
                entries["ppt/slides/_rels/slide$number.xml.rels"] = slideRels(null)
            } else {
                val mediaName = "image$number.${picture.extension}"
                binary["ppt/media/$mediaName"] = picture.bytes
                entries["ppt/slides/_rels/slide$number.xml.rels"] = slideRels(mediaName)
            }
        }

        OoxmlZip.write(target, entries, binary)
    }

    /** One run of text on a slide; code keeps a monospace font and gets no bullet glyph. */
    private data class Paragraph(
        val text: String,
        val monospace: Boolean = false,
        /** Header of the table this row belongs to, repeated when the table continues. */
        val tableHeader: Paragraph? = null,
        /** How far a list item is indented. */
        val level: Int = 0,
        /** False for numbered items, which carry their number in the text. */
        val hasGlyph: Boolean = true
    )

    /** A picture and its caption, ready to be placed on a dedicated slide. */
    private data class Picture(
        val caption: String,
        val bytes: ByteArray,
        val extension: String,
        val pixelWidth: Int,
        val pixelHeight: Int
    )

    /** title + paragraph lines for one slide, or one picture with a caption. */
    private data class Slide(
        val title: String,
        val paragraphs: List<Paragraph>,
        val picture: Picture? = null
    )

    private sealed interface SectionItem {
        data class Text(val paragraph: Paragraph) : SectionItem
        data class Visual(val picture: Picture) : SectionItem
    }

    /** Everything under one heading; may still need to be spread over several slides. */
    private data class Section(val title: String, val items: List<SectionItem>)

    private fun buildSlides(title: String, blocks: List<MdBlock>): List<Slide> {
        val sections = mutableListOf<Section>()
        var currentTitle = title
        var current = mutableListOf<SectionItem>()

        fun flush() {
            sections.add(Section(currentTitle, current.toList()))
            current = mutableListOf()
        }

        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> {
                    flush()
                    val heading = MarkdownParser.stripInline(block.text)
                    currentTitle = heading
                    if (heading.length > MAX_TITLE_CHARS) {
                        // The title box has a fixed height; the whole heading opens the body instead.
                        currentTitle = heading.take(MAX_TITLE_CHARS - 1).trimEnd() + "…"
                        addText(current, heading)
                    }
                }
                is MdBlock.Paragraph -> addText(current, MarkdownParser.stripInline(block.text))
                is MdBlock.Quote -> addQuote(current, MarkdownParser.stripInline(block.text))
                is MdBlock.Bullet -> block.items.forEachIndexed { index, item ->
                    val number = if (block.ordered) "${block.start + index}. " else ""
                    addText(current, number + MarkdownParser.stripInline(item), block.level, hasGlyph = !block.ordered)
                }
                is MdBlock.Code -> current.addAll(
                    codeParagraphs(block.code).map { SectionItem.Text(it) }
                )
                is MdBlock.Table -> current.addAll(
                    tableParagraphs(block).map { SectionItem.Text(it) }
                )
                is MdBlock.Image -> addVisual(
                    current,
                    block.alt.ifBlank { "그림" }
                ) { ExportImages.bytes(block) }
                is MdBlock.Chart -> addVisual(
                    current,
                    block.chart.title.ifBlank { "차트" }
                ) { ChartRenderer.png(block.chart) }
                MdBlock.Rule -> Unit
            }
        }
        flush()

        // A chapter heading followed by its first section is a slide of its own; only the
        // document title before the first heading says nothing new.
        val used = sections.filter { it.items.isNotEmpty() || it.title != title }
        val source = if (used.isEmpty()) {
            listOf(Section(title, listOf(SectionItem.Text(Paragraph("내용이 없습니다.")))))
        } else {
            used
        }
        return source.flatMap { splitIntoSlides(it) }
    }

    private fun addText(target: MutableList<SectionItem>, raw: String, level: Int = 0, hasGlyph: Boolean = true) {
        splitLongText(raw).forEach { target.add(SectionItem.Text(Paragraph(it, level = level, hasGlyph = hasGlyph))) }
    }

    /** Quote marks stay on the first and the last fragment of a split quote. */
    private fun addQuote(target: MutableList<SectionItem>, raw: String) {
        val parts = splitLongText(raw)
        parts.forEachIndexed { index, part ->
            val open = if (index == 0) "“" else ""
            val close = if (index == parts.lastIndex) "”" else ""
            target.add(SectionItem.Text(Paragraph(open + part + close)))
        }
    }

    /** Every line of the block becomes its own monospace line, so nothing is dropped. */
    private fun codeParagraphs(code: String): List<Paragraph> =
        code.split('\n').flatMap { line ->
            codeLineParts(line).map { Paragraph(it, monospace = true) }
        }

    /** Cut at a fixed length, but never between the two halves of an emoji. */
    private fun codeLineParts(line: String): List<String> {
        if (line.isEmpty()) return listOf("")
        val parts = mutableListOf<String>()
        var from = 0
        while (from < line.length) {
            var to = minOf(line.length, from + MAX_BULLET_CHARS)
            if (to < line.length && line[to - 1].isHighSurrogate()) to--
            parts += line.substring(from, to)
            from = to
        }
        return parts
    }

    /** Header row first, then every row; each row remembers the header for continuation slides. */
    private fun tableParagraphs(table: MdBlock.Table): List<Paragraph> {
        val header = Paragraph("표: " + table.header.joinToString(" | "))
        val result = mutableListOf(header)
        table.rows.forEach { row ->
            splitLongText(row.joinToString(" | ")).forEach { result.add(Paragraph(it, tableHeader = header)) }
        }
        return result
    }

    /** Failed or unsupported pictures remain visible as their text alternative. */
    private fun addVisual(
        target: MutableList<SectionItem>,
        caption: String,
        loader: () -> ByteArray?
    ) {
        val picture = readBytes(loader)?.let { picture(caption, it) }
        if (picture == null) {
            addText(target, "[그림: $caption]")
        } else {
            target.add(SectionItem.Visual(picture))
        }
    }

    private fun readBytes(loader: () -> ByteArray?): ByteArray? = try {
        loader()?.takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun picture(caption: String, bytes: ByteArray): Picture? {
        val extension = when {
            matchesSignature(bytes, pngSignature) -> "png"
            matchesSignature(bytes, jpegSignature) -> "jpeg"
            else -> return null
        }
        val size = try {
            ExportImages.size(bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return Picture(
            caption = caption,
            bytes = bytes,
            extension = extension,
            pixelWidth = (size?.first ?: 1200).coerceAtLeast(1),
            pixelHeight = (size?.second ?: 675).coerceAtLeast(1)
        )
    }

    private fun matchesSignature(bytes: ByteArray, signature: ByteArray): Boolean =
        bytes.size >= signature.size && signature.indices.all { bytes[it] == signature[it] }

    /** Splits a section over as many slides as needed, repeating table headers. */
    private fun splitIntoSlides(section: Section): List<Slide> {
        if (section.items.isEmpty()) return listOf(Slide(section.title, emptyList()))

        val slides = mutableListOf<Slide>()
        var buffer = mutableListOf<Paragraph>()
        var first = true
        var used = 0

        fun slideTitle() = if (first) section.title else section.title + CONTINUED

        fun emit() {
            if (buffer.isEmpty()) return
            slides.add(Slide(slideTitle(), buffer.toList()))
            first = false
            buffer = mutableListOf()
        }

        section.items.forEach { item ->
            when (item) {
                is SectionItem.Visual -> {
                    emit()
                    used = 0
                    slides.add(Slide(slideTitle(), emptyList(), item.picture))
                    first = false
                }
                is SectionItem.Text -> {
                    val paragraph = item.paragraph
                    val lines = lineCount(paragraph)
                    if (buffer.size >= MAX_BULLETS_PER_SLIDE ||
                        (buffer.isNotEmpty() && used + lines > MAX_LINES_PER_SLIDE)
                    ) {
                        emit()
                        used = 0
                        // A table that spills over repeats its header on the next slide.
                        paragraph.tableHeader?.let {
                            buffer.add(it)
                            used += lineCount(it)
                        }
                    }
                    buffer.add(paragraph)
                    used += lines
                }
            }
        }
        emit()
        return slides
    }

    /** Rough height of a paragraph in lines; long bullets would otherwise run off the slide. */
    private fun lineCount(paragraph: Paragraph): Int = 1 + paragraph.text.length / CHARS_PER_LINE

    /**
     * Splits text into pieces of at most [MAX_BULLET_CHARS], preferring sentence ends and
     * falling back to word borders so no word is cut in half.
     */
    private fun splitLongText(raw: String): List<String> {
        if (raw.length <= MAX_BULLET_CHARS) return listOf(raw)

        val parts = mutableListOf<String>()
        var start = 0
        while (start < raw.length) {
            val limit = start + MAX_BULLET_CHARS
            if (limit >= raw.length) {
                parts.add(raw.substring(start))
                break
            }
            val cut = findCut(raw, start, limit)
            parts.add(raw.substring(start, cut).trim())
            start = cut
            while (start < raw.length && raw[start].isWhitespace()) start++
        }
        return parts.filter { it.isNotEmpty() }.ifEmpty { listOf("") }
    }

    /** Best break position for the window [start, limit): sentence end, else a word border. */
    private fun findCut(raw: String, start: Int, limit: Int): Int {
        val minCut = start + MAX_BULLET_CHARS / 2
        for (index in limit - 1 downTo minCut) {
            when (raw[index]) {
                '.', '!', '?', '\n' -> return index + 1
            }
        }
        for (index in limit downTo minCut) {
            if (raw[index].isWhitespace()) return index
        }
        // Never between the two halves of an emoji.
        return if (raw[limit - 1].isHighSurrogate()) limit - 1 else limit
    }

    private fun contentTypes(slideCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        append("""<Default Extension="rels" """ +
            """ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        append("""<Default Extension="xml" ContentType="application/xml"/>""")
        append("""<Default Extension="png" ContentType="image/png"/>""")
        append("""<Default Extension="jpeg" ContentType="image/jpeg"/>""")
        append("""<Override PartName="/ppt/presentation.xml" """ +
            """ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
        append("""<Override PartName="/ppt/slideMasters/slideMaster1.xml" """ +
            """ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""")
        append("""<Override PartName="/ppt/slideLayouts/slideLayout1.xml" """ +
            """ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
        append("""<Override PartName="/ppt/theme/theme1.xml" """ +
            """ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""")
        repeat(slideCount) { index ->
            append("""<Override PartName="/ppt/slides/slide${index + 1}.xml" """ +
                """ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
        }
        append("</Types>")
    }

    private fun rootRels() =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" """ +
            """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" """ +
            """Target="ppt/presentation.xml"/></Relationships>"""

    private fun presentation(slideCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """)
        append("""xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """)
        append("""xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""")
        append("""<p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>""")
        append("<p:sldIdLst>")
        repeat(slideCount) { index ->
            append("""<p:sldId id="${256 + index}" r:id="rId${index + 2}"/>""")
        }
        append("</p:sldIdLst>")
        append("""<p:sldSz cx="$SLIDE_WIDTH" cy="$SLIDE_HEIGHT"/>""")
        append("""<p:notesSz cx="6858000" cy="9144000"/>""")
        append("</p:presentation>")
    }

    private fun presentationRels(slideCount: Int): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        append("""<Relationship Id="rId1" """ +
            """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" """ +
            """Target="slideMasters/slideMaster1.xml"/>""")
        repeat(slideCount) { index ->
            append("""<Relationship Id="rId${index + 2}" """ +
                """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" """ +
                """Target="slides/slide${index + 1}.xml"/>""")
        }
        append("</Relationships>")
    }

    private fun slideMasterRels() =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" """ +
            """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" """ +
            """Target="../slideLayouts/slideLayout1.xml"/>""" +
            """<Relationship Id="rId2" """ +
            """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" """ +
            """Target="../theme/theme1.xml"/></Relationships>"""

    private fun slideLayoutRels() =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" """ +
            """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" """ +
            """Target="../slideMasters/slideMaster1.xml"/></Relationships>"""

    private fun slideRels(mediaName: String?) = buildString {
        append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        append("""<Relationship Id="rId1" """ +
            """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" """ +
            """Target="../slideLayouts/slideLayout1.xml"/>""")
        if (mediaName != null) {
            append("""<Relationship Id="rId2" """ +
                """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" """ +
                """Target="../media/$mediaName"/>""")
        }
        append("</Relationships>")
    }

    /** Minimal but valid empty layout: only the required placeholder shapes. */
    private fun slideLayout() =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """ +
            """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """ +
            """xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" """ +
            """type="blank" preserve="1"><p:cSld name="빈 레이아웃"><p:spTree>""" +
            """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>""" +
            """<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/>""" +
            """<a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>""" +
            """</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"""

    private fun slideMaster() =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """ +
            """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """ +
            """xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""" +
            """<p:cSld><p:bg><p:bgRef idx="1001"><a:schemeClr val="bg1"/></p:bgRef></p:bg>""" +
            """<p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>""" +
            """<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/>""" +
            """<a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>""" +
            """</p:spTree></p:cSld>""" +
            """<p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" """ +
            """accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" """ +
            """hlink="hlink" folHlink="folHlink"/>""" +
            """<p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>""" +
            """</p:sldMaster>"""

    /** Office theme; the accent palette matches the app's blue branding. */
    private fun theme() =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """ +
            """name="DSK"><a:themeElements>""" +
            """<a:clrScheme name="DSK">""" +
            """<a:dk1><a:srgbClr val="1E293B"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>""" +
            """<a:dk2><a:srgbClr val="1E3A8A"/></a:dk2><a:lt2><a:srgbClr val="F1F5F9"/></a:lt2>""" +
            """<a:accent1><a:srgbClr val="2563EB"/></a:accent1><a:accent2><a:srgbClr val="0EA5E9"/></a:accent2>""" +
            """<a:accent3><a:srgbClr val="10B981"/></a:accent3><a:accent4><a:srgbClr val="F59E0B"/></a:accent4>""" +
            """<a:accent5><a:srgbClr val="EF4444"/></a:accent5><a:accent6><a:srgbClr val="8B5CF6"/></a:accent6>""" +
            """<a:hlink><a:srgbClr val="2563EB"/></a:hlink><a:folHlink><a:srgbClr val="7C3AED"/></a:folHlink>""" +
            """</a:clrScheme>""" +
            """<a:fontScheme name="DSK"><a:majorFont><a:latin typeface="Malgun Gothic"/>""" +
            """<a:ea typeface="Malgun Gothic"/><a:cs typeface=""/></a:majorFont>""" +
            """<a:minorFont><a:latin typeface="Malgun Gothic"/>""" +
            """<a:ea typeface="Malgun Gothic"/><a:cs typeface=""/></a:minorFont></a:fontScheme>""" +
            """<a:fmtScheme name="DSK"><a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/>""" +
            """</a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill>""" +
            """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>""" +
            """<a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln>""" +
            """<a:ln w="25400"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln>""" +
            """<a:ln w="38100"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>""" +
            """<a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle>""" +
            """<a:effectStyle><a:effectLst/></a:effectStyle>""" +
            """<a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>""" +
            """<a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill>""" +
            """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>""" +
            """<a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst>""" +
            """</a:fmtScheme></a:themeElements></a:theme>"""

    /** One slide: a title box plus either a bulleted content box or a centred picture. */
    private fun slideXml(slide: Slide): String {
        val titleBox = textBox(
            id = 2,
            name = "제목",
            x = 609600, y = 457200, cx = SLIDE_WIDTH - 1219200, cy = 914400,
            paragraphs = listOf(titleParagraph(slide.title)),
            anchor = "b"
        )

        val picture = slide.picture
        val content = if (picture == null) {
            textBox(
                id = 3,
                name = "내용",
                x = 609600, y = 1600200, cx = SLIDE_WIDTH - 1219200, cy = SLIDE_HEIGHT - 2057400,
                // PowerPoint repairs files whose text box has no paragraph at all.
                paragraphs = slide.paragraphs.map { bulletParagraph(it) }.ifEmpty { listOf("<a:p/>") },
                anchor = "t"
            )
        } else {
            pictureShape(3, picture) + textBox(
                id = 4,
                name = "설명",
                x = 609600, y = 5943600, cx = SLIDE_WIDTH - 1219200, cy = 457200,
                paragraphs = listOf(captionParagraph(picture.caption)),
                anchor = "t"
            )
        }

        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """ +
            """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """ +
            """xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""" +
            """<p:cSld><p:spTree>""" +
            """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>""" +
            """<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/>""" +
            """<a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>""" +
            titleBox + content +
            """</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"""
    }

    /** Fits the whole picture into the available area without changing its aspect ratio. */
    private fun pictureShape(id: Int, picture: Picture): String {
        val scale = minOf(
            PICTURE_WIDTH.toDouble() / picture.pixelWidth,
            PICTURE_HEIGHT.toDouble() / picture.pixelHeight
        )
        val width = (picture.pixelWidth * scale).toLong()
            .coerceIn(1L, PICTURE_WIDTH.toLong()).toInt()
        val height = (picture.pixelHeight * scale).toLong()
            .coerceIn(1L, PICTURE_HEIGHT.toLong()).toInt()
        val x = PICTURE_X + (PICTURE_WIDTH - width) / 2
        val y = PICTURE_Y + (PICTURE_HEIGHT - height) / 2

        return """<p:pic><p:nvPicPr>""" +
            """<p:cNvPr id="$id" name="그림" descr="${text(picture.caption)}"/>""" +
            """<p:cNvPicPr><a:picLocks noChangeAspect="1"/></p:cNvPicPr><p:nvPr/></p:nvPicPr>""" +
            """<p:blipFill><a:blip r:embed="rId2"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>""" +
            """<p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$width" cy="$height"/></a:xfrm>""" +
            """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>"""
    }

    /** Wraps paragraphs into a non-autofit text box shape. */
    private fun textBox(
        id: Int,
        name: String,
        x: Int,
        y: Int,
        cx: Int,
        cy: Int,
        paragraphs: List<String>,
        anchor: String
    ) = buildString {
        append("""<p:sp><p:nvSpPr><p:cNvPr id="$id" name="$name"/>""")
        append("""<p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>""")
        append("""<p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>""")
        append("""<a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/></p:spPr>""")
        append("""<p:txBody><a:bodyPr wrap="square" anchor="$anchor">""")
        append("""<a:normAutofit/></a:bodyPr><a:lstStyle/>""")
        paragraphs.forEach { append(it) }
        append("</p:txBody></p:sp>")
    }

    private fun titleParagraph(raw: String): String =
        """<a:p><a:pPr algn="l"/>""" +
            """<a:r><a:rPr lang="ko-KR" sz="3200" b="1">""" +
            """<a:solidFill><a:srgbClr val="1E3A8A"/></a:solidFill>""" +
            """<a:latin typeface="$BODY_FONT"/><a:ea typeface="$BODY_FONT"/></a:rPr>""" +
            """<a:t>${text(raw)}</a:t></a:r></a:p>"""

    private fun captionParagraph(raw: String): String =
        """<a:p><a:pPr algn="ctr"><a:buNone/></a:pPr>""" +
            """<a:r><a:rPr lang="ko-KR" sz="1200">""" +
            """<a:solidFill><a:srgbClr val="1E293B"/></a:solidFill>""" +
            """<a:latin typeface="$BODY_FONT"/><a:ea typeface="$BODY_FONT"/></a:rPr>""" +
            """<a:t>${text(raw)}</a:t></a:r></a:p>"""

    /** DrawingML fixes the child order: a:spcBef must precede a:buChar/a:buNone. */
    private fun bulletParagraph(paragraph: Paragraph): String {
        val size = if (paragraph.monospace) 1400 else 1800
        val font = if (paragraph.monospace) CODE_FONT else BODY_FONT
        val pPr = if (paragraph.monospace) {
            """<a:pPr marL="285750"><a:spcBef><a:spcPts val="300"/></a:spcBef>""" +
                """<a:buNone/></a:pPr>"""
        } else {
            """<a:pPr marL="${285750 * (paragraph.level.coerceIn(0, 6) + 1)}" indent="-285750"><a:spcBef><a:spcPts val="600"/></a:spcBef>""" +
                (if (paragraph.hasGlyph) """<a:buChar char="•"/></a:pPr>""" else """<a:buNone/></a:pPr>""")
        }
        return "<a:p>$pPr" +
            """<a:r><a:rPr lang="ko-KR" sz="$size">""" +
            """<a:solidFill><a:srgbClr val="1E293B"/></a:solidFill>""" +
            """<a:latin typeface="$font"/><a:ea typeface="$font"/></a:rPr>""" +
            """<a:t>${text(paragraph.text)}</a:t></a:r></a:p>"""
    }
}
