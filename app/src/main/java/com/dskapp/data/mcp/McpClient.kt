package com.dskapp.data.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resumeWithException

/** [notRun] is true when the server certainly did not act on the request. */
open class McpError(message: String, val status: Int = 0, val notRun: Boolean = false) : IOException(message)

data class McpServerInfo(val name: String, val version: String, val instructions: String, val hasTools: Boolean, val hasResources: Boolean, val hasPrompts: Boolean)
data class McpCallResult(val text: String, val isError: Boolean, val images: List<McpImage>)
data class McpImage(val mimeType: String, val base64: String)

/**
 * A client for MCP servers on the network: streamable HTTP, and the older transport with a
 * separate event stream. One session is shared by all calls and opened again when the
 * server forgot it. A tool call is sent again only when it certainly did not run.
 */
class McpClient(
    http: OkHttpClient,
    private val url: HttpUrl,
    private val transport: McpTransport,
    /** Header that signs the app in, e.g. "Authorization" to "Bearer …". */
    private val credential: Pair<String, String>?,
    private val appVersion: String
) {
    private val client = http.newBuilder()
        .readTimeout(150, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        // A redirect could carry the credential to another server.
        .followRedirects(false)
        .build()
    private val json = Json { ignoreUnknownKeys = true }
    private val ids = AtomicLong(1)
    private val connecting = Mutex()

    private class Session(val info: McpServerInfo, val id: String?, val version: String, val stream: EventStream?)

    @Volatile
    private var session: Session? = null

    suspend fun connect(): McpServerInfo = open().info

    suspend fun listTools(): List<McpTool> = all("tools/list", "tools").map {
        val hints = it["annotations"] as? JsonObject
        McpTool(
            name = it.str("name"),
            title = it.str("title").ifBlank { hints?.str("title").orEmpty() }.ifBlank { it.str("name") },
            description = it.str("description"),
            schema = it["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()),
            saysReadOnly = (hints?.get("readOnlyHint") as? JsonPrimitive)?.booleanOrNull ?: false,
            saysDestructive = (hints?.get("destructiveHint") as? JsonPrimitive)?.booleanOrNull ?: false
        )
    }.filter { it.name.isNotBlank() }

    suspend fun listResources(): List<McpResource> = all("resources/list", "resources").map {
        McpResource(it.str("uri"), it.str("title").ifBlank { it.str("name") }, it.str("description"), it.str("mimeType"))
    }

    suspend fun listPrompts(): List<McpPrompt> = all("prompts/list", "prompts").map { prompt ->
        McpPrompt(
            prompt.str("name"), prompt.str("title").ifBlank { prompt.str("name") }, prompt.str("description"),
            (prompt["arguments"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map {
                McpPromptArgument(it.str("name"), it.str("description"), (it["required"] as? JsonPrimitive)?.booleanOrNull ?: false)
            }
        )
    }

    suspend fun readResource(uri: String): McpCallResult {
        val result = request("resources/read", buildJsonObject { put("uri", uri) }, mayRepeat = true)
        return content((result["contents"] as? JsonArray).orEmpty().map { item ->
            val part = item as? JsonObject ?: JsonObject(emptyMap())
            val mime = part.str("mimeType").lowercase()
            if ("blob" in part && (mime.startsWith("text/") || listOf("json", "xml", "yaml", "csv").any { it in mime })) {
                val bytes = runCatching { java.util.Base64.getMimeDecoder().decode(part.str("blob")) }.getOrDefault(ByteArray(0))
                buildJsonObject { put("type", "text"); put("text", String(bytes, Charsets.UTF_8)) }
            } else if ("blob" in part) {
                buildJsonObject { put("type", "text"); put("text", "(글이 아닌 파일이라 내용을 보여 줄 수 없습니다: ${mime.ifBlank { "형식 모름" }})") }
            } else {
                buildJsonObject { put("type", "text"); put("text", part.str("text")) }
            }
        }, isError = false)
    }

    /** The prompt's messages as one text. */
    suspend fun getPrompt(name: String, args: Map<String, String>): String {
        val params = buildJsonObject {
            put("name", name)
            putJsonObject("arguments") { args.forEach { (key, value) -> put(key, value) } }
        }
        val messages = (request("prompts/get", params, mayRepeat = true)["messages"] as? JsonArray).orEmpty()
        return messages.mapNotNull { message ->
            val content = (message as? JsonObject)?.get("content")
            val parts = content as? JsonArray ?: listOfNotNull(content)
            content(parts, isError = false).text.ifBlank { null }
        }.joinToString("\n\n")
    }

    suspend fun callTool(name: String, args: JsonObject): McpCallResult {
        val result = request("tools/call", buildJsonObject { put("name", name); put("arguments", args) }, mayRepeat = false)
        val isError = (result["isError"] as? JsonPrimitive)?.booleanOrNull ?: false
        val shown = content((result["content"] as? JsonArray).orEmpty(), isError)
        val structured = result["structuredContent"]
        return if (shown.text.isBlank() && structured != null && structured !is JsonNull) shown.copy(text = structured.toString()) else shown
    }

    /** For good: a connection that is just being made is closed as soon as it is there. */
    fun close() {
        closed = true
        disconnect()
    }

    @Volatile
    private var closed = false

    private fun disconnect() {
        session?.stream?.close()
        session = null
    }

    // ---------------------------------------------------------------- requests

    private suspend fun all(method: String, field: String): List<JsonObject> {
        val items = mutableListOf<JsonObject>()
        var cursor: String? = null
        for (page in 1..MAX_PAGES) {
            val result = request(method, buildJsonObject { cursor?.let { put("cursor", it) } }, mayRepeat = true)
            items += (result[field] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            cursor = result.str("nextCursor").ifBlank { null } ?: break
        }
        return items
    }

    private suspend fun request(method: String, params: JsonObject, mayRepeat: Boolean): JsonObject {
        val current = open()
        return try {
            exchange(current.stream, current.id, current.version, method, params)
        } catch (e: McpError) {
            // 404 means the server forgot the session and did nothing; a refused connection too.
            val forgotten = e.status == 404 && current.id != null
            if (!forgotten && !e.notRun && !(mayRepeat && e.status == 0)) throw e
            connecting.withLock {
                if (session === current) disconnect()
            }
            val fresh = open()
            exchange(fresh.stream, fresh.id, fresh.version, method, params)
        }
    }

    private suspend fun open(): Session = session ?: connecting.withLock {
        session ?: when (transport) {
            McpTransport.HTTP -> handshake(null)
            McpTransport.SSE -> handshake(openStream())
            McpTransport.AUTO -> try {
                handshake(null)
            } catch (e: McpError) {
                // Servers with only the old transport refuse the POST this way.
                if (e.status !in setOf(400, 404, 405)) throw e
                try {
                    handshake(openStream())
                } catch (_: McpError) {
                    throw e
                }
            }
        }.also {
            session = it
            if (closed) {
                disconnect()
                throw McpError("서버 설정이 바뀌어 연결을 끊었습니다.")
            }
        }
    }

    private suspend fun handshake(stream: EventStream?): Session {
        try {
            var sessionId: String? = null
            val params = buildJsonObject {
                put("protocolVersion", PROTOCOL)
                putJsonObject("capabilities") {}
                putJsonObject("clientInfo") { put("name", "dsk-smart-android"); put("version", appVersion) }
            }
            val result = exchange(stream, null, null, "initialize", params) { sessionId = it }
            val version = result.str("protocolVersion").ifBlank { PROTOCOL }
            val about = result["serverInfo"] as? JsonObject ?: JsonObject(emptyMap())
            val can = result["capabilities"] as? JsonObject ?: JsonObject(emptyMap())
            val info = McpServerInfo(
                about.str("title").ifBlank { about.str("name") }, about.str("version"), result.str("instructions"),
                "tools" in can, "resources" in can, "prompts" in can
            )
            val note = buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") }
            send(post(stream?.target ?: url, note, sessionId, version)) { }
            return Session(info, sessionId, version, stream)
        } catch (e: Exception) {
            stream?.close()
            throw e
        }
    }

    private suspend fun exchange(
        stream: EventStream?, sessionId: String?, version: String?, method: String, params: JsonObject, onSession: (String?) -> Unit = {}
    ): JsonObject {
        val id = ids.getAndIncrement()
        val message = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        val answer: JsonObject = if (stream != null) {
            val waiting = stream.expect(id)
            try {
                // On a stream that has already ended this throws here, before anything was sent.
                if (waiting.isCompleted) waiting.await()
                send(post(stream.target ?: url, message, sessionId, version)) { }
                withTimeoutOrNull(REPLY_TIMEOUT_MS) { waiting.await() } ?: throw McpError("서버가 제때 답하지 않았습니다.")
            } finally {
                stream.forget(id)
            }
        } else {
            send(post(url, message, sessionId, version)) { response ->
                onSession(response.header("Mcp-Session-Id"))
                val body = response.body ?: throw McpError("서버가 빈 답을 보냈습니다.")
                if (body.contentType()?.subtype.equals("event-stream", ignoreCase = true)) {
                    var found: JsonObject? = null
                    readEvents(body.source()) { _, data ->
                        found = messages(data).firstOrNull { it.isAnswerTo(id) }
                        found == null
                    }
                    found
                } else {
                    messages(body.string()).firstOrNull { it.isAnswerTo(id) }
                } ?: throw McpError("서버가 요청에 대한 답을 보내지 않고 연결을 끝냈습니다.")
            }
        }
        (answer["error"] as? JsonObject)?.let { problem ->
            val code = (problem["code"] as? JsonPrimitive)?.intOrNull
            throw McpError("서버가 거절했습니다: ${problem.str("message").take(300)} (${code ?: "?"})", status = -1)
        }
        return answer["result"] as? JsonObject ?: JsonObject(emptyMap())
    }

    private fun JsonObject.isAnswerTo(id: Long): Boolean =
        "method" !in this && (this["id"] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() } == id

    private fun messages(text: String): List<JsonObject> {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull()
        return when (root) {
            is JsonObject -> listOf(root)
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
    }

    // ---------------------------------------------------------------- transport

    private fun post(target: HttpUrl, body: JsonObject, sessionId: String?, version: String?): Request = base(target)
        .header("Accept", "application/json, text/event-stream")
        .apply {
            sessionId?.let { header("Mcp-Session-Id", it) }
            version?.let { header("MCP-Protocol-Version", it) }
        }
        .post(body.toString().toRequestBody("application/json".toMediaType()))
        .build()

    private fun base(target: HttpUrl) = Request.Builder().url(target).apply { credential?.let { (name, value) -> header(name, value) } }

    /** Runs [read] on the response of a successful request; cancelling the coroutine ends the call. */
    private suspend fun <T> send(request: Request, read: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
        val call = client.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                val neverConnected = e is java.net.ConnectException || e is java.net.UnknownHostException
                if (waiting.isActive) waiting.resumeWithException(McpError("서버에 연결할 수 없습니다: ${e.message.orEmpty().take(150)}", notRun = neverConnected))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw refused(it)
                        read(it)
                    }
                }
                if (!waiting.isActive) return
                result.fold(
                    onSuccess = { waiting.resumeWith(Result.success(it)) },
                    onFailure = { waiting.resumeWithException(it as? McpError ?: McpError("연결이 도중에 끊겼습니다.")) }
                )
            }
        })
    }

    private fun refused(response: Response): McpError {
        val detail = runCatching { response.peekBody(2_000).string() }.getOrDefault("").replace(Regex("\\s+"), " ").take(200)
        val text = when (response.code) {
            401 -> "로그인이 필요하거나 키가 맞지 않습니다."
            403 -> "이 키로는 쓸 수 없습니다."
            404 -> "이 주소에 MCP 서버가 없습니다."
            in 300..399 -> "서버 주소가 바뀌었습니다: ${response.header("Location").orEmpty().take(150)}"
            429 -> "요청이 너무 많습니다. 잠시 뒤 다시 해 주세요."
            else -> "서버 오류(${response.code})"
        }
        return McpError(if (response.code in 300..404) text else "$text $detail".trim(), response.code)
    }

    private suspend fun openStream(): EventStream {
        val stream = EventStream()
        try {
            val target = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { stream.ready.await() } ?: throw McpError("서버가 접속 정보를 보내지 않았습니다.")
            stream.target = target
            return stream
        } catch (e: Exception) {
            stream.close()
            throw e
        }
    }

    /** The long-lived answer channel of the older transport. */
    private inner class EventStream {
        val ready = CompletableDeferred<HttpUrl>()

        @Volatile
        var target: HttpUrl? = null
        private val waiting = ConcurrentHashMap<Long, CompletableDeferred<JsonObject>>()

        @Volatile
        private var ended = false

        private val call = client.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()
            .newCall(base(url).header("Accept", "text/event-stream").build())

        init {
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = end(McpError("서버에 연결할 수 없습니다.", notRun = true))

                override fun onResponse(call: Call, response: Response) {
                    val problem = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw refused(it)
                            val source = it.body?.source() ?: throw McpError("서버가 빈 답을 보냈습니다.")
                            readEvents(source) { event, data ->
                                if (event == "endpoint") accept(data) else deliver(data)
                                true
                            }
                        }
                    }.exceptionOrNull()
                    end(problem as? McpError ?: McpError("서버와의 연결이 끊겼습니다."))
                }
            })
        }

        private fun accept(data: String) {
            val found = url.resolve(data.trim())
            // The credential goes to this address: it must be the server the user entered.
            if (found == null || found.host != url.host || found.port != url.port || found.scheme != url.scheme) {
                ready.completeExceptionally(McpError("서버가 다른 주소로 보내라고 해서 연결하지 않았습니다."))
            } else {
                ready.complete(found)
            }
        }

        private fun deliver(data: String) {
            for (message in messages(data)) {
                val id = (message["id"] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() } ?: continue
                if ("method" !in message) waiting.remove(id)?.complete(message)
            }
        }

        fun expect(id: Long): CompletableDeferred<JsonObject> {
            val answer = CompletableDeferred<JsonObject>()
            waiting[id] = answer
            if (ended) answer.completeExceptionally(McpError("서버와의 연결이 끊겼습니다.", notRun = true))
            return answer
        }

        fun forget(id: Long) {
            waiting.remove(id)
        }

        private fun end(reason: McpError) {
            ended = true
            ready.completeExceptionally(reason)
            waiting.values.forEach { it.completeExceptionally(reason) }
            waiting.clear()
            if (session?.stream === this) session = null
        }

        fun close() = call.cancel()
    }

    private fun content(parts: List<JsonElement>, isError: Boolean): McpCallResult {
        val text = StringBuilder()
        val images = mutableListOf<McpImage>()
        for (part in parts.mapNotNull { it as? JsonObject }) {
            when (part.str("type")) {
                "text" -> text.append(part.str("text")).append('\n')
                "image" -> images += McpImage(part.str("mimeType").ifBlank { "image/png" }, part.str("data"))
                "resource" -> text.append((part["resource"] as? JsonObject)?.str("text").orEmpty()).append('\n')
                "resource_link" -> text.append(part.str("name")).append(": ").append(part.str("uri")).append('\n')
                else -> text.append("(${part.str("type")} 형식은 표시할 수 없습니다)\n")
            }
        }
        return McpCallResult(text.toString().trim(), isError, images)
    }

    private fun JsonObject.str(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

    internal companion object {
        const val PROTOCOL = "2025-06-18"
        private const val MAX_PAGES = 20
        private const val REPLY_TIMEOUT_MS = 150_000L
        private const val CONNECT_TIMEOUT_MS = 20_000L

        /** Calls [onEvent] with the type and data of each event until it returns false or the stream ends. */
        fun readEvents(source: BufferedSource, onEvent: (String, String) -> Boolean) {
            var event = "message"
            val data = StringBuilder()
            while (true) {
                val line = source.readUtf8Line()
                if (line.isNullOrEmpty()) {
                    if (data.isNotEmpty() && !onEvent(event, data.toString().removeSuffix("\n"))) return
                    if (line == null) return
                    event = "message"
                    data.setLength(0)
                    continue
                }
                val value = line.substringAfter(':', "").removePrefix(" ")
                when (line.substringBefore(':')) {
                    "event" -> event = value
                    "data" -> data.append(value).append('\n')
                }
            }
        }
    }
}
