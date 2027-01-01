package com.dskapp.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GitHubApiTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun commitWritesTreeCommitAndRefInOrder() = runBlocking {
        server.enqueue(ok("""{"object":{"sha":"head1"}}"""))
        server.enqueue(ok("""{"tree":[{"path":"a.txt","type":"blob","sha":"shaA","size":1}],"truncated":false}"""))
        server.enqueue(ok("""{"tree":{"sha":"baseTree"}}"""))
        server.enqueue(ok("""{"sha":"newTree"}"""))
        server.enqueue(ok("""{"sha":"newCommit"}"""))
        server.enqueue(ok("{}"))

        val result = api().commit(
            "o/r", "main", "msg", listOf(FileChange("a.txt", "shaA", "new content"))
        )
        assertEquals("newCommit", result)

        val refRead = server.takeRequest()
        assertEquals("GET", refRead.method)
        assertEquals("/repos/o/r/git/ref/heads/main", refRead.path)

        val treeRead = server.takeRequest()
        assertEquals("GET", treeRead.method)
        assertEquals("/repos/o/r/git/trees/head1?recursive=1", treeRead.path)

        val commitRead = server.takeRequest()
        assertEquals("GET", commitRead.method)
        assertEquals("/repos/o/r/git/commits/head1", commitRead.path)

        val treeWrite = server.takeRequest()
        assertEquals("POST", treeWrite.method)
        assertEquals("/repos/o/r/git/trees", treeWrite.path)
        val treeJson = Json.parseToJsonElement(treeWrite.body.readUtf8()).jsonObject
        assertEquals("baseTree", treeJson["base_tree"]!!.jsonPrimitive.content)
        val entry = treeJson["tree"]!!.jsonArray[0].jsonObject
        assertEquals("a.txt", entry["path"]!!.jsonPrimitive.content)
        assertEquals("new content", entry["content"]!!.jsonPrimitive.content)

        val commitWrite = server.takeRequest()
        assertEquals("POST", commitWrite.method)
        assertEquals("/repos/o/r/git/commits", commitWrite.path)
        val commitJson = Json.parseToJsonElement(commitWrite.body.readUtf8()).jsonObject
        assertEquals("msg", commitJson["message"]!!.jsonPrimitive.content)
        assertEquals("newTree", commitJson["tree"]!!.jsonPrimitive.content)
        assertEquals("head1", commitJson["parents"]!!.jsonArray[0].jsonPrimitive.content)

        val refWrite = server.takeRequest()
        assertEquals("PATCH", refWrite.method)
        assertEquals("/repos/o/r/git/refs/heads/main", refWrite.path)
        val refJson = Json.parseToJsonElement(refWrite.body.readUtf8()).jsonObject
        assertEquals("newCommit", refJson["sha"]!!.jsonPrimitive.content)
        assertEquals("false", refJson["force"]!!.jsonPrimitive.content)
    }

    @Test
    fun changedFileStopsBeforeWriting() = runBlocking {
        server.enqueue(ok("""{"object":{"sha":"head1"}}"""))
        server.enqueue(ok("""{"tree":[{"path":"a.txt","type":"blob","sha":"shaB","size":1}],"truncated":false}"""))

        val error = runCatching {
            api().commit("o/r", "main", "msg", listOf(FileChange("a.txt", "shaA", "changed")))
        }.exceptionOrNull()

        assertTrue(error is GitHubConflict)
        assertEquals(listOf("a.txt"), (error as GitHubConflict).paths)
        assertEquals(2, server.requestCount)
        assertEquals("GET", server.takeRequest().method)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test
    fun anotherFileChangedCommitsOnTheNewHead() = runBlocking {
        server.enqueue(ok("""{"object":{"sha":"head2"}}"""))
        server.enqueue(
            ok(
                """{"tree":[{"path":"a.txt","type":"blob","sha":"shaA","size":1},""" +
                    """{"path":"b.txt","type":"blob","sha":"shaC","size":1}],"truncated":false}"""
            )
        )
        server.enqueue(ok("""{"tree":{"sha":"baseTree2"}}"""))
        server.enqueue(ok("""{"sha":"newTree2"}"""))
        server.enqueue(ok("""{"sha":"newCommit2"}"""))
        server.enqueue(ok("{}"))

        val result = api().commit(
            "o/r", "main", "msg", listOf(FileChange("a.txt", "shaA", "new content"))
        )
        assertEquals("newCommit2", result)

        server.takeRequest() // head
        server.takeRequest() // tree
        server.takeRequest() // base commit
        server.takeRequest() // tree write
        val commitWrite = server.takeRequest()
        val commitJson = Json.parseToJsonElement(commitWrite.body.readUtf8()).jsonObject
        assertEquals("head2", commitJson["parents"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test
    fun unsafePathsAreRefusedWithoutRequests() = runBlocking {
        val api = api()
        for (path in listOf("../x", ".git/config", "/etc", "a//b")) {
            val before = server.requestCount
            val error = runCatching {
                api.commit("o/r", "main", "msg", listOf(FileChange(path, null, "x")))
            }.exceptionOrNull()
            assertTrue("$path -> $error", error is IllegalArgumentException)
            assertEquals("$path", before, server.requestCount)
        }
    }

    @Test
    fun unauthorizedAndMissingGiveKoreanMessages() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"Bad credentials"}"""))
        val unauthorized = runCatching { api().login() }.exceptionOrNull()
        assertTrue(unauthorized is GitHubError)
        val unauthorizedError = unauthorized as GitHubError
        assertEquals(401, unauthorizedError.status)
        assertTrue(unauthorizedError.message.orEmpty().contains("토큰이 만료됐거나"))

        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))
        val missing = runCatching { api().repo("o/r") }.exceptionOrNull()
        assertTrue(missing is GitHubError)
        val missingError = missing as GitHubError
        assertEquals(404, missingError.status)
        assertTrue(missingError.message.orEmpty().contains("찾을 수 없습니다"))
    }

    @Test
    fun issuesSkipPullRequests() = runBlocking {
        server.enqueue(
            ok(
                """
                [
                  {"number":1,"title":"issue","body":"","state":"open","user":{"login":"me"},"comments":2,"html_url":"https://example/1"},
                  {"number":2,"title":"pr","body":"","state":"open","user":{"login":"me"},"comments":0,"html_url":"https://example/2","pull_request":{"url":"https://example/2"}}
                ]
                """.trimIndent()
            )
        )

        val issues = api().issues("o/r")
        assertEquals(1, issues.size)
        assertEquals(1, issues[0].number)
        assertEquals("issue", issues[0].title)
    }

    @Test
    fun binaryAndInvalidUtf8AreNotText() {
        assertNull(GitHubApi.decodeText(byteArrayOf(0, 65)))
        assertNull(GitHubApi.decodeText(byteArrayOf(0xC3.toByte(), 0x28)))
        assertEquals("hello", GitHubApi.decodeText("hello".toByteArray()))
    }

    @Test
    fun fileNamesAreEscapedInTheUrl() = runBlocking {
        server.enqueue(ok("[]"))
        api().commits("o/r", "main", "a b#c.kt")
        val request = server.takeRequest()
        assertTrue(request.path.orEmpty().contains("path=a%20b%23c.kt"))
    }

    @Test
    fun tokenTravelsInHeaderOnly() = runBlocking {
        server.enqueue(ok("""{"login":"me"}"""))
        assertEquals("me", api().login())

        val request = server.takeRequest()
        val url = request.requestUrl?.toString().orEmpty()
        assertFalse(url.contains(TOKEN))
        assertEquals("Bearer $TOKEN", request.headers["Authorization"])
    }

    private fun api() = GitHubApi(OkHttpClient(), server.url("/").toString().trimEnd('/'), TOKEN)

    private fun ok(body: String): MockResponse = MockResponse().setResponseCode(200).setBody(body)

    private companion object {
        const val TOKEN = "test-token"
    }
}
