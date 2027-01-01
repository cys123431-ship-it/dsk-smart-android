package com.dskapp.data.work

import com.dskapp.data.ai.Prompts
import com.dskapp.data.chat.AttachmentCodec
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.document.DocumentOutline
import com.dskapp.data.tools.ToolProtocol
import com.dskapp.data.tools.ToolRunner
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class TaskRole(val name: String, val instructions: String = "", val model: String? = null, val useTools: Boolean = true)

@Serializable
data class TaskSpec(
    val request: String,
    /** Plans and writes the final answer. */
    val model: String,
    val reviewPlan: Boolean = true,
    /** Who may take part; the planner hands each step to one of them. Empty lets the model decide. */
    val roles: List<TaskRole> = emptyList(),
    /** Models that check the result before it is finished. */
    val reviewers: List<String> = emptyList(),
    val useTools: Boolean = true,
    val useWeb: Boolean = true,
    /** Text of files and messages the task is about. */
    val material: String = ""
) {
    fun encode(): String = Json.encodeToString(serializer(), this)
}

/**
 * Splits a big request into steps, does them one after the other with the model and role each
 * step names, has other models check the outcome, and puts one answer together.
 */
class TaskHandler(
    private val chats: ChatRepository,
    /** Tools that may run without asking, as nobody is there to ask. */
    private val tools: suspend (WorkJob) -> ToolRunner,
    private val search: suspend (List<String>, Boolean) -> String
) : WorkHandler {

    override val kind = KIND

    override suspend fun run(job: WorkJob): WorkHandler.Outcome {
        val spec = decode(job.payload.spec)
        if (job.payload.steps.isEmpty()) {
            plan(job, spec)
            if (spec.reviewPlan) return WorkHandler.Outcome.REVIEW
        }
        val runner = if (spec.useTools) tools(job) else null
        for (index in job.payload.steps.indices) {
            val step = job.payload.steps[index]
            if (step.state == StepState.DONE) continue
            job.save(job.payload.withStep(index, step.copy(state = StepState.RUNNING)), "${index + 1}/${job.payload.steps.size} ${step.title}")
            val role = spec.roles.firstOrNull { it.name == step.role }
            val own = runner.takeIf { role?.useTools != false }
            val answer = job.ask(
                system = system(role, own, spec.useWeb),
                prompt = stepPrompt(job, spec, index),
                model = step.model ?: role?.model ?: spec.model,
                feature = FEATURE,
                tools = own,
                search = search.takeIf { spec.useWeb }
            )
            // Instructions may have been added while the model was writing: read the payload again.
            job.save(job.payload.withStep(index, step.copy(state = StepState.DONE, result = answer.text)))
        }
        finish(job, spec, runner)
        return WorkHandler.Outcome.DONE
    }

    private suspend fun plan(job: WorkJob, spec: TaskSpec) {
        job.status("작업을 나누고 있습니다")
        val who = if (spec.roles.isEmpty()) {
            "각 단계에 어울리는 역할 이름(예: 조사, 작성, 검토)을 붙이세요."
        } else {
            "role 은 다음 가운데 하나입니다: " + spec.roles.joinToString(", ") { it.name }
        }
        val answer = job.ask(
            system = "당신은 일을 나누는 사람입니다. 서로 겹치지 않고 차례대로 하면 요청이 모두 끝나는 단계로 나눕니다. 간단한 일은 한두 단계로 충분합니다.",
            prompt = "요청:\n${Prompts.fenced(spec.request)}" +
                (if (spec.material.isBlank()) "" else "\n\n자료(앞부분):\n${Prompts.fenced(spec.material.take(20_000))}") +
                "\n\n$who 최대 $MAX_STEPS 단계. JSON 하나로만 답하세요: " +
                "{\"title\":\"작업 이름\",\"steps\":[{\"title\":\"단계 이름\",\"brief\":\"할 일과 내놓을 결과\",\"role\":\"역할\"}]}",
            model = spec.model,
            feature = FEATURE
        ).text
        val root = DocumentOutline.jsonObject(answer)
        val steps = (root?.get("steps") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { step ->
            val title = step.text("title").ifBlank { return@mapNotNull null }
            WorkStep(title.take(80), step.text("brief"), step.text("role").ifBlank { null })
        }.take(MAX_STEPS).ifEmpty { listOf(WorkStep("요청 처리", spec.request)) }
        job.save(job.payload.copy(steps = steps, title = root?.text("title").orEmpty().take(60)), "계획을 만들었습니다")
    }

    private fun stepPrompt(job: WorkJob, spec: TaskSpec, index: Int): String = buildString {
        val payload = job.payload
        appendLine("전체 요청:").appendLine(Prompts.fenced(spec.request))
        if (spec.material.isNotBlank()) appendLine("\n자료:").appendLine(Prompts.fenced(spec.material.take(MAX_MATERIAL)))
        appendLine("\n계획:")
        payload.steps.forEachIndexed { i, step -> appendLine("${i + 1}. ${step.title}") }
        val done = payload.steps.take(index).filter { it.result.isNotBlank() }
        if (done.isNotEmpty()) {
            appendLine("\n앞 단계의 결과:")
            // The latest results matter most; earlier ones are shortened when there is much.
            val room = MAX_MATERIAL / done.size
            done.forEach { appendLine("[${it.title}]").appendLine(Prompts.fenced(it.result.take(room))) }
        }
        appendNotes(payload)
        val step = payload.steps[index]
        appendLine("\n지금 할 단계: ${index + 1}. ${step.title}")
        if (step.brief.isNotBlank()) appendLine(step.brief)
        append("이 단계의 결과만 답하세요. 하지 못한 것은 하지 못했다고 적으세요.")
    }

    private fun StringBuilder.appendNotes(payload: WorkPayload) {
        if (payload.notes.isEmpty()) return
        appendLine("\n사용자가 작업 도중에 덧붙인 지시(앞의 계획보다 우선합니다):")
        payload.notes.forEach { appendLine("- $it") }
    }

    private suspend fun finish(job: WorkJob, spec: TaskSpec, runner: ToolRunner?) {
        job.status("결과를 하나로 모으고 있습니다")
        val results = job.payload.steps.joinToString("\n\n") { "[${it.title}]\n${Prompts.fenced(it.result)}" }
        var final = job.payload.result
        if (job.payload.phase.isEmpty()) {
            final = if (job.payload.steps.size == 1) job.payload.steps[0].result else job.ask(
                system = "여러 단계의 결과를 사용자에게 줄 답 하나로 정리합니다. 중요한 내용을 빠뜨리지 않고, 결과끼리 어긋나면 어긋난다고 밝힙니다.",
                prompt = buildString {
                    appendLine("요청:").appendLine(Prompts.fenced(spec.request))
                    appendNotes(job.payload)
                    appendLine("\n단계별 결과:").appendLine(results)
                    append("\n최종 답만 쓰세요.")
                },
                model = spec.model, feature = FEATURE
            ).text
            job.save(job.payload.copy(result = final, phase = PHASE_REVIEW))
        }
        // What the writer knew: without it a right answer looks wrong to the one who checks it.
        val context = buildString {
            appendLine("요청:").appendLine(Prompts.fenced(spec.request))
            if (spec.material.isNotBlank()) appendLine("\n자료:").appendLine(Prompts.fenced(spec.material.take(MAX_MATERIAL)))
            appendNotes(job.payload)
        }
        if (job.payload.phase == PHASE_REVIEW) {
            // Each opinion is saved when it arrives, so a job that stops here does not pay twice.
            for (reviewer in spec.reviewers.distinct().drop(job.payload.findings.size)) {
                job.status("다른 모델이 검토하고 있습니다")
                val opinion = "[${com.dskapp.data.settings.ServerPresets.shortName(reviewer)}] " + job.ask(
                    system = "남이 쓴 답을 검토합니다. 사실 오류, 빠진 것, 요청과 다른 것만 근거와 함께 짧게 적습니다. 문제가 없으면 '문제 없음' 이라고만 답합니다.",
                    prompt = "$context\n답:\n${Prompts.fenced(final)}",
                    model = reviewer, feature = FEATURE, search = search.takeIf { spec.useWeb }
                ).text.trim()
                job.save(job.payload.copy(findings = job.payload.findings + opinion))
            }
            job.save(job.payload.copy(phase = if (job.payload.findings.any { "문제 없음" !in it.take(80) }) PHASE_FIX else PHASE_DONE))
        }
        if (job.payload.phase == PHASE_FIX) {
            val findings = job.payload.findings
            job.status("검토 의견을 반영하고 있습니다")
            final = job.ask(
                system = "검토 의견을 보고 답을 고칩니다. 맞는 지적만 반영하고 틀린 지적은 무시합니다. 나머지 내용은 그대로 둡니다.",
                prompt = "$context\n지금 답:\n${Prompts.fenced(final)}\n\n검토 의견:\n${Prompts.fenced(findings.joinToString("\n\n"))}\n\n고친 답 전체만 쓰세요.",
                model = spec.model, feature = FEATURE
            ).text
        }
        job.save(job.payload.copy(result = final, phase = PHASE_DONE), "끝났습니다")
        job.item.conversationId?.let { chats.appendMessage(it, "assistant", final, AttachmentCodec.encode(runner?.attachments.orEmpty())) }
    }

    private fun system(role: TaskRole?, runner: ToolRunner?, web: Boolean): String = buildString {
        append("당신은 나누어 맡은 단계를 정확히 해내는 조수입니다. 한국어로 답하고 모르는 것을 지어내지 않습니다.")
        if (role != null) append("\n\n맡은 역할: ${role.name}\n${role.instructions}")
        if (web) append("\n\n").append(com.dskapp.data.search.SearchProtocol.instructions(com.dskapp.data.search.SearchProtocol.todayInKorea()))
        if (runner != null && runner.specs.isNotEmpty()) append("\n\n").append(ToolProtocol.instructions(runner.specs))
    }

    private fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()

    companion object {
        const val KIND = "task"
        private const val FEATURE = "여러 단계 작업"
        private const val PHASE_REVIEW = "review"
        private const val PHASE_FIX = "fix"
        private const val PHASE_DONE = "done"
        private const val MAX_STEPS = 12

        /** More than this does not fit next to the other steps in the models' window. */
        const val MAX_MATERIAL = 60_000
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        fun decode(spec: String): TaskSpec = json.decodeFromString(TaskSpec.serializer(), spec)
    }
}
