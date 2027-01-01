package com.dskapp.data.mcp

import com.dskapp.data.tools.ToolPolicy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

@Serializable
enum class McpTransport(val label: String) {
    AUTO("자동"),
    HTTP("스트리밍 HTTP"),
    SSE("SSE(옛 방식)")
}

@Serializable
enum class McpAuth(val label: String) {
    NONE("없음"),
    BEARER("토큰(Bearer)"),
    HEADER("직접 정한 헤더")
}

@Serializable
data class McpTool(
    val name: String,
    val title: String,
    val description: String,
    val schema: JsonObject,
    /** What the server claims; shown to the user but never trusted for permissions. */
    val saysReadOnly: Boolean = false,
    /** The server itself warns that this deletes or overwrites something. */
    val saysDestructive: Boolean = false
) {
    /** Changes when the server changes what the tool says it does. */
    val fingerprint: String
        get() = MessageDigest.getInstance("SHA-256").digest("$name\n$description\n$schema".toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }
}

@Serializable
data class McpResource(val uri: String, val title: String, val description: String, val mimeType: String)

@Serializable
data class McpPromptArgument(val name: String, val description: String, val required: Boolean)

@Serializable
data class McpPrompt(val name: String, val title: String, val description: String, val arguments: List<McpPromptArgument>)

/** The user's decision about a tool, valid while the tool stays what it was. */
@Serializable
data class McpPermission(val policy: ToolPolicy, val fingerprint: String)

@Serializable
data class McpServer(
    val id: String,
    val name: String,
    val url: String,
    val transport: McpTransport = McpTransport.AUTO,
    val auth: McpAuth = McpAuth.NONE,
    /** For [McpAuth.HEADER]. */
    val headerName: String = "",
    /** Used in every conversation that does not choose its own servers. */
    val isEnabled: Boolean = true,
    val tools: List<McpTool> = emptyList(),
    val resources: List<McpResource> = emptyList(),
    val prompts: List<McpPrompt> = emptyList(),
    val permissions: Map<String, McpPermission> = emptyMap(),
    val checkedAt: Long = 0,
    /** Why the last connection failed; null when it worked. */
    val problem: String? = null
) {
    /** A tool that changed after the user allowed it is asked about again; switched off stays off. */
    fun policyOf(tool: McpTool): ToolPolicy {
        val decided = permissions[tool.name] ?: return ToolPolicy.ASK
        return if (decided.policy == ToolPolicy.ALLOW && decided.fingerprint != tool.fingerprint) ToolPolicy.ASK else decided.policy
    }
}
