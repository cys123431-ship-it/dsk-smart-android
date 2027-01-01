package com.dskapp.data.export

import com.dskapp.data.export.XmlEscape.text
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

    /** A bullet/paragraph longer than this is split into several bullets, never cut. */
    private const val MAX_BULLET_CHARS = 500

    /** Suffix of a slide that continues a section which did not fit on one slide. */
    private const val CONTINUED = " (계속)"

    private const val BODY_FONT = "Malgun Gothic"
    private const val CODE_FONT = "Courier New"

    fun write(target: File, title: String, blocks: List<MdBlock>) {
        val slides = buildSlides(title, blocks)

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
            entries["ppt/slides/_rels/slide$number.xml.rels"] = slideRels()
        }

        OoxmlZip.write(target, entries)
    }

    /** One run of text on a slide; code keeps a monospace font and gets no bullet glyph. */
    private data class Paragraph(
        val text: String,
        val monospace: Boolean = false,
        /** Header of the table this row belongs to, repeated when the table continues. */
        val tableHeader: Paragraph? = null
    )

    /** title + paragraph lines for one slide. */
    private data class Slide(val title: String, val paragraphs: List<Paragraph>)

    /** Everything under one heading; may still need to be spread over several slides. */
    private data class Section(val title: String, val paragraphs: List<Paragraph>)


    private fun buildSlides(title: String, blocks: List<MdBlock>): List<Slide> {
        val sections = mutableListOf<Section>()
        var currentTitle = title
        var current = mutableListOf<Paragraph>()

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
                is MdBlock.Bullet -> block.items.forEach { item ->
                    addText(current, MarkdownParser.stripInline(item))
                }
                is MdBlock.Code -> current.addAll(codeParagraphs(block.code))
                is MdBlock.Table -> current.addAll(tableParagraphs(block))
                MdBlock.Rule -> Unit
            }
        }
        flush()

        // A chapter heading followed by its first section is a slide of its own; only the
        // document title before the first heading says nothing new.
        val used = sections.filter { it.paragraphs.isNotEmpty() || it.title != title }
        val source = if (used.isEmpty()) {
            listOf(Section(title, listOf(Paragraph("내용이 없습니다."))))
        } else {
            used
        }
        return source.flatMap { splitIntoSlides(it) }
    }

    private fun addText(target: MutableList<Paragraph>, raw: String) {
        splitLongText(raw).forEach { target.add(Paragraph(it)) }
    }

    /** Quote marks stay on the first and the last fragment of a split quote. */
    private fun addQuote(target: MutableList<Paragraph>, raw: String) {
        val parts = splitLongText(raw)
        parts.forEachIndexed { index, part ->
            val open = if (index == 0) "“" else ""
            val close = if (index == parts.lastIndex) "”" else ""
            target.add(Paragraph(open + part + close))
        }
    }

    /** Every line of the block becomes its own monospace line, so nothing is dropped. */
    private fun codeParagraphs(code: String): List<Paragraph> =
        code.split('\n').flatMap { line ->
            line.chunked(MAX_BULLET_CHARS).ifEmpty { listOf("") }.map { Paragraph(it, monospace = true) }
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

    /** Splits a section over as many slides as needed, repeating table headers. */
    private fun splitIntoSlides(section: Section): List<Slide> {
        if (section.paragraphs.isEmpty()) return listOf(Slide(section.title, emptyList()))

        val slides = mutableListOf<Slide>()
        var buffer = mutableListOf<Paragraph>()
        var first = true
        var used = 0

        fun emit() {
            if (buffer.isEmpty()) return
            val slideTitle = if (first) section.title else section.title + CONTINUED
            slides.add(Slide(slideTitle, buffer.toList()))
            first = false
            buffer = mutableListOf()
        }

        section.paragraphs.forEach { paragraph ->
            val lines = lineCount(paragraph)
            if (buffer.size >= MAX_BULLETS_PER_SLIDE || (buffer.isNotEmpty() && used + lines > MAX_LINES_PER_SLIDE)) {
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

    private fun slideRels() =
        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" """ +
            """Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" """ +
            """Target="../slideLayouts/slideLayout1.xml"/></Relationships>"""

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

    /** One slide: a title box plus a bulleted content box, drawn directly on a blank layout. */
    private fun slideXml(slide: Slide): String {
        val titleBox = textBox(
            id = 2,
            name = "제목",
            x = 609600, y = 457200, cx = SLIDE_WIDTH - 1219200, cy = 914400,
            paragraphs = listOf(titleParagraph(slide.title)),
            anchor = "b"
        )

        val bodyBox = textBox(
            id = 3,
            name = "내용",
            x = 609600, y = 1600200, cx = SLIDE_WIDTH - 1219200, cy = SLIDE_HEIGHT - 2057400,
            // PowerPoint repairs files whose text box has no paragraph at all.
            paragraphs = slide.paragraphs.map { bulletParagraph(it) }.ifEmpty { listOf("<a:p/>") },
            anchor = "t"
        )

        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """ +
            """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """ +
            """xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""" +
            """<p:cSld><p:spTree>""" +
            """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>""" +
            """<p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/>""" +
            """<a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>""" +
            titleBox + bodyBox +
            """</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"""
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

    /** DrawingML fixes the child order: a:spcBef must precede a:buChar/a:buNone. */
    private fun bulletParagraph(paragraph: Paragraph): String {
        val size = if (paragraph.monospace) 1400 else 1800
        val font = if (paragraph.monospace) CODE_FONT else BODY_FONT
        val pPr = if (paragraph.monospace) {
            """<a:pPr marL="285750"><a:spcBef><a:spcPts val="300"/></a:spcBef>""" +
                """<a:buNone/></a:pPr>"""
        } else {
            """<a:pPr marL="285750" indent="-285750"><a:spcBef><a:spcPts val="600"/></a:spcBef>""" +
                """<a:buChar char="•"/></a:pPr>"""
        }
        return "<a:p>$pPr" +
            """<a:r><a:rPr lang="ko-KR" sz="$size">""" +
            """<a:solidFill><a:srgbClr val="1E293B"/></a:solidFill>""" +
            """<a:latin typeface="$font"/><a:ea typeface="$font"/></a:rPr>""" +
            """<a:t>${text(paragraph.text)}</a:t></a:r></a:p>"""
    }
}

