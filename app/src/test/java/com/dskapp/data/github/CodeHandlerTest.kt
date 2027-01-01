package com.dskapp.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CodeHandlerTest {

    @Test
    fun readableFilterDropsBinaryGeneratedSecretAndHugeFiles() {
        assertTrue(CodeHandler.isReadable(TreeFile("src/Main.kt", "sha", 100)))
        assertFalse(CodeHandler.isReadable(TreeFile("logo.png", "sha", 100)))
        assertFalse(CodeHandler.isReadable(TreeFile("build/generated.kt", "sha", 100)))
        assertFalse(CodeHandler.isReadable(TreeFile("node_modules/lib.js", "sha", 100)))
        assertFalse(CodeHandler.isReadable(TreeFile("keystore.properties", "sha", 100)))
        assertFalse(CodeHandler.isReadable(TreeFile("big.txt", "sha", 300_001)))
    }

    @Test
    fun shortListingShowsEachFile() {
        val files = listOf(
            TreeFile("a.kt", "1", 10),
            TreeFile("b.kt", "2", 20)
        )
        assertEquals("a.kt 10\nb.kt 20", CodeHandler.listing(files))
    }

    @Test
    fun largeListingIsSummarisedByFolder() {
        val files = (0 until 5000).map { TreeFile("src/file$it.kt", "sha$it", 1) }
        val listing = CodeHandler.listing(files)
        assertTrue(listing.length <= 60_000)
        assertTrue(listing.contains("(5000개)"))
        assertTrue(listing.contains("…"))
        assertFalse(listing.contains("file4999.kt"))
    }

    @Test
    fun branchNameUsesRequestAndTime() {
        val now = Date(0L)
        val time = SimpleDateFormat("MMdd-HHmm", Locale.US).format(now)
        assertEquals(
            "dsk/$time-fix-login-bug",
            GitHubRepository.branchName("Fix login bug!", now)
        )
        assertEquals("dsk/$time", GitHubRepository.branchName("a", now))
    }
}
