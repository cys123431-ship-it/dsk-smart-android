package com.dskapp.data.work

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class StepState { PENDING, RUNNING, DONE, FAILED }

/** One part of a long job. Its result is stored as soon as it is finished. */
@Serializable
data class WorkStep(
    val title: String,
    val brief: String = "",
    /** Who does it in a job with roles ("조사", "검토"...); null when roles do not matter. */
    val role: String? = null,
    /** Model key; null uses the job's model. */
    val model: String? = null,
    val state: StepState = StepState.PENDING,
    val result: String = "",
    /** A remark for the user, e.g. that the text was cut off. */
    val note: String? = null
)

/** The JSON kept in [WorkItem.payload]. [spec] belongs to the handler of the job's kind. */
@Serializable
data class WorkPayload(
    val spec: String,
    /** Name of the handler's phase to go on with. */
    val phase: String = "",
    val title: String = "",
    val steps: List<WorkStep> = emptyList(),
    /** Ids in the file library. */
    val files: List<Long> = emptyList(),
    /** What the closing check found, for the user to read. */
    val findings: List<String> = emptyList(),
    /** What the closing check still has to repair, as "step index|problem". */
    val repairs: List<String> = emptyList(),
    /** Final text of a job that does not end in files. */
    val result: String = "",
    /** What the user added while the job was running. */
    val notes: List<String> = emptyList(),
    /** The job pauses when it has cost this much. */
    val maxCostUsd: Double? = null,
    /** The user has not approved the plan yet; stays true when the job is cancelled meanwhile. */
    val awaitsApproval: Boolean = false
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    fun withStep(index: Int, step: WorkStep): WorkPayload =
        copy(steps = steps.mapIndexed { i, old -> if (i == index) step else old })

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }

        fun decode(text: String): WorkPayload = json.decodeFromString(serializer(), text)
        fun decodeOrNull(text: String): WorkPayload? = runCatching { decode(text) }.getOrNull()
    }
}
