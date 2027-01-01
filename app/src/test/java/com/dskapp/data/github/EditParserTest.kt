package com.dskapp.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditParserTest {

    @Test
    fun editWithTwoBlocksHasTwoParts() {
        val answer = """
            === EDIT src/Main.kt
            <<<<<<< SEARCH
            old one
            =======
            new one
            >>>>>>> REPLACE
            <<<<<<< SEARCH
            old two
            =======
            new two
            >>>>>>> REPLACE
        """.trimIndent()

        val edit = EditParser.parse(answer).single() as FileEdit.Replace
        assertEquals("src/Main.kt", edit.path)
        assertEquals(listOf("old one" to "new one", "old two" to "new two"), edit.parts)
    }

    @Test
    fun newFileWithAndWithoutCodeFence() {
        val fenced = """
            === NEW app/New.kt
            ```kotlin
            fun main() {}
            ```
            === END
        """.trimIndent()
        val fencedWrite = EditParser.parse(fenced).single() as FileEdit.Write
        assertEquals("app/New.kt", fencedWrite.path)
        assertEquals("fun main() {}\n", fencedWrite.text)

        val plain = """
            === NEW notes.txt
            hello
            world
            === END
        """.trimIndent()
        val plainWrite = EditParser.parse(plain).single() as FileEdit.Write
        assertEquals("notes.txt", plainWrite.path)
        assertEquals("hello\nworld\n", plainWrite.text)
    }

    @Test
    fun deleteIsParsed() {
        val edit = EditParser.parse("=== DELETE old.txt").single()
        assertTrue(edit is FileEdit.Delete)
        assertEquals("old.txt", edit.path)
    }

    @Test
    fun summaryIsReadAndTrimmed() {
        val answer = "앞부분\n<summary>  첫째 문장. 둘째 문장.  </summary>\n뒷부분"
        assertEquals("첫째 문장. 둘째 문장.", EditParser.summary(answer))
    }

    @Test
    fun textAroundBlocksIsIgnored() {
        val answer = "설명입니다.\n=== DELETE old.txt\n뒤에 남은 글"
        val edits = EditParser.parse(answer)
        assertEquals(1, edits.size)
        assertEquals("old.txt", edits[0].path)
    }

    @Test
    fun cutOffNewAndSearchThrow() {
        val newError = runCatching { EditParser.parse("=== NEW a.txt\nhello\n") }.exceptionOrNull()
        assertTrue(newError is IllegalArgumentException)
        assertTrue(newError?.message.orEmpty().contains("끝까지"))

        val searchError = runCatching {
            EditParser.parse("=== EDIT a.txt\n<<<<<<< SEARCH\nold\n=======\nnew\n")
        }.exceptionOrNull()
        assertTrue(searchError is IllegalArgumentException)
        assertTrue(searchError?.message.orEmpty().contains("끝까지"))
    }

    @Test
    fun applyRejectsMissingAndRepeatedSearch() {
        val missing = runCatching {
            EditParser.apply("abc\n", FileEdit.Replace("a.txt", listOf("zzz" to "y")))
        }.exceptionOrNull()
        assertTrue(missing is IllegalArgumentException)
        assertTrue(missing?.message.orEmpty().contains("찾지 못했습니다"))

        val twice = runCatching {
            EditParser.apply("a\na\n", FileEdit.Replace("a.txt", listOf("a" to "b")))
        }.exceptionOrNull()
        assertTrue(twice is IllegalArgumentException)
        assertTrue(twice?.message.orEmpty().contains("여러 군데"))
    }

    @Test
    fun crlfStaysAndReplacementIsLiteral() {
        val old = "a\r\nb\r\nc\r\n"
        val result = EditParser.apply(old, FileEdit.Replace("a.txt", listOf("b" to "B")))
        assertEquals("a\r\nB\r\nc\r\n", result)

        val replacement = "\$1\\\\d"
        val literal = EditParser.apply(
            "before\nafter\n",
            FileEdit.Replace("a.txt", listOf("after" to replacement))
        )
        assertEquals("before\n" + replacement + "\n", literal)
    }
}
