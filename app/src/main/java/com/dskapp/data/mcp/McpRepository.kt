package com.dskapp.data.mcp

import android.content.Context
import androidx.core.content.edit
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.chat.Attachment
import com.dskapp.data.chat.AttachmentKind
import com.dskapp.data.log.ErrorLog
import com.dskapp.data.settings.KeystoreCipher
import com.dskapp.data.tools.ChatTool
import com.dskapp.data.tools.ToolPolicy
import com.dskapp.data.tools.ToolResult
import com.dskapp.data.tools.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The MCP servers the user added, their connections, and what each of their tools may do. */
class McpRepository(context: Context, private val http: OkHttpClient, private val appVersion: String) {

    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("mcp", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val clients = ConcurrentHashMap<String, McpClient>()

    private val _servers = MutableStateFlow(
        prefs.getString(KEY_SERVERS, null)
            ?.let { runCatching { json.decodeFromString(ListSerializer(McpServer.serializer()), it) }.getOrNull() }.orEmpty()
    )
    val servers: StateFlow<List<McpServer>> = _servers.asStateFlow()

    fun hasSecret(id: String): Boolean = prefs.contains(secretKey(id))

    /**
     * Adds or changes a server. [secret] null keeps the stored one, unless the server now lives
     * at another address: a key is never sent somewhere the user did not enter it for.
     */
    fun save(server: McpServer, secret: String?): McpServer {
        val url = checkAddress(server.url, server.auth)
        if (server.auth == McpAuth.HEADER) {
            require(server.headerName.matches(Regex("[A-Za-z0-9-]{1,60}"))) { "헤더 이름은 영문, 숫자, - 만 쓸 수 있습니다." }
        }
        val id = server.id.ifBlank { UUID.randomUUID().toString().take(8) }
        val before = _servers.value.firstOrNull { it.id == id }
        val moved = before != null && before.url.toHttpUrlOrNull()?.let { it.host == url.host && it.port == url.port && it.scheme == url.scheme } != true
        val named = server.copy(id = id, name = server.name.trim().ifBlank { url.host }, url = url.toString())
        // What was allowed was allowed for the tools of the old address.
        val saved = if (before == null || named.reaches(before)) named else named.copy(
            tools = emptyList(), resources = emptyList(), prompts = emptyList(), permissions = emptyMap(), checkedAt = 0L, problem = null
        )
        prefs.edit {
            when {
                server.auth == McpAuth.NONE -> remove(secretKey(id))
                !secret.isNullOrBlank() -> putString(secretKey(id), cipher.encrypt(secret.trim()))
                moved -> remove(secretKey(id))
            }
        }
        drop(id)
        update { list -> if (list.any { it.id == id }) list.map { if (it.id == id) saved else it } else list + saved }
        return saved
    }

    fun remove(id: String) {
        prefs.edit { remove(secretKey(id)) }
        drop(id)
        update { list -> list.filterNot { it.id == id } }
    }

    fun setEnabled(id: String, enabled: Boolean) = change(id) { it.copy(isEnabled = enabled) }

    fun setPolicy(id: String, tool: McpTool, policy: ToolPolicy) = change(id) {
        it.copy(permissions = it.permissions + (tool.name to McpPermission(policy, tool.fingerprint)))
    }

    /** Connects and reads the lists of tools, resources and prompts again. */
    suspend fun refresh(id: String): Result<McpServerInfo> {
        val server = _servers.value.firstOrNull { it.id == id } ?: return Result.failure(McpError("없는 서버입니다."))
        return try {
            val client = client(server)
            val info = client.connect()
            val tools = if (info.hasTools) client.listTools() else emptyList()
            // These two are extras: a server that fails on them is still useful.
            val resources = if (info.hasResources) optional { client.listResources() } else emptyList()
            val prompts = if (info.hasPrompts) optional { client.listPrompts() } else emptyList()
            change(id) {
                if (!it.reaches(server)) it else it.copy(
                    tools = tools.take(MAX_TOOLS), resources = resources.take(MAX_ITEMS), prompts = prompts.take(MAX_ITEMS),
                    checkedAt = System.currentTimeMillis(), problem = null
                )
            }
            Result.success(info)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ErrorLog.record("mcp", "${server.name}: ${e.message}")
            change(id) { if (!it.reaches(server)) it else it.copy(problem = e.message ?: "연결하지 못했습니다.", checkedAt = System.currentTimeMillis()) }
            Result.failure(e)
        }
    }

    private suspend fun <T> optional(read: suspend () -> List<T>): List<T> = try {
        read()
    } catch (e: McpError) {
        emptyList()
    }

    suspend fun readResource(id: String, uri: String): McpCallResult = client(server(id)).readResource(uri)
    suspend fun getPrompt(id: String, name: String, args: Map<String, String>): String = client(server(id)).getPrompt(name, args)

    /** The tools of the servers in [chosen], or of every enabled server when it is null. */
    suspend fun tools(chosen: Collection<String>?): List<ChatTool> {
        val wanted = { _servers.value.filter { if (chosen == null) it.isEnabled else it.id in chosen } }
        val now = System.currentTimeMillis()
        for (server in wanted()) {
            val stale = if (server.problem != null) now - server.checkedAt > RETRY_MS else now - server.checkedAt > REFRESH_MS
            if (stale) refresh(server.id)
        }
        val names = HashSet<String>()
        return wanted().flatMap { server ->
            server.tools.filter { server.policyOf(it) != ToolPolicy.OFF }.map { tool ->
                var name = wireName(server, tool)
                while (!names.add(name)) name += "_"
                RemoteTool(server, tool, name)
            }
        }
    }

    private inner class RemoteTool(private val server: McpServer, private val tool: McpTool, name: String) : ChatTool {
        override val spec = ToolSpec(
            name = name,
            title = tool.title,
            description = tool.description,
            schema = tool.schema,
            source = server.name,
            policy = server.policyOf(tool),
            // Deleting is asked about every time, unless the user changed it on the server's own page.
            allowAlways = if (tool.saysDestructive) null else { { setPolicy(server.id, tool, ToolPolicy.ALLOW) } },
            effect = if (tool.saysReadOnly) "서버는 읽기만 한다고 설명합니다." else if (tool.saysDestructive) "⚠ 내용을 지우거나 덮어쓸 수 있습니다. 되돌릴 수 없을지 모릅니다." else "${server.name} 에서 내용을 바꾸거나 보낼 수 있습니다."
        )

        override suspend fun run(args: JsonObject): ToolResult {
            val now = server(server.id)
            if (!now.reaches(server)) throw McpError("서버 주소가 바뀌어 실행하지 않았습니다. 다시 물어봐 주세요.")
            val result = client(now).callTool(tool.name, args)
            val files = result.images.take(MAX_IMAGES).mapNotNull { saveImage(it) }
            val note = if (files.isEmpty()) "" else "\n(그림 ${files.size}개를 사용자에게 보여 줬습니다.)"
            return ToolResult((result.text + note).trim(), result.isError, files)
        }
    }

    private suspend fun saveImage(image: McpImage): Attachment? = withContext(Dispatchers.IO) {
        val extension = when (image.mimeType.lowercase()) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> return@withContext null
        }
        runCatching {
            val bytes = Base64.getMimeDecoder().decode(image.base64)
            require(bytes.size in 1..MAX_IMAGE_BYTES)
            val file = AttachmentStore.newAttachmentFile(app, extension)
            file.writeBytes(bytes)
            Attachment(AttachmentKind.IMAGE, file.absolutePath, "도구가 만든 그림.$extension", image.mimeType, bytes.size.toLong())
        }.getOrNull()
    }

