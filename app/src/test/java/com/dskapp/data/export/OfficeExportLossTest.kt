package com.dskapp.data.export

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Guards against silent truncation in the Office writers: every line of a long code block,
 * every row of a long table and the full text of a long bullet must survive the export.
 */
class OfficeExportLossTest {

    private val tempFiles = mutableListOf<File>()

    @After
    fun deleteTempFiles() {
        tempFiles.forEach { it.delete() }
    }

    @Test
    fun codeBlockKeepsEveryLine() {
        val lines = (1..60).map { "val line%02d = %d".format(it, it) }
        val markdown = "## 코드\n```kotlin\n${lines.joinToString("\n")}\n```"

        val xml = pptxXml(markdown)

        lines.forEach { line -> assertTrue("missing code line: $line", xml.contains(line)) }
        assertTrue("code must stay monospace", xml.contains("typeface=\"Courier New\""))
        assertTrue("code must continue on further slides", xml.contains("코드 (계속)"))
    }

    @Test
    fun tableKeepsEveryRowAndRepeatsHeader() {
        val rows = (1..30).map { "| 항목%02d | 값%02d |".format(it, it) }
        val markdown = "## 표\n| 이름 | 값 |\n| --- | --- |\n" + rows.joinToString("\n")

        val xml = pptxXml(markdown)

        (1..30).forEach { number ->
            val expected = "항목%02d | 값%02d".format(number, number)
            assertTrue("missing table row: $expected", xml.contains(expected))
        }
        val headerCount = countOccurrences(xml, "표: 이름 | 값")
        assertTrue("table header repeated only $headerCount times", headerCount >= 2)
        assertTrue("table must continue on further slides", xml.contains("표 (계속)"))
    }

    @Test
    fun longBulletIsSplitWithoutLosingText() {
        val words = (1..300).map { "단어%04d".format(it) }
        val markdown = "## 목록\n- ${words.joinToString(" ")}"

        val xml = pptxXml(markdown)

        words.forEach { word -> assertTrue("missing word: $word", xml.contains(word)) }
        val bullets = countOccurrences(xml, "<a:buChar char=\"•\"/>")
        assertTrue("long bullet was not split, bullets=$bullets", bullets >= 4)
    }

    @Test
    fun bulletPropertiesKeepSchemaOrder() {
        val markdown = "## 할 일\n- 첫째 항목\n- 둘째 항목"

        val xml = pptxXml(markdown)

        val properties = Regex("<a:pPr[^>]*>.*?</a:pPr>")
            .findAll(xml)
            .map { it.value }
            .filter { it.contains("a:buChar") }
            .toList()
        assertTrue("no bullet properties found", properties.isNotEmpty())
        properties.forEach { pPr ->
            val spacing = pPr.indexOf("<a:spcBef>")
            val bullet = pPr.indexOf("<a:buChar")
            assertTrue("spcBef must come before buChar: $pPr", spacing in 0 until bullet)
        }
    }

    @Test
    fun sheetNamesDifferIgnoringCase() {
        val markdown = "| Data | 값 |\n| --- | --- |\n| 가 | 1 |\n\n" +
            "| data | 값 |\n| --- | --- |\n| 나 | 2 |"

        val workbook = workbookXml(markdown)

        val names = Regex("<sheet name=\"([^\"]*)\"")
            .findAll(workbook)
            .map { it.groupValues[1] }
            .toList()
        assertEquals(3, names.size)
        assertEquals(
            "sheet names collide ignoring case: $names",
            names.size,
            names.map { it.lowercase() }.toSet().size
        )

        val tableNames = names.drop(1)
        assertEquals(2, tableNames.size)
        assertTrue(tableNames[0].lowercase() != tableNames[1].lowercase())

        val invalid = Regex("[:\\\\/?*\\[\\]]")
        names.forEach { name ->
            assertTrue("sheet name too long: $name", name.length <= 31)
            assertFalse("sheet name has forbidden chars: $name", invalid.containsMatchIn(name))
        }
    }

    @Test
    fun longCodeLineAndTableRowAreSpreadOverSlides() {
        val code = (1..400).joinToString("") { "k%04d".format(it) }
        val cell = (1..300).joinToString(" ") { "셀%04d".format(it) }
        val slides = pptxSlides("```\n$code\n```\n\n| A |\n|---|\n| $cell |\n")
        val all = slides.joinToString("")

        assertTrue("slides=${slides.size}", slides.size >= 4)
        (1..300).forEach { assertTrue("셀 $it", all.contains("셀%04d".format(it))) }
        assertEquals(code, Regex("<a:t>([^<]*)</a:t>").findAll(all).map { it.groupValues[1] }.filter { it.startsWith("k0") || "k0" in it }.joinToString(""))
    }

    @Test
    fun chapterHeadingAndLongHeadingAreKept() {
        val long = (1..40).joinToString(" ") { "제목%02d".format(it) }
        val xml = pptxXml("# 첫째 장\n## 첫 절\n내용\n## $long\n끝\n")
        assertTrue(xml.contains("첫째 장"))
        assertTrue(xml.contains("제목40"))
    }

    private fun pptxXml(markdown: String): String = pptxSlides(markdown).joinToString("\n")

    private fun pptxSlides(markdown: String): List<String> {
        val file = newTempFile("pptx")
        PptxWriter.write(file, "보고서", MarkdownParser.parse(markdown))
        return readEntries(file)
            .filterKeys { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
            .toSortedMap(compareBy({ it.length }, { it }))
            .values
            .toList()
    }

    private fun workbookXml(markdown: String): String {
        val file = newTempFile("xlsx")
        XlsxWriter.write(file, "보고서", MarkdownParser.parse(markdown))
        return readEntries(file)["xl/workbook.xml"] ?: error("workbook part is missing")
    }

    private fun newTempFile(extension: String): File {
        val file = File.createTempFile("office-export-", ".$extension")
        tempFiles.add(file)
        return file
    }

    private fun readEntries(file: File): Map<String, String> {
        val result = linkedMapOf<String, String>()
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                result[entry.name] = bytes.toString(Charsets.UTF_8)
            }
        }
        return result
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var index = haystack.indexOf(needle)
        while (index >= 0) {
            count++
            index = haystack.indexOf(needle, index + needle.length)
        }
        return count
    }

    @Test
    fun numberedAndNestedItemsKeepNumberAndIndent() {
        val xml = pptxXml("## 순서\n3. 셋째\n4. 넷째\n\n- 위\n  - 아래")

        assertTrue(xml.contains("3. 셋째"))
        assertTrue(xml.contains("4. 넷째"))
        val nested = Regex("<a:p>(?:(?!</a:p>).)*아래").find(xml)!!.value
        assertTrue(nested, nested.contains("marL=\"571500\""))
    }

    @Test
    fun emojiAtTheCutOfALongCodeLineSurvives() {
        val xml = pptxXml("## 코드\n```\n" + "a".repeat(499) + "😀" + "b".repeat(20) + "\n```")

        assertTrue(xml.contains("😀"))
    }

    @Test
    fun wordPropertiesKeepSchemaOrder() {
        val file = newTempFile("docx")
        DocxWriter.write(file, "보고서", MarkdownParser.parse("# 제목\n\n> 인용"))
        val xml = readEntries(file).values.joinToString("\n")

        assertFalse("color comes before sz", Regex("<w:sz [^>]*/><w:color ").containsMatchIn(xml))
        assertFalse("pBdr comes before ind", Regex("<w:ind [^>]*/><w:pBdr>").containsMatchIn(xml))
    }
}
