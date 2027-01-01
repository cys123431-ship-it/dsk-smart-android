package com.dskapp.data.ai

import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Drives the real client through a fake OkHttp interceptor: effort negotiation, stop reasons,
 * broken connections, usage aggregation, extra parameters and context fitting.
 */
class StreamDiagnosticsTest {

    private class Request(val path: String, val json: JsonObject)

    private class Fake(
        private val reply: (index: Int, path: String, body: JsonObject) -> Pair<Int, ResponseBody>
    ) {
        val requests = mutableListOf<Request>()
        private var index = 0

        fun client(
            model: String = MODEL,
            apiType: ApiType = ApiType.CHAT,
            extraParams: JsonObject? = null,
            capabilities: CapabilityMemory = CapabilityMemory.InMemory()
        ): OpenAiCompatibleClient = OpenAiCompatibleClient(
            client = OkHttpClient.Builder().addInterceptor { chain ->
                val buffer = Buffer()
                chain.request().body?.writeTo(buffer)
                val text = buffer.readUtf8()
                val json = runCatching { Json.parseToJsonElement(text).jsonObject }
                    .getOrElse { JsonObject(emptyMap()) }
                val path = chain.request().url.encodedPath
                requests += Request(path, json)
                val (code, body) = reply(index++, path, json)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("x")
                    .body(body)
                    .build()
            }.build(),
            configProvider = { _ ->
                ProviderConfig(
                    BASE_URL,
                    "test-key",
                    model,
                    apiType = apiType,
                    extraParams = extraParams
                )
            },
            modelHealth = object : OpenAiCompatibleClient.ModelHealth {
                override fun unavailable(model: String) = Unit
                override fun worked(model: String) = Unit
            },
            capabilities = capabilities
        )
    }

    /** Everything a single stream call reported back. */
    private class Capture {
        val text = StringBuilder()
        val errors = mutableListOf<AiError>()
        val usage = mutableListOf<TokenUsage>()
        val reasoning = StringBuilder()
        var truncated = 0
        val ends = mutableListOf<StreamReport>()
    }

    private suspend fun OpenAiCompatibleClient.collectRun(
        capture: Capture,
        options: RequestOptions = RequestOptions(),
        maxTokens: Int = 8192
    ) {
        stream(
            systemPrompt = "시스템",
            messages = listOf(AiMessage(AiRole.USER, "안녕")),
            maxTokens = maxTokens,
            model = null,
            options = options,
            onText = { capture.text.append(it) },
            onError = { capture.errors += it },
            onUsage = { capture.usage += it },
            onReasoning = { capture.reasoning.append(it) },
            onTruncated = { capture.truncated++ },
            onEnd = { capture.ends += it }
        ).collect()
    }

    private fun sseRaw(raw: String): ResponseBody = raw.toResponseBody(SSE)

    private fun sse(vararg lines: String): ResponseBody =
        sseRaw(lines.joinToString("") { "data: $it\n\n" })

    private fun jsonBody(text: String): ResponseBody = text.toResponseBody(JSON)