    private fun server(id: String): McpServer = _servers.value.firstOrNull { it.id == id } ?: throw McpError("지운 서버입니다.")

    private fun client(server: McpServer): McpClient = clients.getOrPut(server.id) {
        val secret = prefs.getString(secretKey(server.id), null)?.let(cipher::decrypt)
        val credential = when (server.auth) {
            McpAuth.NONE -> null
            McpAuth.BEARER -> "Authorization" to "Bearer ${secret ?: throw McpError("저장된 토큰이 없습니다. 서버 설정에서 다시 입력해 주세요.")}"
            McpAuth.HEADER -> server.headerName to (secret ?: throw McpError("저장된 키가 없습니다. 서버 설정에서 다시 입력해 주세요."))
        }
        McpClient(http, checkAddress(server.url, server.auth), server.transport, credential, appVersion)
    }

    private fun drop(id: String) {
        clients.remove(id)?.close()
    }

    private fun change(id: String, change: (McpServer) -> McpServer) = update { list -> list.map { if (it.id == id) change(it) else it } }

    @Synchronized
    private fun update(change: (List<McpServer>) -> List<McpServer>) {
        val updated = change(_servers.value)
        prefs.edit { putString(KEY_SERVERS, json.encodeToString(ListSerializer(McpServer.serializer()), updated)) }
        _servers.value = updated
    }

    private fun McpServer.reaches(other: McpServer) = url == other.url && transport == other.transport

    private fun secretKey(id: String) = "secret_enc_$id"

    companion object {
        private const val KEY_SERVERS = "servers"
        private const val REFRESH_MS = 24 * 60 * 60 * 1000L
        private const val RETRY_MS = 5 * 60 * 1000L
        private const val MAX_TOOLS = 100
        private const val MAX_ITEMS = 300
        private const val MAX_IMAGES = 4
        private const val MAX_IMAGE_BYTES = 20_000_000

        /** Plain http only inside a home network or VPN; over the internet everything could be read. */
        fun checkAddress(address: String, auth: McpAuth): HttpUrl {
            val url = address.trim().toHttpUrlOrNull() ?: throw IllegalArgumentException("https:// 로 시작하는 전체 주소를 넣어 주세요.")
            require(url.isHttps || isPrivateHost(url.host)) {
                if (auth == McpAuth.NONE) "인터넷의 서버는 https 주소만 쓸 수 있습니다." else "키를 보내려면 https 주소여야 합니다."
            }
            require(url.username.isEmpty() && url.password.isEmpty()) { "주소에 아이디나 비밀번호를 넣지 마세요. 인증 칸을 쓰세요." }
            return url
        }

        /** Addresses that never leave the local network or the user's VPN. */
        fun isPrivateHost(host: String): Boolean {
            if (host == "localhost" || host == "::1" || host.endsWith(".local") || host.endsWith(".ts.net")) return true
            if (':' in host) return host.startsWith("fe80") || host.startsWith("fd") || host.startsWith("fc")
            val parts = host.split('.').map { it.toIntOrNull() ?: return false }
            if (parts.size != 4 || parts.any { it !in 0..255 }) return false
            val (a, b) = parts
            return a == 10 || a == 127 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 100 && b in 64..127)
        }

        /** Letters every model can repeat: "server__tool". */
        fun wireName(server: McpServer, tool: McpTool): String {
            val clean = { text: String -> text.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_') }
            val owner = clean(server.name).ifBlank { "mcp_${server.id}" }.take(24)
            return "${owner}__${clean(tool.name).take(60)}"
        }
    }
}
