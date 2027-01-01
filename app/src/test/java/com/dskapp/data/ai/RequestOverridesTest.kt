package com.dskapp.data.ai

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Values the user typed for a server must not be "negotiated" into wrong knowledge about a model. */
class RequestOverridesTest {

    private val bodies = mutableListOf<JsonObject>()

    private fun client(extra: JsonObject, memory: CapabilityMemory, message: String) = OpenAiCompatibleClient(
        client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer().also { chain.request().body!!.writeTo(it) }
            bodies += Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(400).message("x")
                .body("""{"error":{"message":"$message"}}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build(),
        configProvider = { ProviderConfig("https://a.example/v1", "k", "m", ApiType.CHAT, extraParams = extra) },
        capabilities = memory
    )

    private fun ask(client: OpenAiCompatibleClient, effort: EffortChoice) = runBlocking {
        client.complete("s", listOf(AiMessage(AiRole.USER, "q")), options = RequestOptions(effort))
    }

    @Test
    fun typedEffortIsSentOnceAndTeachesNothing() {
        val memory = CapabilityMemory.InMemory()
        val extra = JsonObject(mapOf("reasoning_effort" to JsonPrimitive("max")))
        // stream() has no thinking-budget retry; complete() may add one.
        ask(client(extra, memory, "reasoning_effort must be one of low, high"), EffortChoice.MAX)
        assertEquals(EffortSupport(), memory.effort("m"))
        assertTrue("sent ${bodies.size}", bodies.size <= 2)
    }

    @Test
    fun typedTokenLimitIsNotLearned() {
        val memory = CapabilityMemory.InMemory()
        val extra = JsonObject(mapOf("max_tokens" to JsonPrimitive(60000)))
        ask(client(extra, memory, "max_tokens (60000) exceeds model max_output_tokens (4096)"), EffortChoice.SERVER_DEFAULT)
        assertEquals(null, memory.outputCap("m"))
    }

    @Test
    fun parameterComplaintDoesNotBlameTheModel() {
        val result = ask(
            client(JsonObject(emptyMap()), CapabilityMemory.InMemory(), "temperature is not supported with this model"),
            EffortChoice.SERVER_DEFAULT
        ) as AiResult.Failure
        assertTrue("was ${result.error}", result.error is AiError.Provider)
    }
}
