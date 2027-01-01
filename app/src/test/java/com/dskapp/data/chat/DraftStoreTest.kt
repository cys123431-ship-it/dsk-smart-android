package com.dskapp.data.chat

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun draftRoundTrip() {
        runBlocking {
            val store = DraftStore(tempFolder.newFolder())
            val draft = Draft(text = "안녕하세요", attachmentsJson = """["a"]""")
            store.saveDraft(1, draft)
            assertEquals(draft, store.draft(1))
            assertNull(store.draft(2))
        }
    }

    @Test
    fun emptyDraftDeletesStoredDraft() {
        runBlocking {
            val store = DraftStore(tempFolder.newFolder())
            store.saveDraft(1, Draft(text = "내용"))
            store.saveDraft(1, Draft())
            assertNull(store.draft(1))
        }
    }

    @Test
    fun draftWithAttachmentsSurvivesClearedText() {
        runBlocking {
            val store = DraftStore(tempFolder.newFolder())
            val draft = Draft(text = "", attachmentsJson = """[{"name":"a"}]""")
            store.saveDraft(4, draft)
            assertEquals(draft, store.draft(4))
        }
    }

    @Test
    fun partialRoundTrip() {
        runBlocking {
            val store = DraftStore(tempFolder.newFolder())
            val partial = PartialAnswer(
                text = "부분 답변",
                reasoning = "생각",
                meta = "{}",
                startedAt = 10L,
                messageId = 99L
            )
            store.savePartial(1, partial)
            assertEquals(partial, store.partial(1))
            assertNull(store.partial(2))
        }
    }

    @Test
    fun clearPartialKeepsDraft() {
        runBlocking {
            val store = DraftStore(tempFolder.newFolder())
            store.saveDraft(1, Draft(text = "초안"))
            store.savePartial(1, PartialAnswer(text = "부분"))
            store.clearPartial(1)
            assertNull(store.partial(1))
            assertEquals("초안", store.draft(1)?.text)
        }
    }

    @Test
    fun clearRemovesDraftAndPartial() {
        runBlocking {
            val store = DraftStore(tempFolder.newFolder())
            store.saveDraft(1, Draft(text = "초안"))
            store.savePartial(1, PartialAnswer(text = "부분"))
            store.clear(1)
            assertNull(store.draft(1))
            assertNull(store.partial(1))
        }
    }

    @Test
    fun corruptDraftReadsAsNull() {
        runBlocking {
            val dir = tempFolder.newFolder()
            val store = DraftStore(dir)
            store.saveDraft(7, Draft(text = "내용"))
            val file = dir.listFiles()!!.first { it.name.contains("7") }
            file.writeText("{corrupt")
            assertNull(store.draft(7))
        }
    }

    @Test
    fun corruptPartialReadsAsNull() {
        runBlocking {
            val dir = tempFolder.newFolder()
            val store = DraftStore(dir)
            store.savePartial(7, PartialAnswer(text = "내용"))
            val file = dir.listFiles()!!.first { it.name.contains("7") }
            file.writeText("{corrupt")
            assertNull(store.partial(7))
        }
    }

    @Test
    fun missingDirectoryIsCreated() {
        runBlocking {
            val dir = File(tempFolder.root, "nested/drafts")
            val store = DraftStore(dir)
            store.saveDraft(3, Draft(text = "내용"))
            assertEquals("내용", store.draft(3)?.text)
        }
    }

    @Test
    fun dataSurvivesNewStoreInstance() {
        runBlocking {
            val dir = tempFolder.newFolder()
            DraftStore(dir).saveDraft(5, Draft(text = "내용"))
            assertEquals("내용", DraftStore(dir).draft(5)?.text)
        }
    }

    @Test
    fun overlappingSavesStayReadable() {
        runBlocking {
            val store = DraftStore(tempFolder.newFolder())
            (1..40).map { number ->
                launch(Dispatchers.Default) {
                    store.saveDraft(1, Draft(text = "값$number"))
                }
            }.joinAll()
            val saved = store.draft(1)
            assertNotNull(saved)
            assertTrue(saved!!.text in (1..40).map { "값$it" })
        }
    }
}
