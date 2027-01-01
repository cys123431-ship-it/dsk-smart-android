package com.dskapp.data.document

import com.dskapp.data.chat.Attachment
import com.dskapp.data.export.ExportFormat
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What the user asked for. Several [requests] make several documents in one archive. */
@Serializable
data class DocumentSpec(
    val request: String,
    val formats: List<ExportFormat> = listOf(ExportFormat.WORD),
    val model: String? = null,
    /** Wanted length in characters; null lets the model decide. */
    val length: Int? = null,
    /** Show the outline and wait for approval before writing. */
    val reviewPlan: Boolean = true,
    /** Ask a model to read the whole document for gaps and contradictions. */
    val deepCheck: Boolean = true,
    val tableOfContents: Boolean = true,
    val pageNumbers: Boolean = true,
    /** Let the model ask for pictures where they help; needs a model that draws. */
    val pictures: Boolean = false,
    /** Files the document is based on, or the document to rewrite. */
    val sources: List<Attachment> = emptyList(),
    val zip: Boolean = false
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
        fun decode(text: String): DocumentSpec = json.decodeFromString(serializer(), text)
    }
}
