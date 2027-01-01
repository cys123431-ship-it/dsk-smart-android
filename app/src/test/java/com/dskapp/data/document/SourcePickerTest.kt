package com.dskapp.data.document

import com.dskapp.data.ai.ModelRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePickerTest {

    private val filler = (1..400).joinToString("\n\n") { "$it 번째 문단은 날씨와 점심 이야기를 적은 평범한 글입니다. 특별한 내용은 없습니다." }
    private val needle = "고래의 이동 경로는 적도에서 시작해 북극해까지 이어지며 해마다 봄에 관찰됩니다."

    @Test
    fun shortSourcesStayWhole() {
        assertEquals(needle, SourcePicker.pick(needle, "아무거나", 6_000))
    }

    @Test
    fun theMatchingPassageIsFoundInALongSource() {
        val long = "문서의 시작입니다.\n\n$filler\n\n$needle\n\n$filler"
        val limit = 2_000
        assertTrue(SourcePicker.isTooLong(long, limit))
        val picked = SourcePicker.pick(long, "고래는 어디로 이동하는가", limit)
        assertTrue(needle in picked)
        assertTrue(picked.startsWith("문서의 시작입니다."))
        assertTrue("[… 생략 …]" in picked)
        assertTrue(ModelRouter.estimateTokens(picked) <= limit * 1.1)
    }

    @Test
    fun withoutAMatchTheWholeLengthIsSampled() {
        val picked = SourcePicker.pick(filler, "xyz", 2_000)
        assertTrue(picked.startsWith("1 번째"))
        assertTrue(Regex("(\\d+) 번째").findAll(picked).any { it.groupValues[1].toInt() > 250 })
    }
}
