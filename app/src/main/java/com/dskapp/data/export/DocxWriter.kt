package com.dskapp.data.export

import com.dskapp.data.export.XmlEscape.text
import java.io.File
import java.util.concurrent.CancellationException

/**
 * Generates a valid .docx (WordprocessingML) from parsed markdown blocks.
 *
 * Headings become styled paragraphs, bullets become indented list paragraphs, code becomes
 * a shaded monospace block, and tables become real Word tables.
 */
object DocxWriter {

    fun write(target: File, title: String, blocks: List<MdBlock>, options: ExportOptions = ExportOptions()) {
        val context = RenderContext(options)
        val documentXml = document(title, blocks, context)
        val entries = linkedMapOf(
            "[Content_Types].xml" to contentTypes(context),
            "_rels/.rels" to rootRels(),
            "word/document.xml" to documentXml,
            "word/styles.xml" to styles()
        )
        if (options.pageNumbers) {
            entries["word/footer1.xml"] = footer()
        }
        entries["word/_rels/document.xml.rels"] = documentRels(context)

        val binary = linkedMapOf<String, ByteArray>()
        context.media.forEach { part -> binary[part.path] = part.bytes }
        OoxmlZip.write(target, entries, binary)
    }

    private data class HeadingEntry(val id: Int, val level: Int, val text: String)

    private class MediaPart(
        val path: String,
        val fileName: String,
        val relationshipId: String,
        val bytes: ByteArray,
        val extension: String
    )

    private class RenderContext(val options: ExportOptions) {
        val media = mutableListOf<MediaPart>()
        private var nextRelationshipId = if (options.pageNumbers) 3 else 2
        private var nextDrawingId = 1

        fun addMedia(bytes: ByteArray, extension: String): MediaPart {
            val number = media.size + 1
            val fileName = "image$number.$extension"
            val part = MediaPart(
                path = "word/media/$fileName",
                fileName = fileName,
                relationshipId = "rId${nextRelationshipId++}",
                bytes = bytes,
                extension = extension
            )
            media.add(part)
            return part
        }

        fun nextDrawingId(): Int = nextDrawingId++
    }

    private fun contentTypes(context: RenderContext): String {
        val mediaDefaults = context.media
            .map { it.extension }
            .distinct()
            .sorted()
            .joinToString("\n  ") { extension ->
                val contentType = if (extension == "jpg") "image/jpeg" else "image/png"
                """<Default Extension="$extension" ContentType="$contentType"/>"""
            }
        val footerOverride = if (context.options.pageNumbers) {
            """<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>"""
        } else {
            ""
        }

        return """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              $mediaDefaults
              <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
              <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
              $footerOverride
            </Types>
        """.trimIndent()
    }