    /** A body that delivers [prefix] and then breaks the connection on the next read. */
    private fun brokenStream(prefix: String): ResponseBody {
        val source = object : Source {
            private var sent = false

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (!sent) {
                    sent = true
                    if (prefix.isEmpty()) throw IOException("연결이 끊겼습니다")
                    sink.writeUtf8(prefix)
                    return prefix.toByteArray(Charsets.UTF_8).size.toLong()
                }
                throw IOException("연결이 끊겼습니다")
            }

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() = Unit
        }
        return source.buffer().asResponseBody(SSE)
    }

    private fun effortOf(body: JsonObject): String? =
        body["reasoning_effort"]?.jsonPrimitive?.content

    // --- effort ---

    @Test
    fun effortGoesAsReasoningEffortInChat() = runBlocking {
        val fake = Fake { _, _, _ ->
            200 to sse("""{"choices":[{"delta":{"content":"안"}}]}""", "[DONE]")
        }
        val capture = Capture()
        fake.client().collectRun(capture, RequestOptions(effort = EffortChoice.HIGH))

        val request = fake.requests.single()
        assertTrue(request.path.endsWith("/chat/completions"))
        assertEquals("high", effortOf(request.json))
        assertFalse(request.json.containsKey("reasoning"))
        assertEquals(emptyList<AiError>(), capture.errors)
        assertEquals("안", capture.text.toString())
    }

    @Test
    fun effortGoesIntoResponsesReasoningObject() = runBlocking {
        val fake = Fake { _, _, _ ->
            200 to sse(
                """{"type":"response.output_text.delta","delta":"안"}""",
                "[DONE]"
            )
        }
        val capture = Capture()
        fake.client(apiType = ApiType.RESPONSES)
            .collectRun(capture, RequestOptions(effort = EffortChoice.MEDIUM))

        val request = fake.requests.single()
        assertTrue(request.path.endsWith("/responses"))
        assertEquals("medium", request.json["reasoning"]?.jsonObject?.get("effort")?.jsonPrimitive?.content)
        assertFalse(request.json.containsKey("reasoning_effort"))
        assertEquals(emptyList<AiError>(), capture.errors)
        assertEquals("안", capture.text.toString())
    }

    @Test
    fun serverDefaultSendsNoEffort() = runBlocking {
        val fake = Fake { _, _, _ ->
            200 to sse("""{"choices":[{"delta":{"content":"안"}}]}""", "[DONE]")
        }
        fake.client().collectRun(Capture(), RequestOptions())

        val body = fake.requests.single().json
        assertFalse(body.containsKey("reasoning_effort"))
        assertFalse(body.containsKey("reasoning"))
    }

    @Test
    fun effortStepsDownToHighestSupportedValueAndIsRemembered() = runBlocking {
        val rejection =
            """{"error":{"message":"Unsupported reasoning effort. Supported values are: minimal, low, medium, high."}}"""
        val fake = Fake { _, _, body ->
            if (effortOf(body) == "xhigh") {
                400 to jsonBody(rejection)
            } else {
                200 to sse("""{"choices":[{"delta":{"content":"안"}}]}""", "[DONE]")
            }
        }
        val capabilities = CapabilityMemory.InMemory()
        val client = fake.client(capabilities = capabilities)

        val first = Capture()
        client.collectRun(first, RequestOptions(effort = EffortChoice.XHIGH))
        assertEquals(emptyList<AiError>(), first.errors)
        assertEquals(1, first.ends.size)

        // The learned support is reused: no second rejection on the next call.
        val second = Capture()
        client.collectRun(second, RequestOptions(effort = EffortChoice.XHIGH))
        assertEquals(emptyList<AiError>(), second.errors)

        assertEquals(
            listOf("xhigh", "high", "high"),
            fake.requests.map { effortOf(it.json) }
        )
    }

    @Test
    fun unrecognizedReasoningEffortDropsTheParameter() = runBlocking {
        val rejection =
            """{"error":{"message":"Unrecognized request argument supplied: reasoning_effort"}}"""
        val fake = Fake { _, _, body ->
            if (body.containsKey("reasoning_effort")) {
                400 to jsonBody(rejection)
            } else {
                200 to sse("""{"choices":[{"delta":{"content":"안"}}]}""", "[DONE]")
            }
        }
        val client = fake.client(capabilities = CapabilityMemory.InMemory())

        val first = Capture()
        client.collectRun(first, RequestOptions(effort = EffortChoice.HIGH))
        assertEquals(emptyList<AiError>(), first.errors)
        assertEquals(1, first.ends.size)

        val second = Capture()
        client.collectRun(second, RequestOptions(effort = EffortChoice.HIGH))
        assertEquals(emptyList<AiError>(), second.errors)

        assertEquals(3, fake.requests.size)
        assertEquals("high", effortOf(fake.requests[0].json))
        assertFalse(fake.requests[1].json.containsKey("reasoning_effort"))
        assertFalse(fake.requests[2].json.containsKey("reasoning_effort"))
    }

    // --- stop reasons ---

    private suspend fun runRaw(raw: String): Capture {
        val fake = Fake { _, _, _ -> 200 to sseRaw(raw) }
        val capture = Capture()
        fake.client().collectRun(capture)
        return capture
    }

    @Test
    fun lengthIsReportedOnce() = runBlocking {
        val capture = runRaw(
            "data: {\"choices\":[{\"delta\":{\"content\":\"안\"},\"finish_reason\":\"length\"}]}\n\n" +
                "data: [DONE]\n\n"
        )
        assertEquals(1, capture.ends.size)
        assertEquals(StopReason.LENGTH, capture.ends.single().stop)
        assertEquals("length", capture.ends.single().providerReason)
        assertEquals(1, capture.truncated)
    }

    @Test
    fun completeIsReportedOnce() = runBlocking {
        val capture = runRaw(
            "data: {\"choices\":[{\"delta\":{\"content\":\"안\"},\"finish_reason\":\"stop\"}]}\n\n" +
                "data: [DONE]\n\n"
        )
        assertEquals(1, capture.ends.size)
        assertEquals(StopReason.COMPLETE, capture.ends.single().stop)
        assertEquals(1, capture.ends.single().receivedChars)
    }

    @Test
    fun filteredIsReportedOnce() = runBlocking {
        val capture = runRaw(
            "data: {\"choices\":[{\"delta\":{\"content\":\"안\"},\"finish_reason\":\"content_filter\"}]}\n\n" +
                "data: [DONE]\n\n"
        )
        assertEquals(1, capture.ends.size)
        assertEquals(StopReason.FILTERED, capture.ends.single().stop)
    }

    @Test
    fun missingMarkerIsReportedOnce() = runBlocking {
        val capture = runRaw("data: {\"choices\":[{\"delta\":{\"content\":\"안\"}}]}\n\n")
        assertEquals(1, capture.ends.size)
        assertEquals(StopReason.NO_MARKER, capture.ends.single().stop)
        assertEquals(emptyList<AiError>(), capture.errors)
    }

    // --- broken connections ---

    @Test
    fun brokenConnectionAfterTextReportsInterrupted() = runBlocking {
        val fake = Fake { _, _, _ ->
            200 to brokenStream("data: {\"choices\":[{\"delta\":{\"content\":\"안\"}}]}\n\n")
        }
        val capture = Capture()
        fake.client().collectRun(capture)

        assertEquals(emptyList<AiError>(), capture.errors)
        assertEquals(1, capture.ends.size)
        assertEquals(StopReason.INTERRUPTED, capture.ends.single().stop)
        assertEquals("안", capture.text.toString())
    }

    @Test
    fun brokenConnectionBeforeTextCallsOnError() = runBlocking {
        val fake = Fake { _, _, _ -> 200 to brokenStream("") }
        val capture = Capture()
        fake.client().collectRun(capture)

        assertEquals(1, capture.errors.size)
        assertTrue("was ${capture.errors}", capture.errors.single() is AiError.Network)
        assertTrue(capture.ends.isEmpty())
    }

    // --- stream error object ---

    @Test
    fun errorObjectInsideStreamCallsOnError() = runBlocking {
        val fake = Fake { _, _, _ ->
            200 to sse("""{"error":{"message":"요청을 처리할 수 없습니다"}}""")
        }
        val capture = Capture()
        fake.client().collectRun(capture)

        assertEquals(1, capture.errors.size)
        assertTrue(capture.ends.isEmpty())
    }

    // --- usage ---

    @Test
    fun severalUsageChunksReportOnlyTheLastOne() = runBlocking {
        val raw =
            "data: {\"choices\":[{\"delta\":{\"content\":\"가\"}}]}\n\n" +
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5," +
                "\"completion_tokens_details\":{\"reasoning_tokens\":2}}}\n\n" +
                "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":20,\"completion_tokens\":30," +
                "\"completion_tokens_details\":{\"reasoning_tokens\":7}}}\n\n" +
                "data: [DONE]\n\n"
        val capture = runRaw(raw)

        assertEquals(listOf(TokenUsage(20, 30, 7)), capture.usage)
        assertEquals(1, capture.ends.size)
        assertEquals(StopReason.COMPLETE, capture.ends.single().stop)
    }

    // --- extra params ---

    @Test
    fun extraParamsAreMergedAndProtectedKeysIgnored() = runBlocking {
        val extra = JsonObject(
            mapOf(
                "temperature" to JsonPrimitive(0.5),
                "top_p" to JsonPrimitive(0.9),
                "model" to JsonPrimitive("hacked")
            )
        )
        val fake = Fake { _, _, _ ->
            200 to sse("""{"choices":[{"delta":{"content":"안"}}]}""", "[DONE]")
        }
        val capture = Capture()
        fake.client(extraParams = extra).collectRun(capture)

        val body = fake.requests.single().json
        assertEquals("0.5", body["temperature"]?.jsonPrimitive?.content)
        assertEquals("0.9", body["top_p"]?.jsonPrimitive?.content)
        assertEquals(MODEL, body["model"]?.jsonPrimitive?.content)
        assertEquals(emptyList<AiError>(), capture.errors)
    }

    // --- context fit ---

    @Test
    fun contextOverflowResendsWithFittedMaxTokens() = runBlocking {
        val rejection =
            """{"error":{"message":"This model's maximum context length is 32768 tokens. However, you requested 40000 tokens (7232 in the messages, 32768 in the completion)."}}"""
        val fake = Fake { _, _, body ->
            val max = body["max_tokens"]?.jsonPrimitive?.int ?: 0
            if (max > 25472) 400 to jsonBody(rejection) else 200 to jsonBody(OK_JSON)
        }
        val capabilities = CapabilityMemory.InMemory()
        val result = fake.client(capabilities = capabilities).complete(
            systemPrompt = "sys",
            messages = listOf(AiMessage(AiRole.USER, "안녕")),
            maxTokens = 40000
        )

        assertTrue("was $result", result is AiResult.Success)
        assertEquals(
            listOf(40000, 25472),
            fake.requests.map { it.json["max_tokens"]?.jsonPrimitive?.int }
        )
        // A context limit belongs to the input, it is not the model's output cap.
        assertNull(capabilities.outputCap(MODEL))
    }

    companion object {
        private const val MODEL = "google/gemma-4-31B-it:no-spec"
        private const val BASE_URL = "https://api.example.com/v1"
        private const val OK_JSON =
            """{"choices":[{"message":{"role":"assistant","content":"안녕하세요"}}]}"""
        private val SSE = "text/event-stream".toMediaType()
        private val JSON = "application/json".toMediaType()
    }
}
