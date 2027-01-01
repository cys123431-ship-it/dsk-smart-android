package com.dskapp.data.export

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class ExportOptions(val tableOfContents: Boolean = false, val pageNumbers: Boolean = true)

/** Writes one document in any of the supported formats. */
object DocumentWriter {

    suspend fun write(
        target: File,
        title: String,
        markdown: String,
        format: ExportFormat,
        options: ExportOptions = ExportOptions()
    ): Unit = withContext(Dispatchers.IO) {
        val blocks = MarkdownParser.parse(markdown)
        when (format) {
            ExportFormat.MARKDOWN -> target.writeText(markdown)
            ExportFormat.TEXT -> target.writeText(PlainText.of(title, blocks))
            ExportFormat.WORD -> DocxWriter.write(target, title, blocks, options)
            ExportFormat.EXCEL -> XlsxWriter.write(target, title, blocks)
            ExportFormat.POWERPOINT -> PptxWriter.write(target, title, blocks)
            ExportFormat.PDF -> PdfWriter.write(target, title, blocks, options)
        }
        require(target.length() > 0) { "파일을 만들지 못했습니다." }
    }
}
