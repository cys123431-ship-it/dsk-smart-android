package com.dskapp.data.document

import com.dskapp.data.work.WorkStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentCheckerTest {

    @Test
    fun emptySectionIsReported() {
        val problems = DocumentChecker.check(listOf(WorkStep(title = "서론", result = "  \n")), null)

        assertEquals(1, problems.size)
        assertEquals(0, problems.single().section)
        assertTrue(problems.single().text.contains("본문이 비어 있습니다"))
    }

    @Test
    fun sectionFarBelowWantedLengthIsReported() {
        val problems = DocumentChecker.check(
            listOf(WorkStep(title = "서론", result = "내용이 짧습니다.")),
            wantedLength = 1_000
        )

        assertEquals(1, problems.size)
        assertTrue(problems.single().text.contains("목표"))
        assertTrue(problems.single().text.contains("많이 짧습니다"))
    }

    @Test
    fun unclosedFenceIsReported() {
        val result = """
            ```kotlin
            fun main() {
                println("안녕")
        """.trimIndent()

        val problems = DocumentChecker.check(listOf(WorkStep(title = "코드", result = result)), null)

        assertEquals(1, problems.size)
        assertTrue(problems.single().text.contains("닫히지 않은 채 끝났습니다"))
    }

    @Test
    fun sentenceEndingAfterParticleIsReportedAsCutOff() {
        val result = "이 문장은 필요한 설명을 충분히 담고 있었지만 마지막 부분에서 갑자기 내용을"

        val problems = DocumentChecker.check(listOf(WorkStep(title = "본론", result = result)), null)

        assertEquals(1, problems.size)
        assertTrue(problems.single().text.contains("문장 중간에서 끊겼습니다"))
    }

    @Test
    fun completeSentencesTablesAndBulletListsHaveNoProblem() {
        val steps = listOf(
            WorkStep(title = "완결", result = "요청한 설명을 모두 마쳤습니다."),
            WorkStep(
                title = "표",
                result = "| 항목 | 내용 |\n| --- | --- |\n| 첫째 | 정상적으로 끝난 행 |"
            ),
            WorkStep(
                title = "목록",
                result = "- 첫 번째 항목\n- 두 번째 항목\n- 마지막 목록은 문장 부호 없이 끝나도 정상입니다"
            )
        )

        assertTrue(DocumentChecker.check(steps, null).isEmpty())
    }

    @Test
    fun missingNumbersAreFoundInOneLongAscendingList() {
        val result = (1..20)
            .filterNot { it == 7 || it == 13 }
            .joinToString("\n") { "$it. 번호 $it 항목입니다." }

        assertEquals(listOf(7, 13), DocumentChecker.missingNumbers(result))

        val problems = DocumentChecker.check(listOf(WorkStep(title = "연습 문제", result = result)), null)
        assertEquals(1, problems.size)
        assertTrue(problems.single().text.contains("7, 13번이 없습니다"))
    }

    @Test
    fun severalListsThatStartOverHaveNoMissingNumberProblem() {
        val result = """
            1. 첫 목록 첫 항목
            2. 첫 목록 둘째 항목
            3. 첫 목록 셋째 항목

            1. 둘째 목록 첫 항목
            2. 둘째 목록 둘째 항목
            3. 둘째 목록 셋째 항목

            1. 셋째 목록 첫 항목
            2. 셋째 목록 둘째 항목
        """.trimIndent()

        assertTrue(DocumentChecker.missingNumbers(result).isEmpty())
        assertTrue(DocumentChecker.check(listOf(WorkStep(title = "목록", result = result)), null).isEmpty())
    }

    @Test
    fun paragraphRepeatedInAnotherSectionIsReportedOnce() {
        val paragraph = "같은 문단을 다른 장에 반복하면 안 됩니다. ".repeat(4).trim()
        val steps = listOf(
            WorkStep(title = "서론", result = paragraph),
            WorkStep(title = "본론", result = paragraph)
        )

        val problems = DocumentChecker.check(steps, null)

        assertEquals(1, problems.size)
        assertEquals(1, problems.single().section)
        assertTrue(problems.single().text.contains("1장"))
        assertTrue(problems.single().text.contains("되풀이됩니다"))
    }

    @Test
    fun repeatedTableRowsAreNotTreatedAsRepeatedParagraphs() {
        val result = """
            | 항목 | 값 |
            | --- | --- |
            | 같은 행 | 1 |
            | 같은 행 | 1 |
            | 같은 행 | 1 |
        """.trimIndent()

        assertTrue(DocumentChecker.check(listOf(WorkStep(title = "표", result = result)), null).isEmpty())
    }
}
