package com.dskapp.ui.components

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineMarkdownTest {

    private fun text(raw: String) = inlineAnnotated(raw).text

    @Test
    fun namesWithUnderscoresStayWhole() {
        assertEquals("max_output_tokens 와 snake_case", text("max_output_tokens 와 snake_case"))
        assertTrue(inlineAnnotated("max_output_tokens").spanStyles.isEmpty())
    }

    @Test
    fun multiplicationIsNotItalic() {
        assertEquals("2 * 3 * 4", text("2 * 3 * 4"))
    }

    @Test
    fun nestedEmphasis() {
        val result = inlineAnnotated("**굵게 *기울임* 끝**")
        assertEquals("굵게 기울임 끝", result.text)
        assertTrue(result.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.end == result.length })
        assertTrue(result.spanStyles.any { it.item.fontStyle == FontStyle.Italic })
    }

    @Test
    fun codeIsLiteral() {
        val result = inlineAnnotated("`a*b*c` 값")
        assertEquals("a*b*c 값", result.text)
        assertEquals(FontFamily.Monospace, result.spanStyles.single().item.fontFamily)
    }

    @Test
    fun linkAddressMayHoldParentheses() {
        assertEquals("문서 끝", text("[문서](https://ko.wikipedia.org/wiki/A_(B)) 끝"))
    }

    @Test
    fun unfinishedMarkersAreShownAsTyped() {
        listOf("**아직", "`코드", "[제목](http", "~~취소", "끝*", "[a]").forEach { assertEquals(it, text(it)) }
    }

    @Test(timeout = 5000)
    fun manyUnmatchedMarkersStayFast() {
        val raw = "[*_`~~**".repeat(20_000)
        assertTrue(text(raw).isNotEmpty())
    }
}
