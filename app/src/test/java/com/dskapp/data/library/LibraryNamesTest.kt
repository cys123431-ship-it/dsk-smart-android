package com.dskapp.data.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryNamesTest {

    @Test
    fun safeNameReplacesPathSeparatorsAndControlCharacters() {
        val name = LibraryRepository.safeName("폴터/보고서\\초안\u0001.txt")

        assertEquals("폴터_보고서_초안_.txt", name)
        assertFalse(name.contains('/'))
        assertFalse(name.contains('\\'))
        assertFalse(name.any { it.isISOControl() })
    }

    @Test
    fun safeNameKeepsExtensionWhenLongBaseIsShortened() {
        val name = LibraryRepository.safeName("가".repeat(200) + ".docx")

        assertTrue(name.endsWith(".docx"))
        assertEquals("가".repeat(80), name.removeSuffix(".docx"))
    }

    @Test
    fun safeNameUsesDefaultForEmptyName() {
        assertEquals("파일", LibraryRepository.safeName(""))
        assertEquals("파일", LibraryRepository.safeName("   "))
    }

    @Test
    fun uniqueNamesNumbersSecondIdenticalName() {
        assertEquals(
            listOf("a.docx", "a (2).docx"),
            LibraryRepository.uniqueNames(listOf("a.docx", "a.docx"))
        )
    }

    @Test
    fun uniqueNamesComparisonIgnoresCase() {
        assertEquals(
            listOf("A.docx", "a (2).DOCX"),
            LibraryRepository.uniqueNames(listOf("A.docx", "a.DOCX"))
        )
    }

    @Test
    fun uniqueNamesAddsNumberWhenThereIsNoExtension() {
        assertEquals(
            listOf("메모", "메모 (2)", "메모 (3)"),
            LibraryRepository.uniqueNames(listOf("메모", "메모", "메모"))
        )
    }

    @Test
    fun libraryKindUsesMimeTypeAndDocumentFormats() {
        assertEquals(LibraryKind.IMAGE, LibraryKind.of("image/png"))
        assertEquals(LibraryKind.AUDIO, LibraryKind.of("audio/mpeg"))
        assertEquals(LibraryKind.VIDEO, LibraryKind.of("video/mp4"))
        assertEquals(LibraryKind.DOCUMENT, LibraryKind.of("application/pdf"))
        assertEquals(LibraryKind.DOCUMENT, LibraryKind.of("text/plain"))
        assertEquals(
            LibraryKind.DOCUMENT,
            LibraryKind.of("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        )
        assertEquals(LibraryKind.DOCUMENT, LibraryKind.of("application/json"))
        assertEquals(LibraryKind.OTHER, LibraryKind.of("application/octet-stream"))
    }
}
