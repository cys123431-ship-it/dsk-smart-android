package com.dskapp.data.audio

import com.dskapp.data.video.Clip
import com.dskapp.data.video.VideoHandler
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPlanTest {

    @Test
    fun longTextsAreCutAtSentencesAndLoseNothing() {
        val text = (1..60).joinToString(" ") { "이것은 $it 번째 문장입니다." } + "\n\n마지막 문단입니다."
        val pieces = Speaker.pieces(text, 120)
        assertTrue(pieces.all { it.length <= 120 })
        assertTrue(pieces.all { it.endsWith(".") })
        assertEquals(text.filterNot(Char::isWhitespace), pieces.joinToString("").filterNot(Char::isWhitespace))
        assertEquals(emptyList<String>(), Speaker.pieces("  \n\n "))
    }

    @Test
    fun aSentenceLongerThanOnePieceIsCut() {
        val pieces = Speaker.pieces("가".repeat(250), 100)
        assertTrue(pieces.all { it.length <= 100 })
        assertEquals(250, pieces.sumOf { it.length })
    }

    @Test
    fun editPlansKeepWhatIsKnownAndDropTheRest() {
        assertEquals(
            listOf(AudioEdit.Keep(listOf(Span(3.0, 9.5))), AudioEdit.Normalize, AudioEdit.Speed(1.25)),
            AudioHandler.parseEdits(
                """이렇게 고칩니다.
                {"edits":[{"type":"keep","spans":[{"start":3,"end":9.5}]},{"type":"normalize"},{"type":"launch_rocket"},{"type":"speed","factor":1.25},{"type":"mix","musicId":1}]}"""
            )
        )
        assertEquals(emptyList<AudioEdit>(), AudioHandler.parseEdits("편집할 것이 없습니다."))
        assertEquals(emptyList<AudioEdit>(), AudioHandler.parseEdits("""{"edits":[{"type":"launch_rocket"},5]}"""))
    }

    @Test
    fun spansOfAJoinedVideoAreFoundInTheirFiles() {
        val a = File("a.mp4")
        val b = File("b.mp4")
        assertEquals(listOf(listOf(Clip.Film(a)), listOf(Clip.Film(b))), VideoHandler.clips(listOf(a, b), listOf(10.0, 5.0), emptyList()))
        // 8 to 12 covers the end of the first file and the start of the second one.
        assertEquals(
            listOf(listOf(Clip.Film(a, 8.0, 10.0), Clip.Film(b, 0.0, 2.0))),
            VideoHandler.clips(listOf(a, b), listOf(10.0, 5.0), listOf(Span(8.0, 12.0)))
        )
        assertEquals(emptyList<List<Clip>>(), VideoHandler.clips(listOf(a), listOf(10.0), listOf(Span(20.0, 30.0))))
    }
}
