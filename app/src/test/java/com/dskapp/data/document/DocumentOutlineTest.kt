package com.dskapp.data.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class DocumentOutlineTest {

    @Test
    fun parseReadsJsonInsideProseAndFenceWithStringSections() {
        val parsed = DocumentOutline.parse(
            """
            요청한 목차입니다.
            ```json
            {
              "title": "조사 보고서",
              "sections": ["1. 서론", "제2장 본론", "3D 프린터"]
            }
            ```
            위 목차로 작성하겠습니다.
            """.trimIndent()
        )

        assertNotNull(parsed)
        assertEquals("조사 보고서", parsed?.title)
        assertEquals(listOf("서론", "본론", "3D 프린터"), parsed?.steps?.map { it.title })
    }

    @Test
    fun parseFallsBackToHeadingsWhenThereIsNoJson() {
        val parsed = DocumentOutline.parse(
            """
            # 환경 보고서
            ## 1. **서론** - 배경
            ## 제2장 본론: 현재 문제 분석
            3. 결론
            """.trimIndent()
        )

        assertNotNull(parsed)
        assertEquals("환경 보고서", parsed?.title)
        assertEquals(listOf("서론", "본론", "결론"), parsed?.steps?.map { it.title })
        assertEquals("현재 문제 분석", parsed?.steps?.get(1)?.brief)
    }

    @Test
    fun parseProblemsUsesZeroBasedIndexesAndDropsInvalidSections() {
        val problems = DocumentOutline.parseProblems(
            """
            {
              "problems": [
                {"section": 1, "problem": "첫 장이 비어 있습니다."},
                {"section": 3, "problem": "마지막 장이 너무 짧습니다."},
                {"section": 0, "problem": "범위 밖입니다."},
                {"section": 4, "problem": "없는 장입니다."},
                {"section": 2, "problem": "  "},
                {"problem": "장 번호가 없습니다."}
              ]
            }
            """.trimIndent(),
            sections = 3
        )

        assertEquals(
            listOf(
                DocumentOutline.Problem(0, "첫 장이 비어 있습니다."),
                DocumentOutline.Problem(2, "마지막 장이 너무 짧습니다.")
            ),
            problems
        )
    }
}
