package com.dskapp.data.tools

import com.dskapp.data.chat.Attachment
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** When a tool may run. */
@Serializable
enum class ToolPolicy(val label: String) {
    ASK("물어보고 실행"),
    ALLOW("묻지 않고 실행"),
    OFF("쓰지 않음")
}

/** What a model is told about a tool. [name] is unique among the tools of one answer. */
data class ToolSpec(
    val name: String,
    val title: String,
    val description: String,
    /** JSON schema of the arguments. */
    val schema: JsonObject,
    /** Who runs it: "앱" or the name of an MCP server. */
    val source: String,
    val policy: ToolPolicy = ToolPolicy.ASK,
    /** What running it can change or cost, for the question to the user; null when it only reads. */
    val effect: String? = null,
    /** Runs this tool without asking from now on; null when that cannot be chosen. */
    val allowAlways: (() -> Unit)? = null
)

data class ToolResult(
    val text: String,
    val isError: Boolean = false,
    val attachments: List<Attachment> = emptyList()
)

interface ChatTool {
    val spec: ToolSpec

    suspend fun run(args: JsonObject): ToolResult
}
