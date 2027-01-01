package com.dskapp.data.export

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownParserMoreTest {

    @Test
    fun ruleEndsParagraphWithoutBlankLine() {
        val blocks = MarkdownParser.parse("첫 줄\n둘째 줄\n---\n다음 문단")

        assertEquals(
            listOf(
                MdBlock.Paragraph("첫 줄 둘째 줄"),
                MdBlock.Rule,
                MdBlock.Paragraph("다음 문단")
            ),
            blocks
        )
    }

    @Test
    fun ruleUnderSingleLineStaysRule() {
        val blocks = MarkdownParser.parse("한 줄짜리 문장\n---")

        assertEquals(2, blocks.size)
        assertEquals(MdBlock.Paragraph("한 줄짜리 문장"), blocks[0])
        assertEquals(MdBlock.Rule, blocks[1])
    }

    @Test
    fun starRuleEndsParagraphWithoutBlankLine() {
        val blocks = MarkdownParser.parse("문장\n* * *\n끝 문단")

        assertEquals(
            listOf(MdBlock.Paragraph("문장"), MdBlock.Rule, MdBlock.Paragraph("끝 문단")),
            blocks
        )
    }

    @Test
    fun tableEndsParagraphWithoutBlankLine() {
        val blocks = MarkdownParser.parse("표를 소개합니다\n| 이름 | 값 |\n| --- | --- |\n| 사과 | 3 |")

        assertEquals(
            listOf(
                MdBlock.Paragraph("표를 소개합니다"),
                MdBlock.Table(
                    header = listOf("이름", "값"),
                    rows = listOf(listOf("사과", "3"))
                )
            ),
            blocks
        )
    }

    @Test
    fun pipeTextWithoutSeparatorStaysInParagraph() {
        val blocks = MarkdownParser.parse("값은 a | b 이다\n계속 이어지는 줄")

        assertEquals(listOf(MdBlock.Paragraph("값은 a | b 이다 계속 이어지는 줄")), blocks)
    }

    @Test
    fun unclosedCodeBlockKeepsAllLines() {
        val blocks = MarkdownParser.parse("```kotlin\nval a = 1\nval b = 2")

        assertEquals(1, blocks.size)
        val code = blocks[0] as MdBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals("val a = 1\nval b = 2", code.code)
    }

    @Test
    fun unclosedCodeBlockKeepsBlankLinesInside() {
        val blocks = MarkdownParser.parse("```\n첫 줄\n\n셋째 줄")

        assertEquals(listOf(MdBlock.Code("", "첫 줄\n\n셋째 줄")), blocks)
    }

    @Test
    fun closedCodeBlockKeepsFollowingText() {
        val blocks = MarkdownParser.parse("```\n코드\n```\n본문\n---")

        assertEquals(
            listOf(MdBlock.Code("", "코드"), MdBlock.Paragraph("본문"), MdBlock.Rule),
            blocks
        )
    }

    @Test
    fun ruleAfterBlankLineIsStillRule() {
        val blocks = MarkdownParser.parse("문단\n\n---\n\n다른 문단")

        assertEquals(
            listOf(MdBlock.Paragraph("문단"), MdBlock.Rule, MdBlock.Paragraph("다른 문단")),
            blocks
        )
    }
}
