package com.dskapp.data.mcp

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class McpClientTest {

    private lateinit var server: MockWebServer
    private val json = Json { ignoreUnknownKeys = true }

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
    fun initializeHandshakeSendsClientInfoAndInitializedNotification() {
        enqueueInitialization()
        val client = client()

        val info = runBlocking { client.connect() }

        assertEquals("Demo", info.name)
        assertEquals("1.2", info.version)
        assertEquals("테스트 서버입니다.", info.instructions)
        assertTrue(info.hasTools)
        assertTrue(info.hasResources)
        assertFalse(info.hasPrompts)

        val initialize = takeRequest()
        val initialized = takeRequest()
        assertEquals("POST", initialize.method)
        assertEquals("/mcp", initialize.path)
        assertEquals("application/json, text/event-stream", initialize.getHeader("Accept"))
        val initializeBody = initialize.jsonBody()
        assertEquals("initialize", initializeBody.text("method"))
        val params = initializeBody["params"] as JsonObject
        assertEquals("2025-06-18", params.text("protocolVersion"))
        val clientInfo = params["clientInfo"] as JsonObject
        assertEquals("dsk-smart-android", clientInfo.text("name"))
        assertEquals("1.0-test", clientInfo.text("version"))
        val note = initialized.jsonBody()
        assertEquals("notifications/initialized", note.text("method"))
        assertNull(note["id"])
        assertEquals("2025-06-18", initialized.getHeader("MCP-Protocol-Version"))
    }

    @Test
    fun sessionIdAndAuthorizationHeadersAreSentOnLaterCalls() {
        enqueueInitialization(sessionId = "session-abc")
        enqueueResult(2, """{"tools":[]}""")
        val client = client(credential = "Authorization" to "Bearer secret")

        runBlocking {
            client.connect()
            client.listTools()
        }

        val initialize = takeRequest()
        val initialized = takeRequest()
        val list = takeRequest()
        assertNull(initialize.getHeader("Mcp-Session-Id"))
        assertEquals("Bearer secret", initialize.getHeader("Authorization"))
        assertEquals("session-abc", initialized.getHeader("Mcp-Session-Id"))
        assertEquals("Bearer secret", initialized.getHeader("Authorization"))
        assertEquals("session-abc", list.getHeader("Mcp-Session-Id"))
        assertEquals("Bearer secret", list.getHeader("Authorization"))
        assertEquals("2025-06-18", list.getHeader("MCP-Protocol-Version"))
        assertEquals("tools/list", list.jsonBody().text("method"))
    }

    @Test
    fun jsonAnswerReadsToolResult() {
        enqueueInitialization()
        enqueueResult(
            2,
            """{"content":[{"type":"text","text":"첫째"},{"type":"resource_link","name":"자료","uri":"https://example.com/a"}]}"""
        )
        val client = client()

        val result = runBlocking { client.callTool("search", JsonObject(emptyMap())) }

        assertEquals("첫째\n자료: https://example.com/a", result.text)
        assertFalse(result.isError)
        assertTrue(result.images.isEmpty())
        val request = takeAllRequests().last().jsonBody()
        assertEquals("tools/call", request.text("method"))
        val params = request["params"] as JsonObject
        assertEquals("search", params.text("name"))
    }

    @Test
    fun eventStreamAnswerReadsTheMatchingJsonMessage() {
        enqueueInitialization()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(
                    """
                    event: message
                    data: {"jsonrpc":"2.0","method":"notifications/message","params":{"text":"무시"}}

                    event: message
                    data: {"jsonrpc":"2.0","id":2,"result":{"content":[{"type":"text","text":"스트림 답변"}]}}

                    """.trimIndent()
                )
        )
        val client = client()

        val result = runBlocking { client.callTool("search", JsonObject(emptyMap())) }

        assertEquals("스트림 답변", result.text)
        assertFalse(result.isError)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun toolPagingFollowsNextCursorAndReadsAnnotations() {
        enqueueInitialization()
        enqueueResult(
            2,
            """
            {"tools":[{"name":"read","title":"읽기","description":"읽기만 합니다.","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true,"destructiveHint":false}}],"nextCursor":"page-2"}
            """.trimIndent()
        )
        enqueueResult(
            3,
            """
            {"tools":[{"name":"delete","description":"삭제합니다.","annotations":{"title":"삭제","readOnlyHint":false,"destructiveHint":true}}]}
            """.trimIndent()
        )
        val client = client()

        val tools = runBlocking { client.listTools() }

        assertEquals(listOf("read", "delete"), tools.map { it.name })
        assertEquals("읽기", tools[0].title)
        assertTrue(tools[0].saysReadOnly)
        assertFalse(tools[0].saysDestructive)
        assertEquals("삭제", tools[1].title)
        assertFalse(tools[1].saysReadOnly)
        assertTrue(tools[1].saysDestructive)
        assertTrue((tools[1].schema as JsonObject).isEmpty())

        val requests = takeAllRequests(count = 4)
        val firstParams = requests[2].jsonBody()["params"] as JsonObject
        val secondParams = requests[3].jsonBody()["params"] as JsonObject
        assertTrue(firstParams.isEmpty())
        assertEquals("page-2", secondParams.text("cursor"))
    }

    @Test
    fun jsonRpcErrorBecomesExceptionContainingServerText() {
        server.enqueue(
            jsonResponse("""{"jsonrpc":"2.0","id":1,"error":{"code":-32001,"message":"서버에서 정한 오류입니다."}}""")
        )
        val client = client()

        try {
            runBlocking { client.connect() }
            fail("서버 오류는 예외가 되어야 합니다.")
        } catch (e: McpError) {
            assertEquals(-1, e.status)
            assertTrue(e.message!!.contains("서버에서 정한 오류입니다."))
            assertTrue(e.message!!.contains("-32001"))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun http401HasLoginMessageAndStatus() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        val client = client()

        try {
            runBlocking { client.connect() }
            fail("인증 오류는 예외가 되어야 합니다.")
        } catch (e: McpError) {
            assertEquals(401, e.status)
            assertEquals("로그인이 필요하거나 키가 맞지 않습니다.", e.message)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun http404HasAddressMessageAndStatus() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("not found"))
        val client = client()

        try {
            runBlocking { client.connect() }
            fail("주소 오류는 예외가 되어야 합니다.")
        } catch (e: McpError) {
            assertEquals(404, e.status)
            assertEquals("이 주소에 MCP 서버가 없습니다.", e.message)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun toolResultWithIsErrorKeepsTheErrorFlagAndText() {
        enqueueInitialization()
        enqueueResult(
            2,
            """{"content":[{"type":"text","text":"명령을 실행하지 못했습니다."}],"isError":true}"""
        )
        val client = client()

        val result = runBlocking { client.callTool("delete", JsonObject(emptyMap())) }

        assertTrue(result.isError)
        assertEquals("명령을 실행하지 못했습니다.", result.text)
    }

    @Test
    fun endlessCursorStopsAfterTwentyPages() {
        enqueueInitialization()
        repeat(20) { index ->
            enqueueResult(
                id = index + 2L,
                result = """{"tools":[{"name":"tool$index"}],"nextCursor":"never-ending"}"""
            )
        }
        val client = client()

        val tools = runBlocking { client.listTools() }

        assertEquals(20, tools.size)
        assertEquals("tool0", tools.first().name)
        assertEquals("tool19", tools.last().name)
        assertEquals(22, server.requestCount)
        val lastParams = takeAllRequests(count = 22).last().jsonBody()["params"] as JsonObject
        assertEquals("never-ending", lastParams.text("cursor"))
    }

    private fun client(credential: Pair<String, String>? = null): McpClient = McpClient(
        http = OkHttpClient(),
        url = server.url("/mcp"),
        transport = McpTransport.HTTP,
        credential = credential,
        appVersion = "1.0-test"
    )

    private fun enqueueInitialization(sessionId: String? = null) {
        val response = jsonResponse(
            """
            {"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","serverInfo":{"name":"demo","title":"Demo","version":"1.2"},"instructions":"테스트 서버입니다.","capabilities":{"tools":{},"resources":{}}}}
            """.trimIndent()
        )
        if (sessionId != null) response.setHeader("Mcp-Session-Id", sessionId)
        server.enqueue(response)
        server.enqueue(MockResponse().setResponseCode(202))
    }

    private fun enqueueResult(id: Long, result: String) {
        server.enqueue(jsonResponse("""{"jsonrpc":"2.0","id":$id,"result":$result}"""))
    }

    private fun jsonResponse(body: String): MockResponse = MockResponse()
        .setResponseCode(200)
        .setHeader("Content-Type", "application/json; charset=utf-8")
        .setBody(body)

    private fun takeRequest(): RecordedRequest =
        server.takeRequest(2, TimeUnit.SECONDS) ?: throw AssertionError("2초 안에 요청이 도착하지 않았습니다.")

    private fun takeAllRequests(count: Int = server.requestCount): List<RecordedRequest> =
        List(count) { takeRequest() }

    private fun RecordedRequest.jsonBody(): JsonObject =
        json.parseToJsonElement(body.readUtf8()) as JsonObject

    private fun JsonObject.text(name: String): String =
        (getValue(name) as JsonPrimitive).content
}
