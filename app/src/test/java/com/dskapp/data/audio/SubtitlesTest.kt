package com.dskapp.data.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlesTest {
    @Test
    fun srtTextIsExact() {
        val cues = listOf(
            Cue(0.0, 1.5, "안녕하세요."),
            Cue(62.25, 65.0, "두 번째입니다.")
        )
        val expected = "1\n" +
            "00:00:00,000 --> 00:00:01,500\n" +
            "안녕하세요.\n\n" +
            "2\n" +
            "00:01:02,250 --> 00:01:05,000\n" +
            "두 번째입니다."

        assertEquals(expected, Subtitles.srt(cues))
    }

    @Test
    fun parseSrtRestoresCues() {
        val cues = listOf(
            Cue(0.0, 1.25, "안녕하세요.\n반갑습니다.", "화자1"),
            Cue(61.0, 63.5, "같이 시작합니다.")
        )

        assertEquals(cues, Subtitles.parse(Subtitles.srt(cues)))
    }

    @Test
    fun parseVttToleratesFormattingAndRemovesMarkup() {
        val text = "\uFEFFWEBVTT\r\n\r\n" +
            "00:01.000 --> 00:03.500 align:start\r\n" +
            "<i>안녕</i>하세요.\r\n\r\n" +
            "7\r\n" +
            "00:00:04.000 --> 00:00:05,250\r\n" +
            "<b>다시</b> 만나요."

        assertEquals(
            listOf(
                Cue(1.0, 3.5, "안녕하세요."),
                Cue(4.0, 5.25, "다시 만나요.")
            ),
            Subtitles.parse(text)
        )
    }

    @Test
    fun tidyLimitsLinesAndDurationAndFixesOverlaps() {
        val cues = listOf(
            Cue(
                0.0,
                12.0,
                "첫 문장입니다. 둘째 문장은 조금 더 길어서 나뉘고, 마지막 문장도 이어집니다."
            ),
            Cue(10.0, 18.0, "뒤에 나오는 문장도 충분히 길어서 두 줄로 정리합니다.")
        )

        val result = Subtitles.tidy(cues)

        assertTrue(result.size >= 3)
        for (cue in result) {
            assertTrue(cue.end - cue.start <= 6.0 + 1.0e-6)
            val lines = cue.text.split('\n')
            assertTrue(lines.size <= 2)
            assertTrue(lines.all { it.length <= 42 })
        }
        for (i in 1 until result.size) {
            assertTrue(result[i - 1].end <= result[i].start + 1.0e-9)
        }
    }

    @Test
    fun shiftAndClockTimeFollowRules() {
        val shifted = Subtitles.shift(
            listOf(Cue(1.0, 2.0, "남김"), Cue(0.0, 1.0, "버림")),
            -1.5
        )

        assertEquals(listOf(Cue(0.0, 0.5, "남김")), shifted)
        assertEquals("1:02:03", Subtitles.time(3723.0))
        assertEquals("2:03", Subtitles.time(123.0))
    }

    @Test
    fun vttVoiceTagBecomesTheSpeaker() {
        val cue = Subtitles.parse("WEBVTT\n\n00:00.000 --> 00:01.000\n<v Alice>Hello</v>\n").single()

        assertEquals("Alice", cue.speaker)
        assertEquals("Hello", cue.text)
    }
}
