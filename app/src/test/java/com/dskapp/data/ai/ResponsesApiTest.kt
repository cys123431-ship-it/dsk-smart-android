package com.dskapp.data.ai

import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponsesApiTest {

    private class Fake(
        private val reply: (path: String, body: String) -> Pair<Int, String>
    ) {
        val paths = mutableListOf<String>()
        val bodies = mutableListOf<String>()
        val worked = mutableListOf<String>()
        val recordedUsage = mutableListOf<TokenUsage>()

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body?.writeTo(buffer)
            val body = buffer.readUtf8()
            val path = chain.request().url.encodedPath
            paths += path
            bodies += body
            val (code, payload) = reply(path, body)
            val mediaType = if (
                payload.startsWith("data:") || payload.startsWith("event:")
            ) {
                "text/event-stream"
            } else {
                "application/json"
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("x")
                .body(payload.toResponseBody(mediaType.toMediaType()))
                .build()
        }.build()

        fun client(apiType: ApiType = ApiType.RESPONSES): OpenAiCompatibleClient =
            OpenAiCompatibleClient(
                client = http,
                configProvider = { _ ->
                    ProviderConfig(
                        baseUrl = "https://api.example.com/v1/",
                        apiKey = "test-key",
                        model = "gpt-6.1-sol",
                        apiType = apiType,
                        modelKey = "@freegg/gpt-6.1-sol"
                    )
                },
                usageRecorder = { recordedUsage += it },
                modelHealth = object : OpenAiCompatibleClient.ModelHealth {
                    override fun unavailable(model: String) = Unit
                    override fun worked(model: String) {
                        worked += model
                    }
                }
            )
    }

    private val messages = listOf(AiMessage(AiRole.USER, "안녕하세요"))
    private val okJson =
        """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"안녕"},{"type":"output_text","text":"하세요"}]}],"usage":{"input_tokens":7,"output_tokens":3}}"""
    private val responseOnly =
        """{"error":{"message":"exclusively serves the OpenAI Responses API (POST /v1/responses)"}}"""

    private fun event(json: String): String = "event: ignored\ndata: $json\n\n"

    @Test
    fun completeReadsMessageOutputTextAndUsage() = runBlocking {
        val fake = Fake { _, _ -> 200 to okJson }
        val result = fake.client().complete("시스템 지시", messages)

        val answer = result as AiResult.Success
        assertEquals("안녕하세요", answer.text)
        assertEquals(TokenUsage(7, 3), answer.usage)
        assertEquals(StopReason.COMPLETE, answer.report?.stop)
        assertEquals(listOf("/v1/responses"), fake.paths)
        assertEquals(listOf(TokenUsage(7, 3)), fake.recordedUsage)
        assertEquals(listOf("@freegg/gpt-6.1-sol"), fake.worked)
    }

    @Test
    fun completeFallsBackToTopLevelOutputText() = runBlocking {
        val fake = Fake { _, _ ->
            200 to """{"status":"completed","output_text":"대체 응답","unknown_field":true}"""
        }
        assertEquals("대체 응답", (fake.client().complete("", messages) as AiResult.Success).text)
    }

    @Test
    fun streamDeliversTextReasoningAndCompletedUsage() = runBlocking {
        val payload =
            event("""{"type":"response.output_text.delta","delta":"안녕"}""") +
                event("""{"type":"response.reasoning_summary_text.delta","delta":"생각"}""") +
                event("""{"type":"response.reasoning_text.delta","delta":" 중"}""") +
                event("""{"type":"response.output_text.delta","delta":"하세요"}""") +
                event("""{"type":"response.completed","response":{"usage":{"input_tokens":11,"output_tokens":4}}}""") +
                "data: [DONE]\n\n"
        val fake = Fake { _, _ -> 200 to payload }
        val text = StringBuilder()
        val reasoning = StringBuilder()
        val usage = mutableListOf<TokenUsage>()
        val errors = mutableListOf<AiError>()

        fake.client().stream(
            systemPrompt = "시스템 지시",
            messages = messages,
            onText = { text.append(it) },
            onError = { errors += it },
            onUsage = { usage += it },
            onReasoning = { reasoning.append(it) }
        ).collect()

        assertEquals("안녕하세요", text.toString())
        assertEquals("생각 중", reasoning.toString())
        assertEquals(listOf(TokenUsage(11, 4)), usage)
        assertEquals(usage, fake.recordedUsage)
        assertTrue(errors.isEmpty())
        assertEquals(listOf("@freegg/gpt-6.1-sol"), fake.worked)
    }

    @Test
    fun autoRetriesResponsesAndRemembersTheServer() = runBlocking {
        val fake = Fake { path, _ ->
            if (path == "/v1/chat/completions") 410 to responseOnly else 200 to okJson
        }
        val client = fake.client(ApiType.AUTO)

        assertTrue(client.complete("시스템 지시", messages) is AiResult.Success)
        assertTrue(client.complete("시스템 지시", messages) is AiResult.Success)

        assertEquals(
            listOf("/v1/chat/completions", "/v1/responses", "/v1/responses"),
            fake.paths
        )
    }

    @Test
    fun autoStreamingRetriesBeforeDeliveringTextAndRemembersTheServer() = runBlocking {
        val payload =
            event("""{"type":"response.output_text.delta","delta":"응답"}""") +
                event("""{"type":"response.completed","response":{}}""")
        val fake = Fake { path, _ ->
            if (path == "/v1/chat/completions") 410 to responseOnly else 200 to payload
        }
        val client = fake.client(ApiType.AUTO)
        val errors = mutableListOf<AiError>()
        val text = StringBuilder()

        repeat(2) {
            client.stream(
                systemPrompt = "",
                messages = messages,
                onText = { text.append(it) },
                onError = { errors += it }
            ).collect()
        }

        assertEquals("응답응답", text.toString())
        assertTrue(errors.isEmpty())
        assertEquals(
            listOf("/v1/chat/completions", "/v1/responses", "/v1/responses"),
            fake.paths
        )
        assertFalse(fake.bodies[1].contains("stream_options"))
        assertFalse(fake.bodies[2].contains("stream_options"))
    }

    @Test
    fun explicitChatDoesNotSwitchApis() = runBlocking {
        val fake = Fake { _, _ -> 410 to responseOnly }
        val result = fake.client(ApiType.CHAT).complete("", messages)

        assertTrue(result is AiResult.Failure)
        assertEquals(listOf("/v1/chat/completions"), fake.paths)
    }

    @Test
    fun incompleteTokenLimitReportsTruncationAndUsage() = runBlocking {
        val payload =
            event("""{"type":"response.output_text.delta","delta":"일부 응답"}""") +
                event("""{"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"},"usage":{"input_tokens":5,"output_tokens":8}}}""")
        val fake = Fake { _, _ -> 200 to payload }
        val usage = mutableListOf<TokenUsage>()
        val errors = mutableListOf<AiError>()
        var truncated = 0

        fake.client().stream(
            systemPrompt = "",
            messages = messages,
            onText = {},
            onError = { errors += it },
            onUsage = { usage += it },
            onTruncated = { truncated++ }
        ).collect()

        assertEquals(1, truncated)
        assertEquals(listOf(TokenUsage(5, 8)), usage)
        assertEquals(usage, fake.recordedUsage)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun requestUsesInstructionsTypedInputImagesAndOutputTokens() = runBlocking {
        val fake = Fake { _, _ -> 200 to okJson }
        val image = AiImage("image/jpeg", "AA==")
        fake.client().complete(
            systemPrompt = "시스템 지시",
            messages = listOf(
                AiMessage(AiRole.USER, "질문", listOf(image)),
                AiMessage(AiRole.ASSISTANT, "이전 답변"),
                AiMessage(AiRole.USER, "   "),
                AiMessage(AiRole.USER, "", listOf(image))
            ),
            maxTokens = 123,
            model = "@freegg/gpt-6.1-sol"
        )

        val body = ChatJson.parseToJsonElement(fake.bodies.single()).jsonObject
        assertEquals("gpt-6.1-sol", body.getValue("model").jsonPrimitive.content)
        assertEquals("시스템 지시", body.getValue("instructions").jsonPrimitive.content)
        assertEquals(123, body.getValue("max_output_tokens").jsonPrimitive.int)
        assertEquals("false", body.getValue("stream").jsonPrimitive.content)
        assertFalse("max_tokens" in body)
        assertFalse("stream_options" in body)
        assertFalse("chat_template_kwargs" in body)

        val input = body.getValue("input").jsonArray
        assertEquals(3, input.size)
        val user = input[0].jsonObject
        assertEquals("user", user.getValue("role").jsonPrimitive.content)
        val parts = user.getValue("content").jsonArray
        assertEquals("input_text", parts[0].jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("질문", parts[0].jsonObject.getValue("text").jsonPrimitive.content)
        assertFalse("image_url" in parts[0].jsonObject)
        assertEquals("input_image", parts[1].jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals(
            "data:image/jpeg;base64,AA==",
            parts[1].jsonObject.getValue("image_url").jsonPrimitive.content
        )
        assertFalse("text" in parts[1].jsonObject)

        val assistant = input[1].jsonObject
        assertEquals("assistant", assistant.getValue("role").jsonPrimitive.content)
        assertEquals(
            "output_text",
            assistant.getValue("content").jsonArray[0].jsonObject.getValue("type").jsonPrimitive.content
        )
        val imageOnly = input[2].jsonObject.getValue("content").jsonArray
        assertEquals(1, imageOnly.size)
        assertEquals("input_image", imageOnly[0].jsonObject.getValue("type").jsonPrimitive.content)
    }

    @Test
    fun blankInstructionsAreOmitted() = runBlocking {
        val fake = Fake { _, _ -> 200 to okJson }
        fake.client().complete("   ", messages)

        val body = ChatJson.parseToJsonElement(fake.bodies.single()).jsonObject
        assertFalse("instructions" in body)
    }

    @Test
    fun responsesCompleteRetriesWithinOutputCapAndRemembersIt() = runBlocking {
        val asked = mutableListOf<Int>()
        val fake = Fake { _, body ->
            val max = ChatJson.parseToJsonElement(body).jsonObject
                .getValue("max_output_tokens").jsonPrimitive.int
            asked += max
            if (max > 4096) {
                400 to """{"error":{"message":"max_completion_tokens (8192) exceeds model max_output_tokens (4096)"}}"""
            } else {
                200 to okJson
            }
        }
        val client = fake.client()

        assertTrue(client.complete("", messages) is AiResult.Success)
        assertTrue(client.complete("", messages) is AiResult.Success)
        assertEquals(listOf(8192, 4096, 4096), asked)
        assertEquals(List(3) { "/v1/responses" }, fake.paths)
    }

    @Test
    fun responsesStreamRetriesWithinOutputCap() = runBlocking {
        val asked = mutableListOf<Int>()
        val payload =
            event("""{"type":"response.output_text.delta","delta":"성공"}""") +
                event("""{"type":"response.completed","response":{}}""")
        val fake = Fake { _, body ->
            val max = ChatJson.parseToJsonElement(body).jsonObject
                .getValue("max_output_tokens").jsonPrimitive.int
            asked += max
            if (max > 4096) {
                422 to """{"error":{"message":"max_completion_tokens (8192) exceeds model max_output_tokens (4096)"}}"""
            } else {
                200 to payload
            }
        }
        val text = StringBuilder()
        val errors = mutableListOf<AiError>()

        fake.client().stream(
            systemPrompt = "",
            messages = messages,
            onText = { text.append(it) },
            onError = { errors += it }
        ).collect()

        assertEquals("성공", text.toString())
        assertEquals(listOf(8192, 4096), asked)
        assertTrue(errors.isEmpty())
    }

    @Test
    fun failedCompleteReturnsProviderError() = runBlocking {
        val fake = Fake { _, _ ->
            200 to """{"status":"failed","error":{"message":"응답 생성에 실패했습니다."}}"""
        }
        assertEquals(
            AiResult.Failure(AiError.Provider(502, "응답 생성에 실패했습니다.")),
            fake.client().complete("", messages)
        )
    }

    @Test
    fun failedAndErrorStreamEventsReturnProviderErrors() = runBlocking {
        val events = listOf(
            """{"type":"response.failed","response":{"error":{"message":"응답 생성에 실패했습니다."}}}""",
            """{"type":"error","message":"응답 생성에 실패했습니다."}""",
            """{"type":"error","error":{"message":"응답 생성에 실패했습니다."}}"""
        )
        for (json in events) {
            val fake = Fake { _, _ -> 200 to event(json) }
            val errors = mutableListOf<AiError>()
            fake.client().stream(
                systemPrompt = "",
                messages = messages,
                onText = {},
                onError = { errors += it }
            ).collect()
            assertEquals(listOf<AiError>(AiError.Provider(502, "응답 생성에 실패했습니다.")), errors)
        }
    }

    @Test
    fun modelOverrideIsResolvedByTheConfigurationProvider() = runBlocking {
        val fake = Fake { _, _ -> 200 to okJson }
        val selected = mutableListOf<String?>()
        val client = OpenAiCompatibleClient(
            client = fake.http,
            configProvider = { modelKey ->
                selected += modelKey
                ProviderConfig(
                    baseUrl = "https://other.example.com/v1",
                    apiKey = "test-key",
                    model = "provider/model",
                    apiType = ApiType.RESPONSES,
                    modelKey = modelKey ?: "@omni/provider/model"
                )
            }
        )
        client.complete("", messages, model = "@omni/provider/model")

        assertEquals(listOf<String?>("@omni/provider/model"), selected)
        val body = ChatJson.parseToJsonElement(fake.bodies.single()).jsonObject
        assertEquals("provider/model", body.getValue("model").jsonPrimitive.content)
    }
}
