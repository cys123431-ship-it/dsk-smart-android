package com.dskapp.data.document

import android.content.Context
import com.dskapp.data.ai.StopReason
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.chat.Attachment
import com.dskapp.data.chat.AttachmentCodec
import com.dskapp.data.chat.AttachmentKind
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.export.DocumentWriter
import com.dskapp.data.export.ExportOptions
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.media.MediaError
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.work.StepState
import com.dskapp.data.work.WorkHandler
import com.dskapp.data.work.WorkJob
import com.dskapp.data.work.WorkPaused

/**
 * Writes a document part by part: outline, every section, a check, repairs, then the files.
 * Each finished section is stored at once, so a stopped job goes on with the next one.
 */
class DocumentHandler(
    private val context: Context,
    private val library: LibraryRepository,
    private val chats: ChatRepository,
    private val settings: SettingsRepository,
    /** Draws one picture for the document. */
    private val draw: suspend (WorkJob, String) -> LibraryItem
) : WorkHandler {

    override val kind = KIND

    override suspend fun run(job: WorkJob): WorkHandler.Outcome {
        val spec = DocumentSpec.decode(job.payload.spec)
        val sources = readSources(spec.sources)
        // A third of what the model can take in; the rest is for the outline, the instructions and the answer.
        val room = ((settings.infoOf(spec.model ?: settings.state.value.model)?.contextTokens ?: DEFAULT_CONTEXT) / 3).coerceIn(6_000, 120_000)
        fun about(topic: String) = SourcePicker.pick(sources, topic, room)
        if (job.payload.steps.isEmpty()) {
            if (SourcePicker.isTooLong(sources, room)) job.log("자료가 길어 장마다 관련 있는 부분만 골라 보냅니다.")
            plan(job, spec, about(spec.request))
            if (spec.reviewPlan) return WorkHandler.Outcome.REVIEW
        }
        write(job, spec, ::about)
        if (job.payload.phase.isEmpty()) findProblems(job, spec)
        if (job.payload.phase == PHASE_REPAIR) repair(job, spec, ::about)
        export(job, spec)
        return WorkHandler.Outcome.DONE
    }

    private suspend fun plan(job: WorkJob, spec: DocumentSpec, sources: String) {
        job.status("목차를 짜고 있습니다")
        val prompt = DocumentPrompts.outline(spec, sources)
        var outline: DocumentOutline.Outline? = null
        for (attempt in 1..2) {
            outline = DocumentOutline.parse(job.ask(DocumentPrompts.WRITER, prompt, spec.model, FEATURE).text)
            if (outline != null) break
            job.log("목차를 알아볼 수 없어 다시 부탁합니다.")
        }
        val found = outline ?: throw WorkPaused("모델이 목차를 알아볼 수 있는 형태로 주지 않았습니다. 다른 모델로 바꿔 다시 시작해 주세요.")
        job.save(
            job.payload.copy(title = found.title.ifBlank { spec.request.lineSequence().first().take(40) }, steps = found.steps),
            "목차 ${found.steps.size}장을 짰습니다"
        )
        job.log("목차 ${found.steps.size}장")
    }

    private suspend fun write(job: WorkJob, spec: DocumentSpec, about: (String) -> String) {
        for (index in job.payload.steps.indices) {
            val payload = job.payload
            val step = payload.steps[index]
            if (step.state == StepState.DONE) continue
            job.save(
                payload.withStep(index, step.copy(state = StepState.RUNNING)),
                "${index + 1}/${payload.steps.size}장 쓰는 중: ${step.title}"
            )
            val previous = payload.steps.getOrNull(index - 1)?.result?.takeLast(PREVIOUS_CHARS).orEmpty()
            val answer = job.ask(
                DocumentPrompts.WRITER,
                DocumentPrompts.section(spec, payload.title, payload.steps, index, about("${step.title} ${step.brief}"), previous),
                step.model ?: spec.model,
                FEATURE
            )
            val cut = answer.report?.stop.let { it != null && it != StopReason.COMPLETE }
            job.save(
                job.payload.withStep(
                    index,
                    step.copy(
                        state = StepState.DONE,
                        result = withoutOwnHeading(answer.text, step.title),
                        note = "끝까지 받지 못했을 수 있습니다.".takeIf { cut }
                    )
                )
            )
            job.log("${index + 1}장 ${answer.text.length}자")
        }
    }

    private suspend fun findProblems(job: WorkJob, spec: DocumentSpec) {
        job.status("빠지거나 겹친 내용을 찾고 있습니다")
        var problems = DocumentChecker.check(job.payload.steps, spec.length)
        if (spec.deepCheck) {
            val prompt = DocumentPrompts.review(spec, job.payload.title, job.payload.steps)
            val limit = settings.infoOf(spec.model ?: settings.state.value.model)?.contextTokens ?: DEFAULT_CONTEXT
            if (com.dskapp.data.ai.ModelRouter.estimateTokens(prompt) < limit * 0.8) {
                val answer = job.ask(DocumentPrompts.WRITER, prompt, spec.model, FEATURE)
                problems = problems + DocumentOutline.parseProblems(answer.text, job.payload.steps.size)
            } else {
                job.log("문서가 길어 모델의 통째 검사는 건너뛰고 기계 검사만 했습니다.")
            }
        }
        job.save(job.payload.copy(phase = PHASE_REPAIR, repairs = problems.sortedBy { it.section }.map { "${it.section}|${it.text}" }))
    }

    /** Saved after every section, so a job that is paused here goes on with the next one. */
    private suspend fun repair(job: WorkJob, spec: DocumentSpec, about: (String) -> String) {
        while (true) {
            val waiting = job.payload.repairs.ifEmpty { break }
            val index = waiting.first().substringBefore('|').toInt()
            val found = waiting.filter { it.substringBefore('|').toInt() == index }.map { it.substringAfter('|') }
            val step = job.payload.steps[index]
            job.status("고치는 중: ${index + 1}장 ${step.title}")
            val fixed = job.ask(
                DocumentPrompts.WRITER,
                DocumentPrompts.rewrite(job.payload.title, step, found, about("${step.title} ${step.brief}")),
                step.model ?: spec.model,
                FEATURE
            ).text.let { withoutOwnHeading(it, step.title) }
            // A "repair" that loses most of the text is worse than the problem it was to solve.
            val isBetter = fixed.length >= step.result.length * 0.6
            if (!isBetter) job.log("${index + 1}장을 고친 글이 너무 짧아 원래 글을 남겼습니다.")
            val payload = if (isBetter) job.payload.withStep(index, step.copy(result = fixed, note = null)) else job.payload
            job.save(
                payload.copy(
                    repairs = payload.repairs.filter { it.substringBefore('|').toInt() != index },
                    findings = payload.findings + found.map { "${if (isBetter) "고침" else "남음"} · ${index + 1}장: $it" }
                )
            )
        }
        val left = DocumentChecker.check(job.payload.steps, spec.length)
        job.save(
            job.payload.copy(
                phase = PHASE_FILES,
                findings = (job.payload.findings + left.map { "남음 · ${it.section + 1}장: ${it.text}" }).distinct()
            )
        )
        val (fixed, open) = job.payload.findings.partition { it.startsWith("고침") }
        job.log("검사: 문제 ${fixed.size}개를 고쳤고 ${open.size}개가 남았습니다.")
    }

    private suspend fun export(job: WorkJob, spec: DocumentSpec) {
        illustrate(job)
        job.status("파일을 만들고 있습니다")
        val payload = job.payload
        val markdown = assemble(payload.title, payload.steps.map { it.title to it.result })
        val options = ExportOptions(spec.tableOfContents, spec.pageNumbers)
        // Files made before the job was stopped are kept, unless the user deleted one meanwhile.
        val formats = spec.formats.distinct()
        val made = payload.files.mapNotNull { library.get(it) }.toMutableList()
        if (made.size != payload.files.size) made.clear()
        for (format in formats.drop(made.size)) {
            made += library.create(
                name = "${payload.title}.${format.extension}",
                mime = format.mimeType,
                source = "문서 작성",
                model = spec.model ?: settings.state.value.model,
                prompt = spec.request,
                conversationId = job.item.conversationId
            ) { target -> DocumentWriter.write(target, payload.title, markdown, format, options) }
            job.save(payload.copy(files = made.map { it.id }))
        }
        if (spec.zip && formats.size > 1 && made.size == formats.size) made += library.zip(made.toList(), payload.title)
        job.save(payload.copy(files = made.map { it.id }), "파일 ${made.size}개를 만들었습니다")
        if (payload.phase != PHASE_SENT) {
            job.item.conversationId?.let { announce(it, payload.title, made, payload.findings) }
            job.save(job.payload.copy(phase = PHASE_SENT))
        }
    }

    /** Every picture is stored in its section at once, so a resumed job does not pay for it again. */
    private suspend fun illustrate(job: WorkJob) {
        var drawn = job.payload.steps.sumOf { DRAWN.findAll(it.result).count() }
        val total = (drawn + job.payload.steps.sumOf { PICTURE.findAll(it.result).count() }).coerceAtMost(MAX_PICTURES)
        for (index in job.payload.steps.indices) {
            while (true) {
                val step = job.payload.steps[index]
                val wanted = PICTURE.find(step.result) ?: break
                val (caption, scene) = wanted.destructured
                val picture = if (drawn >= MAX_PICTURES) null else {
                    drawn++
                    job.status("그림 그리는 중 $drawn/$total: $caption")
                    try {
                        draw(job, scene.trim())
                    } catch (e: MediaError) {
                        job.log("그림 '$caption'을(를) 그리지 못해 뺐습니다: ${e.message}")
                        null
                    }
                }
                val replacement = picture?.let { "![$caption](${java.io.File(it.path).name})" }.orEmpty()
                job.save(job.payload.withStep(index, step.copy(result = step.result.replaceRange(wanted.range, replacement))))
            }
        }
    }

    /** The chat gets the files, not the text. */
    private suspend fun announce(conversationId: Long, title: String, files: List<LibraryItem>, findings: List<String>) {
        val left = findings.count { it.startsWith("남음") }
        chats.appendMessage(
            conversationId = conversationId,
            role = "assistant",
            content = "문서 \"$title\"을(를) 완성했습니다. 아래 파일을 누르면 열립니다." +
                if (left > 0) "\n\n자동 검사에서 고치지 못한 곳이 ${left}개 있습니다. 작업 화면에서 확인해 주세요." else "",
            attachmentsJson = AttachmentCodec.encode(
                files.map { Attachment(AttachmentKind.LIBRARY_FILE, it.path, it.name, it.mime, it.sizeBytes) }
            )
        )
    }

    private suspend fun readSources(files: List<Attachment>): String = files
        .filter { it.kind == AttachmentKind.TEXT_FILE }
        .map { file ->
            val text = runCatching { AttachmentStore.readText(file) }
                .getOrElse { throw WorkPaused("자료 파일을 읽을 수 없습니다: ${file.displayName}") }
            "[${file.displayName}]\n$text"
        }.joinToString("\n\n")

    companion object {
        const val KIND = "document"
        private const val FEATURE = "문서 작성"
        private const val PHASE_REPAIR = "repair"
        private const val PHASE_FILES = "files"
        private const val PHASE_SENT = "sent"
        private const val PREVIOUS_CHARS = 800
        private const val DEFAULT_CONTEXT = 32_000
        private const val MAX_PICTURES = 5
        private val DRAWN = Regex("!\\[[^\\]\\n]*]\\((?!image:)[^)\\n]+\\)")
        private val PICTURE = Regex("!\\[([^\\]\\n]*)]\\(image:([^)\\n]+)\\)")

        fun assemble(title: String, sections: List<Pair<String, String>>): String = buildString {
            appendLine("# $title")
            for ((heading, text) in sections) {
                appendLine()
                appendLine("## $heading")
                appendLine()
                appendLine(text.trim())
            }
        }

        /** Models repeat the section title although they are told not to. */
        fun withoutOwnHeading(text: String, title: String): String {
            val trimmed = text.trim()
            val first = trimmed.lineSequence().first()
            val plain = first.trim('#', '*', ' ').replace(Regex("^\\d+[.)]\\s*"), "")
            return if (first.startsWith("#") && plain.equals(title.trim(), ignoreCase = true)) {
                trimmed.substringAfter('\n', "").trim()
            } else {
                trimmed
            }
        }
    }
}
