package com.dskapp.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LineDiffTest {

    @Test
    fun identicalTextsHaveNoHunks() {
        val text = "first\nsecond\nthird\n"
        assertTrue(LineDiff.hunks(text, text).isEmpty())
        assertEquals(text, LineDiff.apply(text, text, emptySet()))
    }

    @Test
    fun oneChangedLineIsOneHunk() {
        val old = "a\nb\nc\n"
        val new = "a\nB\nc\n"
        val hunks = LineDiff.hunks(old, new)
        assertEquals(1, hunks.size)
        assertTrue(hunks[0].lines.any { it.kind == DiffLine.Kind.REMOVED && it.text == "b" })
        assertTrue(hunks[0].lines.any { it.kind == DiffLine.Kind.ADDED && it.text == "B" })
    }

    @Test
    fun twoFarApartChangesAreTwoHunks() {
        val oldLines = (1..20).map { "line-$it" }
        val newLines = oldLines.toMutableList().apply {
            this[1] = "changed-2"
            this[18] = "changed-19"
        }
        val old = oldLines.joinToString("\n") + "\n"
        val new = newLines.joinToString("\n") + "\n"

        assertEquals(2, LineDiff.hunks(old, new).size)
        assertEquals(
            oldLines.toMutableList().apply { this[1] = "changed-2" }.joinToString("\n") + "\n",
            LineDiff.apply(old, new, setOf(0))
        )
        assertEquals(
            oldLines.toMutableList().apply { this[18] = "changed-19" }.joinToString("\n") + "\n",
            LineDiff.apply(old, new, setOf(1))
        )
    }

    @Test
    fun choosingAllOrNoneGivesExactlyNewOrOld() {
        // Far enough apart that the unchanged lines around the two changes do not meet.
        val old = "a\nb\nc\nd\ne\nf\ng\nh\ni\nj\nk\n"
        val new = "a\nB\nc\nd\ne\nf\ng\nh\ni\nJ\nk\n"
        val hunks = LineDiff.hunks(old, new)
        assertEquals(2, hunks.size)
        assertEquals(new, LineDiff.apply(old, new, hunks.indices.toSet()))
        assertEquals(old, LineDiff.apply(old, new, emptySet()))
    }

    @Test
    fun missingFinalNewlineIsAChange() {
        val old = "a\nb\n"
        val new = "a\nb"
        val hunks = LineDiff.hunks(old, new)
        assertEquals(1, hunks.size)
        assertTrue(hunks[0].lines.any { it.kind == DiffLine.Kind.REMOVED && it.text == "" })
        assertEquals(new, LineDiff.apply(old, new, setOf(0)))
        assertEquals(old, LineDiff.apply(old, new, emptySet()))
    }

    @Test
    fun insertAtStartAndDeleteAtEndWork() {
        val old = "b\nc\n"
        val new = "a\nb\nc\n"
        val insertHunks = LineDiff.hunks(old, new)
        assertEquals(1, insertHunks.size)
        assertEquals(DiffLine.Kind.ADDED, insertHunks[0].lines.first { it.text == "a" }.kind)
        assertEquals(new, LineDiff.apply(old, new, setOf(0)))

        val deletedOld = "a\nb\nc\n"
        val deletedNew = "a\nb\n"
        val deleteHunks = LineDiff.hunks(deletedOld, deletedNew)
        assertEquals(1, deleteHunks.size)
        assertEquals(DiffLine.Kind.REMOVED, deleteHunks[0].lines.first { it.text == "c" }.kind)
        assertEquals(deletedNew, LineDiff.apply(deletedOld, deletedNew, setOf(0)))
    }

    @Test
    fun emptyOldMeansEveryLineIsAdded() {
        val hunks = LineDiff.hunks("", "a\nb\n")
        assertEquals(1, hunks.size)
        val lines = LineDiff.lines("", "a\nb\n")
        assertEquals(
            listOf(DiffLine.Kind.ADDED, DiffLine.Kind.ADDED, DiffLine.Kind.ADDED),
            lines.map { it.kind }
        )
        assertEquals(listOf(1, 2, 3), lines.map { it.newNumber })
        assertTrue(lines.all { it.oldNumber == null })
        assertEquals("a\nb\n", LineDiff.apply("", "a\nb\n", setOf(0)))
    }

    @Test
    fun lineNumbersFollowBothSides() {
        val lines = LineDiff.lines("a\nb\nc\n", "a\nB\nc\n")

        val sameA = lines.first { it.kind == DiffLine.Kind.SAME && it.text == "a" }
        assertEquals(1, sameA.oldNumber)
        assertEquals(1, sameA.newNumber)

        val removed = lines.first { it.kind == DiffLine.Kind.REMOVED }
        assertEquals("b", removed.text)
        assertEquals(2, removed.oldNumber)
        assertNull(removed.newNumber)

        val added = lines.first { it.kind == DiffLine.Kind.ADDED }
        assertEquals("B", added.text)
        assertNull(added.oldNumber)
        assertEquals(2, added.newNumber)

        val sameC = lines.first { it.kind == DiffLine.Kind.SAME && it.text == "c" }
        assertEquals(3, sameC.oldNumber)
        assertEquals(3, sameC.newNumber)
    }
}