    private fun rootRels() = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
        </Relationships>
    """.trimIndent()

    private fun documentRels(context: RenderContext): String {
        val footerRelationship = if (context.options.pageNumbers) {
            """<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>"""
        } else {
            ""
        }
        val mediaRelationships = context.media.joinToString("\n  ") { part ->
            """<Relationship Id="${part.relationshipId}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/${part.fileName}"/>"""
        }

        return """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
              $footerRelationship
              $mediaRelationships
            </Relationships>
        """.trimIndent()
    }

    private fun document(title: String, blocks: List<MdBlock>, context: RenderContext): String {
        val body = StringBuilder()
        val effectiveBlocks = if (blocks.firstOrNull() !is MdBlock.Heading) {
            listOf(MdBlock.Heading(1, title)) + blocks
        } else {
            blocks
        }
        val tocEntries = mutableListOf<HeadingEntry>()
        if (context.options.tableOfContents) {
            effectiveBlocks.forEach { block ->
                if (block is MdBlock.Heading && block.level in 1..3) {
                    tocEntries.add(
                        HeadingEntry(
                            id = tocEntries.size + 1,
                            level = block.level,
                            text = MarkdownParser.stripInline(block.text)
                        )
                    )
                }
            }
        }

        var tocEntryIndex = 0
        effectiveBlocks.forEachIndexed { index, block ->
            when (block) {
                is MdBlock.Heading -> {
                    val bookmarkId = if (context.options.tableOfContents && block.level in 1..3) {
                        tocEntries[tocEntryIndex++].id
                    } else {
                        null
                    }
                    body.append(headingParagraph(block.level, block.text, bookmarkId))
                }
                is MdBlock.Paragraph -> body.append(textParagraph(block.text))
                is MdBlock.Quote -> body.append(quoteParagraph(block.text))
                is MdBlock.Bullet -> block.items.forEachIndexed { i, item ->
                    body.append(listParagraph(item, block.ordered, block.start + i, block.level))
                }
                is MdBlock.Code -> body.append(codeParagraph(block))
                is MdBlock.Table -> body.append(table(block))
                is MdBlock.Image -> {
                    val bytes = ignorePictureFailures { ExportImages.bytes(block) }
                    val picture = bytes?.let { pictureParagraph(block.alt, it, context) }
                    body.append(picture ?: missingPictureParagraph(block.alt))
                }
                is MdBlock.Chart -> {
                    val bytes = ignorePictureFailures { ChartRenderer.png(block.chart) }
                    val picture = bytes?.let { pictureParagraph(block.chart.title, it, context) }
                    body.append(picture ?: table(block.chart.asTable()))
                }
                MdBlock.Rule -> body.append(ruleParagraph())
            }

            if (context.options.tableOfContents && index == 0) {
                body.append(tableOfContents(tocEntries))
            }
        }

        val footerReference = if (context.options.pageNumbers) {
            """<w:footerReference w:type="default" r:id="rId2"/>"""
        } else {
            ""
        }

        return """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
              <w:body>
                $body
                <w:sectPr>
                  $footerReference
                  <w:pgSz w:w="11906" w:h="16838"/>
                  <w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134"/>
                </w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()
    }

    private fun tableOfContents(entries: List<HeadingEntry>): String = buildString {
        append(headingParagraph(1, "목차", null))
        append("<w:p><w:r><w:fldChar w:fldCharType=\"begin\"/></w:r>")
        append("""<w:r><w:instrText xml:space="preserve"> TOC \o "1-3" \h \z \u </w:instrText></w:r>""")
        append("<w:r><w:fldChar w:fldCharType=\"separate\"/></w:r></w:p>")

        // The field result is readable even before Word refreshes the TOC.
        entries.forEach { entry ->
            val indent = (entry.level - 1) * 284
            append("<w:p><w:pPr><w:ind w:left=\"$indent\"/></w:pPr>")
            append("<w:hyperlink w:anchor=\"${bookmarkName(entry.id)}\" w:history=\"1\">")
            append("<w:r><w:t xml:space=\"preserve\">${text(entry.text)}</w:t></w:r>")
            append("</w:hyperlink></w:p>")
        }
        append("<w:p><w:r><w:fldChar w:fldCharType=\"end\"/></w:r></w:p>")
        append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
    }

    private fun bookmarkName(id: Int): String = "_TocExport$id"

    private fun headingParagraph(level: Int, raw: String, bookmarkId: Int? = null): String {
        val style = "Heading${level.coerceIn(1, 4)}"
        val start = if (bookmarkId == null) {
            ""
        } else {
            """<w:bookmarkStart w:id="$bookmarkId" w:name="${bookmarkName(bookmarkId)}"/>"""
        }
        val end = if (bookmarkId == null) "" else """<w:bookmarkEnd w:id="$bookmarkId"/>"""
        return """<w:p><w:pPr><w:pStyle w:val="$style"/></w:pPr>""" +
            start +
            """<w:r><w:t xml:space="preserve">${text(MarkdownParser.stripInline(raw))}</w:t></w:r>""" +
            end +
            "</w:p>"
    }

    private fun textParagraph(raw: String): String =
        """<w:p><w:r><w:t xml:space="preserve">${text(MarkdownParser.stripInline(raw))}</w:t></w:r></w:p>"""

    private fun quoteParagraph(raw: String): String =
        """<w:p><w:pPr><w:pBdr>""" +
            """<w:left w:val="single" w:sz="12" w:space="8" w:color="CBD5E1"/></w:pBdr><w:ind w:left="567"/></w:pPr>""" +
            """<w:r><w:rPr><w:i/><w:color w:val="475569"/></w:rPr>""" +
            """<w:t xml:space="preserve">${text(MarkdownParser.stripInline(raw))}</w:t></w:r></w:p>"""

    private fun listParagraph(raw: String, ordered: Boolean, number: Int, level: Int): String {
        val marker = if (ordered) "$number." else "•"
        return """<w:p><w:pPr><w:ind w:left="${567 + 400 * level}" w:hanging="284"/></w:pPr>""" +
            """<w:r><w:t xml:space="preserve">$marker </w:t></w:r>""" +
            """<w:r><w:t xml:space="preserve">${text(MarkdownParser.stripInline(raw))}</w:t></w:r></w:p>"""
    }

    private fun codeParagraph(block: MdBlock.Code): String {
        val lines = block.code.split('\n')
        val runs = lines.mapIndexed { index, line ->
            val breakTag = if (index < lines.lastIndex) "<w:br/>" else ""
            """<w:r><w:rPr><w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/>""" +
                """<w:sz w:val="18"/></w:rPr><w:t xml:space="preserve">${text(line)}</w:t>$breakTag</w:r>"""
        }.joinToString("")

        return """<w:p><w:pPr><w:shd w:val="clear" w:fill="F1F5F9"/></w:pPr>$runs</w:p>"""
    }

    private fun ruleParagraph(): String =
        """<w:p><w:pPr><w:pBdr><w:bottom w:val="single" w:sz="6" w:space="1" w:color="CBD5E1"/>""" +
            """</w:pBdr></w:pPr></w:p>"""

    private fun missingPictureParagraph(alt: String): String =
        """<w:p><w:r><w:t xml:space="preserve">${text("[그림: $alt]")}</w:t></w:r></w:p>"""

    private fun pictureParagraph(alt: String, bytes: ByteArray, context: RenderContext): String? {
        val extension = imageExtension(bytes) ?: return null
        val size = ignorePictureFailures { ExportImages.size(bytes) } ?: return null
        val pixelWidth = size.first
        val pixelHeight = size.second
        if (pixelWidth <= 0 || pixelHeight <= 0) return null

        val baseWidth = pixelWidth * EMU_PER_PIXEL
        val baseHeight = pixelHeight * EMU_PER_PIXEL
        val scale = minOf(
            1.0,
            MAX_PICTURE_WIDTH.toDouble() / baseWidth.toDouble(),
            MAX_PICTURE_HEIGHT.toDouble() / baseHeight.toDouble()
        )
        val width = (baseWidth * scale).toLong().coerceIn(1L, MAX_PICTURE_WIDTH)
        val height = (baseHeight * scale).toLong().coerceIn(1L, MAX_PICTURE_HEIGHT)
        val media = context.addMedia(bytes, extension)
        val drawingId = context.nextDrawingId()
        val escapedAlt = text(alt)

        return buildString {
            append("<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr><w:r><w:drawing>")
            append("<wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">")
            append("<wp:extent cx=\"$width\" cy=\"$height\"/>")
            append("<wp:effectExtent l=\"0\" t=\"0\" r=\"0\" b=\"0\"/>")
            append("<wp:docPr id=\"$drawingId\" name=\"${media.fileName}\" descr=\"$escapedAlt\"/>")
            append("<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>")
            append("<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
            append("<pic:pic><pic:nvPicPr>")
            append("<pic:cNvPr id=\"$drawingId\" name=\"${media.fileName}\" descr=\"$escapedAlt\"/>")
            append("<pic:cNvPicPr/></pic:nvPicPr>")
            append("<pic:blipFill><a:blip r:embed=\"${media.relationshipId}\"/>")
            append("<a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
            append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$width\" cy=\"$height\"/></a:xfrm>")
            append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>")
            append("</pic:pic></a:graphicData></a:graphic></wp:inline>")
            append("</w:drawing></w:r></w:p>")
            append("<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr>")
            append("<w:r><w:rPr><w:color w:val=\"64748B\"/><w:sz w:val=\"18\"/></w:rPr>")
            append("<w:t xml:space=\"preserve\">$escapedAlt</w:t></w:r></w:p>")
        }
    }

    private fun imageExtension(bytes: ByteArray): String? = when {
        bytes.hasPrefix(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "png"
        bytes.hasPrefix(0xFF, 0xD8, 0xFF) -> "jpg"
        else -> null
    }

    private fun ByteArray.hasPrefix(vararg prefix: Int): Boolean =
        size >= prefix.size && prefix.indices.all { (this[it].toInt() and 0xFF) == prefix[it] }

    private fun <T> ignorePictureFailures(block: () -> T): T? {
        return try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A broken picture must not discard the rest of the document.
            null
        }
    }

    private fun footer(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:p>
            <w:pPr><w:jc w:val="center"/></w:pPr>
            <w:r><w:fldChar w:fldCharType="begin"/></w:r>
            <w:r><w:instrText xml:space="preserve"> PAGE </w:instrText></w:r>
            <w:r><w:fldChar w:fldCharType="separate"/></w:r>
            <w:r><w:t>1</w:t></w:r>
            <w:r><w:fldChar w:fldCharType="end"/></w:r>
          </w:p>
        </w:ftr>
    """.trimIndent()

    private fun table(block: MdBlock.Table): String {
        val builder = StringBuilder()
        builder.append("""<w:tbl><w:tblPr><w:tblStyle w:val="TableGrid"/>""")
        builder.append("""<w:tblW w:w="5000" w:type="pct"/><w:tblBorders>""")
        builder.append("""<w:top w:val="single" w:sz="4" w:color="CBD5E1"/>""")
        builder.append("""<w:left w:val="single" w:sz="4" w:color="CBD5E1"/>""")
        builder.append("""<w:bottom w:val="single" w:sz="4" w:color="CBD5E1"/>""")
        builder.append("""<w:right w:val="single" w:sz="4" w:color="CBD5E1"/>""")
        builder.append("""<w:insideH w:val="single" w:sz="4" w:color="CBD5E1"/>""")
        builder.append("""<w:insideV w:val="single" w:sz="4" w:color="CBD5E1"/>""")
        builder.append("""</w:tblBorders></w:tblPr>""")

        fun row(cells: List<String>, header: Boolean) {
            builder.append("<w:tr>")
            cells.forEach { cell ->
                val shading = if (header) """<w:shd w:val="clear" w:fill="E2E8F0"/>""" else ""
                val bold = if (header) "<w:b/>" else ""
                builder.append("<w:tc><w:tcPr>$shading</w:tcPr>")
                builder.append("<w:p><w:r><w:rPr>$bold</w:rPr>")
                builder.append("<w:t xml:space=\"preserve\">")
                builder.append(text(MarkdownParser.stripInline(cell)))
                builder.append("</w:t></w:r></w:p></w:tc>")
            }
            builder.append("</w:tr>")
        }

        row(block.header, header = true)
        block.rows.forEach { row(it, header = false) }
        builder.append("</w:tbl>")
        // A table must be followed by a paragraph or Word reports a repair prompt.
        builder.append("<w:p/>")
        return builder.toString()
    }

    /** Style definitions referenced by the body (headings, table grid). */
    private fun styles(): String {
        fun headingStyle(level: Int, size: Int, color: String) = buildString {
            append("""<w:style w:type="paragraph" w:styleId="Heading$level">""")
            append("""<w:name w:val="heading $level"/><w:basedOn w:val="Normal"/>""")
            append("""<w:next w:val="Normal"/><w:uiPriority w:val="9"/><w:qFormat/>""")
            append("""<w:pPr><w:keepNext/>""")
            append("""<w:spacing w:before="240" w:after="120"/>""")
            append("""<w:outlineLvl w:val="${level - 1}"/></w:pPr>""")
            append("""<w:rPr><w:b/><w:color w:val="$color"/><w:sz w:val="$size"/></w:rPr>""")
            append("</w:style>")
        }

        return """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:docDefaults>
                <w:rPrDefault><w:rPr>
                  <w:rFonts w:ascii="Malgun Gothic" w:hAnsi="Malgun Gothic" w:eastAsia="Malgun Gothic"/>
                  <w:sz w:val="22"/>
                </w:rPr></w:rPrDefault>
                <w:pPrDefault><w:pPr>
                  <w:spacing w:after="120" w:line="300" w:lineRule="auto"/>
                </w:pPr></w:pPrDefault>
              </w:docDefaults>
              <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
              ${headingStyle(1, 36, "1E3A8A")}
              ${headingStyle(2, 30, "1E40AF")}
              ${headingStyle(3, 26, "1D4ED8")}
              ${headingStyle(4, 24, "1D4ED8")}
              <w:style w:type="table" w:styleId="TableGrid">
                <w:name w:val="Table Grid"/>
                <w:tblPr><w:tblCellMar>
                  <w:top w:w="60" w:type="dxa"/><w:left w:w="90" w:type="dxa"/>
                  <w:bottom w:w="60" w:type="dxa"/><w:right w:w="90" w:type="dxa"/>
                </w:tblCellMar></w:tblPr>
              </w:style>
            </w:styles>
        """.trimIndent()
    }

    private const val EMU_PER_PIXEL = 9_525L
    private const val MAX_PICTURE_WIDTH = 5_400_000L
    private const val MAX_PICTURE_HEIGHT = 7_200_000L
}
