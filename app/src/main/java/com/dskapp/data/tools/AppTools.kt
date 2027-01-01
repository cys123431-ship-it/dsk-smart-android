package com.dskapp.data.tools

import android.content.Context
import androidx.core.content.edit
import com.dskapp.data.ai.Capability
import com.dskapp.data.attachment.AttachmentStore
import com.dskapp.data.audio.AudioCodec
import com.dskapp.data.audio.Speaker
import com.dskapp.data.audio.VoiceChoice
import com.dskapp.data.chat.Attachment
import com.dskapp.data.chat.AttachmentKind
import com.dskapp.data.document.DocumentHandler
import com.dskapp.data.document.DocumentSpec
import com.dskapp.data.export.DocumentWriter
import com.dskapp.data.export.ExportFormat
import com.dskapp.data.github.CodeHandler
import com.dskapp.data.github.CodeSpec
import com.dskapp.data.github.GitHubRepository
import com.dskapp.data.github.LinkedRepo
import com.dskapp.data.github.SecretGuard
import com.dskapp.data.github.SendScope
import com.dskapp.data.library.LibraryKind
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.media.ImageRequest
import com.dskapp.data.media.MediaFile
import com.dskapp.data.media.MediaMaker
import com.dskapp.data.media.asAttachment
import com.dskapp.data.work.TaskHandler
import com.dskapp.data.work.TaskSpec
import com.dskapp.data.work.WorkPayload
import com.dskapp.data.work.WorkRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File

/** What the user decided about each of the app's own tools. */
class ToolPolicyStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("tools", Context.MODE_PRIVATE)

    fun policy(name: String, default: ToolPolicy): ToolPolicy =
        prefs.getString(name, null)?.let { saved -> ToolPolicy.entries.firstOrNull { it.name == saved } } ?: default

    fun set(name: String, policy: ToolPolicy) = prefs.edit { putString(name, policy.name) }
}

/** What a tool may know about the answer it runs for. */
class ToolContext(
    val conversationId: Long?,
    /** The model that will read the results, with its server. */
    val model: String,
    /** Pictures of the conversation, the latest last. */
    val pictures: List<Attachment> = emptyList()
)

/** The app's own abilities as tools: files, pictures, speech, long jobs and the linked repository. */
class AppTools(
    private val context: Context,
    private val policies: ToolPolicyStore,
    private val library: LibraryRepository,
    private val github: GitHubRepository,
    private val maker: MediaMaker,
    private val speaker: Speaker,
    /** Looked up late: the queue itself uses these tools. */
    private val work: () -> WorkRunner
) {
    private class Tool(override val spec: ToolSpec, private val action: suspend (JsonObject) -> ToolResult) : ChatTool {
        override suspend fun run(args: JsonObject) = action(args)
    }

    private fun tool(
        name: String, title: String, description: String, schema: JsonObject, default: ToolPolicy, effect: String? = null,
        action: suspend (JsonObject) -> ToolResult
    ): ChatTool = Tool(
        ToolSpec(
            name, title, description, schema, SOURCE, policies.policy(name, default), effect,
            allowAlways = { policies.set(name, ToolPolicy.ALLOW) }
        ),
        action
    )

    /** [forJob] leaves out the tools that start jobs, so that jobs cannot start jobs without end. */
    fun tools(target: ToolContext, forJob: Boolean = false): List<ChatTool> = buildList {
        add(createFile(target))
        add(speak(target))
        if (maker.modelFor(Capability.IMAGE_GEN) != null) add(draw(target))
        if (maker.modelFor(Capability.IMAGE_EDIT) != null && target.pictures.isNotEmpty()) add(editPicture(target))
        add(listFiles())
        add(readFile())
        if (!forJob) {
            add(longDocument(target))
            add(longTask(target))
            add(audioWork(target))
            add(videoWork(target))
        }
        addAll(repoTools(target, forJob))
    }

    /** True when a private repository can be read here: then no other server may step in for [ToolContext.model]. */
    fun isConfidential(conversationId: Long?): Boolean = repoOf(conversationId)?.isPrivate == true

    private fun createFile(target: ToolContext) = tool(
        "create_file", "파일 만들기",
        "Makes a file from text you write and attaches it to your answer. Formats: docx, pdf, pptx, xlsx, md, txt, or any source code extension. " +
            "For docx, pdf, pptx and xlsx write Markdown: '# ' title, '## ' sections (one slide each in pptx), tables (one sheet each in xlsx). " +
            "Use write_long_document instead for more than about five pages.",
        ToolSchema.of("name" to "File name with extension", "content" to "The full content", required = listOf("name", "content")),
        ToolPolicy.ALLOW
    ) { args ->
        val name = LibraryRepository.safeName(args.text("name"))
        val content = args.text("content")
        require(content.isNotBlank()) { "내용이 비어 있습니다." }
        val extension = name.substringAfterLast('.', "").lowercase()
        require(extension.isNotEmpty()) { "파일 이름에 확장자를 붙여 주세요." }
        val format = ExportFormat.entries.firstOrNull { it.extension == extension && it != ExportFormat.MARKDOWN && it != ExportFormat.TEXT }
        val item = library.create(name, format?.mimeType ?: mimeOf(extension), "대화에서 만든 파일", target.model, conversationId = target.conversationId) { file ->
            if (format == null) file.writeText(content) else DocumentWriter.write(file, name.substringBeforeLast('.'), content, format)
        }
        ToolResult("파일 ${item.name}(${item.sizeBytes}바이트)을 만들어 답변에 붙였습니다.", attachments = listOf(item.asAttachment()))
    }

    private fun speak(target: ToolContext) = tool(
        "create_speech", "음성 파일 만들기",
        "Reads a text aloud with the phone's own voice and attaches the sound file (m4a). Up to $MAX_SPEECH characters.",
        ToolSchema.of("text" to "The text to read", "speed" to "0.5 to 2, normal is 1", required = listOf("text")),
        ToolPolicy.ALLOW
    ) { args ->
        val text = args.text("text")
        require(text.isNotBlank() && text.length <= MAX_SPEECH) { "읽을 글은 1자에서 $MAX_SPEECH 자까지입니다." }
        val dir = File(context.cacheDir, "speech-${System.nanoTime()}").apply { mkdirs() }
        try {
            val choice = VoiceChoice(speed = (args.text("speed").toDoubleOrNull() ?: 1.0).coerceIn(0.5, 2.0))
            val parts = Speaker.pieces(text).mapIndexed { index, piece -> File(dir, "$index.wav").also { speaker.speak(piece, choice, it) } }
            val whole = File(dir, "whole.wav")
            val item = library.create("음성 ${text.take(20)}.m4a", "audio/mp4", "음성 합성", prompt = text, conversationId = target.conversationId) { file ->
                withContext(Dispatchers.IO) {
                    com.dskapp.data.audio.AudioEffects.merge(parts, whole, 0.35)
                    AudioCodec.toM4a(whole, file)
                }
            }
            ToolResult("음성 파일 ${item.name}을 만들어 답변에 붙였습니다.", attachments = listOf(item.asAttachment()))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun draw(target: ToolContext) = tool(
        "generate_image", "그림 그리기",
        "Draws a picture and attaches it. Use it only when the user wants a picture.",
        ToolSchema.of(
            "prompt" to "Detailed description of the picture, in English", "size" to "1024x1024, 1536x1024 or 1024x1536",
            required = listOf("prompt")
        ),
        ToolPolicy.ASK, "이미지 모델 사용료가 듭니다."
    ) { args ->
        val made = maker.draw(
            ImageRequest(maker.require(Capability.IMAGE_GEN), args.text("prompt"), size = args.text("size").ifBlank { null }), target.conversationId
        )
        ToolResult("그림 ${made.size}장을 그려 답변에 붙였습니다.", attachments = made.map { it.asAttachment() })
    }

    private fun editPicture(target: ToolContext) = tool(
        "edit_image", "그림 고치기",
        "Changes a picture of this conversation and attaches the result. Pictures, the latest last: " +
            target.pictures.takeLast(MAX_PICTURES).mapIndexed { i, file -> "${i + 1}=${file.displayName}" }.joinToString(", "),
        ToolSchema.of(
            "prompt" to "What to change and what must stay as it is, in English", "picture" to "Number of the picture; the latest when left out",
            required = listOf("prompt")
        ),
        ToolPolicy.ASK, "그림을 이미지 모델 서버로 보내며 사용료가 듭니다."
    ) { args ->
        val choices = target.pictures.takeLast(MAX_PICTURES)
        val asked = args.text("picture").trim()
        val chosen = if (asked.isEmpty()) choices.last() else requireNotNull(asked.toIntOrNull()?.let { choices.getOrNull(it - 1) }) {
            "그런 번호의 그림이 없습니다. 1부터 ${choices.size} 까지 있습니다."
        }
        val bytes = requireNotNull(AttachmentStore.readBytes(chosen)) { "그림 파일을 읽을 수 없습니다." }
        val made = maker.draw(
            ImageRequest(maker.require(Capability.IMAGE_EDIT), args.text("prompt"), references = listOf(MediaFile(bytes, chosen.mimeType))),
            target.conversationId, feature = "이미지 편집"
        )
        ToolResult("고친 그림 ${made.size}장을 답변에 붙였습니다.", attachments = made.map { it.asAttachment() })
    }

    private fun listFiles() = tool(
        "list_files", "파일 보관함 보기",
        "Lists files in the user's file library in this app, the newest first.",
        ToolSchema.of("query" to "Part of the name; all files when left out"),
        ToolPolicy.ASK, "파일 이름이 AI 서버로 갑니다."
    ) { args ->
        val query = args.text("query")
        val files = library.observeAll().first().filter { it.name.contains(query, ignoreCase = true) }
        ToolResult(files.take(MAX_LIST).joinToString("\n") { "${it.id}: ${it.name} (${it.sizeBytes}바이트)" }.ifEmpty { "찾은 파일이 없습니다." })
    }

    private fun readFile() = tool(
        "read_file", "파일 보관함의 파일 읽기",
        "Reads a text file, or the text of a docx or pptx file, from the library.",
        ToolSchema.of("id" to "Number from list_files", "offset" to "Characters to skip, for long files", required = listOf("id")),
        ToolPolicy.ASK, "파일 내용이 AI 서버로 갑니다."
    ) { args ->
        val item = args.text("id").toLongOrNull()?.let { library.get(it) } ?: return@tool ToolResult("그런 파일이 없습니다.", isError = true)
        require(item.sizeBytes <= MAX_READ_BYTES) { "파일이 너무 큽니다." }
        val text = withContext(Dispatchers.IO) {
            val bytes = library.file(item).readBytes()
            when {
                item.name.endsWith(".docx", true) -> com.dskapp.data.attachment.OfficeTextExtractor.docx(bytes)
                item.name.endsWith(".pptx", true) -> com.dskapp.data.attachment.OfficeTextExtractor.pptx(bytes)
                item.kind == LibraryKind.IMAGE.name || bytes.take(4_000).any { it == 0.toByte() } -> null
                else -> com.dskapp.data.attachment.TextDecoding.decode(bytes, truncated = false)
            }
        } ?: return@tool ToolResult("글자로 읽을 수 없는 파일입니다.", isError = true)
        part(text, args)
    }

    private fun longDocument(target: ToolContext) = tool(
        "write_long_document", "긴 문서 작업 시작",
        "Starts a background job that writes a long document chapter by chapter. The user approves the outline first. Tell the user that it is waiting in the job list.",
        ToolSchema.of(
            "request" to "Topic, purpose, readers and everything the user asked for", "format" to "docx, pdf, pptx, xlsx or md",
            required = listOf("request")
        ),
        ToolPolicy.ASK, "여러 번의 요청으로 문서를 쓰므로 사용료가 더 듭니다."
    ) { args ->
        val request = args.text("request")
        val format = ExportFormat.entries.firstOrNull { it.extension == args.text("format").lowercase() } ?: ExportFormat.WORD
        val id = work().add(
            DocumentHandler.KIND, request.take(40), WorkPayload(DocumentSpec(request, listOf(format), target.model).encode()), target.conversationId
        )
        ToolResult("작업 $id 을 시작했습니다. 목차가 나오면 사용자가 '작업' 화면에서 확인합니다.")
    }

    /** The file with the given number, or the newest one of [kinds]. */
    private suspend fun media(id: String, vararg kinds: LibraryKind): com.dskapp.data.library.LibraryItem? {
        val names = kinds.map { it.name }
        return if (id.isBlank()) library.observeAll().first().firstOrNull { it.kind in names }
        else id.toLongOrNull()?.let { library.get(it) }?.takeIf { it.kind in names }
    }

    private fun audioWork(target: ToolContext) = tool(
        "work_on_audio", "녹음·음악 작업 시작",
        "Starts a background job for a recording, a piece of music or the sound of a video from the file library: write down what is said, " +
            "translate it, make subtitles or a summary, or edit the sound (cut, silence, noise, volume, speed, pitch, voice or music only). The result arrives in this conversation.",
        ToolSchema.of(
            "file" to "Number from list_files; the newest recording when left out",
            "transcribe" to "true to write down what is said", "speakers" to "true to tell the speakers apart",
            "translate_to" to "Language to translate the text into", "subtitles" to "true for subtitle files",
            "notes" to "SUMMARY, MEETING, LECTURE or CALL for a summary of that kind", "edit" to "What to do with the sound, in the user's words"
        ),
        ToolPolicy.ASK, "받아쓰기나 요약을 하면 소리와 글이 AI 서버로 가고 사용료가 듭니다."
    ) { args ->
        val item = media(args.text("file"), LibraryKind.AUDIO, LibraryKind.VIDEO)
            ?: return@tool ToolResult("녹음 파일이 없습니다. 사용자에게 입력창의 + 에서 '녹음·영상'으로 파일을 넣으라고 알려 주세요.", isError = true)
        fun yes(name: String) = args.text(name).equals("true", ignoreCase = true)
        val notes = args.text("notes").let { wanted -> com.dskapp.data.audio.NoteKind.entries.firstOrNull { it.name.equals(wanted, true) } }
        val translate = args.text("translate_to").ifBlank { null }
        val edit = args.text("edit")
        val listens = yes("transcribe") || yes("speakers") || yes("subtitles") || notes != null || translate != null
        require(listens || edit.isNotBlank()) { "무엇을 할지 정해 주세요." }
        val spec = com.dskapp.data.audio.AudioSpec(
            sources = listOf(item.id), wish = edit, output = if (edit.isBlank()) null else "m4a", transcribe = listens, speakers = yes("speakers"),
            translateTo = translate, subtitles = yes("subtitles"), notes = notes, model = target.model, title = item.name.substringBeforeLast('.')
        )
        val id = work().add(com.dskapp.data.audio.AudioHandler.KIND, item.name.take(40), WorkPayload(spec.encode()), target.conversationId)
        ToolResult("작업 $id 을 시작했습니다. 끝나면 결과가 이 대화에 올라옵니다.")
    }

    private fun videoWork(target: ToolContext) = tool(
        "work_on_video", "영상 작업 시작",
        "Starts a background job for a video of the file library, or makes a new one. The result arrives in this conversation.",
        ToolSchema.of(
            "goal" to "EDIT (cut and join), SOUND (take out the sound), SUBTITLES, SUMMARY or GENERATE (a model makes a new short video)",
            "file" to "Number from list_files; the newest video when left out. Not needed for GENERATE",
            "wish" to "EDIT: what to keep or cut, in the user's words. GENERATE: what happens in the video, in English",
            "translate_to" to "SUBTITLES: language to translate into", required = listOf("goal")
        ),
        ToolPolicy.ASK, "요약·자막·영상 만들기는 자료를 AI 서버로 보내고 사용료가 듭니다. 영상 만들기는 특히 비쌀 수 있습니다."
    ) { args ->
        val goal = com.dskapp.data.video.VideoGoal.entries.firstOrNull { it.name.equals(args.text("goal"), true) && it != com.dskapp.data.video.VideoGoal.SLIDES }
            ?: return@tool ToolResult("goal 값이 맞지 않습니다.", isError = true)
        val creates = goal == com.dskapp.data.video.VideoGoal.GENERATE
        val item = if (creates) null else media(args.text("file"), LibraryKind.VIDEO)
            ?: return@tool ToolResult("영상 파일이 없습니다. 사용자에게 입력창의 + 에서 '녹음·영상'으로 파일을 넣으라고 알려 주세요.", isError = true)
        val wish = args.text("wish")
        if (creates) {
            require(wish.isNotBlank()) { "만들 영상의 내용을 적어 주세요." }
            maker.require(Capability.VIDEO_GEN)
        }
        val spec = com.dskapp.data.video.VideoSpec(
            goal, sources = listOfNotNull(item?.id), wish = if (creates) "" else wish, prompt = if (creates) wish else "",
            translateTo = args.text("translate_to").ifBlank { null }, model = if (creates) null else target.model, title = item?.name?.substringBeforeLast('.') ?: wish.take(30)
        )
        val id = work().add(com.dskapp.data.video.VideoHandler.KIND, (item?.name ?: wish).take(40), WorkPayload(spec.encode()), target.conversationId)
        ToolResult("작업 $id 을 시작했습니다. 끝나면 결과가 이 대화에 올라옵니다.")
    }

    private fun longTask(target: ToolContext) = tool(
        "start_task", "여러 단계 작업 시작",
        "Starts a background job for a request that needs many separate steps. It plans, works and checks by itself; the user approves the plan first.",
        ToolSchema.of("request" to "The complete request with all details from this conversation", required = listOf("request")),
        ToolPolicy.ASK, "단계마다 요청을 보내므로 사용료가 더 듭니다."
    ) { args ->
        val request = args.text("request")
        val id = work().add(TaskHandler.KIND, request.take(40), WorkPayload(TaskSpec(request, target.model).encode()), target.conversationId)
        ToolResult("작업 $id 을 시작했습니다. 계획이 나오면 사용자가 '작업' 화면에서 확인합니다.")
    }

    // ---------------------------------------------------------------- linked repository

    private fun repoOf(conversationId: Long?): LinkedRepo? =
        conversationId?.let { github.store.state.value.repoOf(it) }?.takeIf { it.scope == SendScope.ALL }

    private fun repoTools(target: ToolContext, forJob: Boolean): List<ChatTool> {
        val repo = repoOf(target.conversationId) ?: return emptyList()
        // Checked for every answer: the thread's model may have changed since the repository was linked.
        if (runCatching { github.checkMaySend(repo, target.model) }.isFailure) return emptyList()
        val branch = repo.defaultBranch
        return buildList {
            add(tool(
                "github_files", "저장소 파일 목록", "Lists the files of the GitHub repository ${repo.fullName} that belongs to this conversation.",
                ToolSchema.of("query" to "Part of the path; the overview when left out"), ToolPolicy.ALLOW
            ) { args ->
                val files = github.api(repo).tree(repo.fullName, branch).files.filter(CodeHandler::isReadable)
                val query = args.text("query")
                ToolResult(CodeHandler.listing(if (query.isBlank()) files else files.filter { it.path.contains(query, true) }).ifBlank { "찾은 파일이 없습니다." })
            })
            add(tool(
                "github_read", "저장소 파일 읽기", "Reads one file of ${repo.fullName}.",
                ToolSchema.of("path" to "Path from github_files", "offset" to "Characters to skip, for long files", required = listOf("path")), ToolPolicy.ALLOW
            ) { args ->
                val api = github.api(repo)
                val path = args.text("path").trim('/')
                val file = api.tree(repo.fullName, branch).files.firstOrNull { it.path == path } ?: return@tool ToolResult("그런 파일이 없습니다.", isError = true)
                if (!CodeHandler.isReadable(file)) return@tool ToolResult("읽을 수 없는 파일입니다(글자가 아니거나, 너무 크거나, 비밀이 들었을 수 있음).", isError = true)
                val text = api.file(repo.fullName, file).text ?: return@tool ToolResult("글자로 읽을 수 없는 파일입니다.", isError = true)
                SecretGuard.findSecret(text)?.let { return@tool ToolResult("$it 이(가) 들어 있는 것 같아 보내지 않습니다.", isError = true) }
                part(text, args)
            })
            add(tool(
                "github_issues", "이슈 보기", "Lists open issues of ${repo.fullName}, or shows one with its comments.",
                ToolSchema.of("number" to "Issue number; the list when left out"), ToolPolicy.ALLOW
            ) { args ->
                val api = github.api(repo)
                val number = args.text("number").toIntOrNull()
                val issues = api.issues(repo.fullName)
                val text = if (number == null) {
                    issues.joinToString("\n") { "#${it.number} ${it.title} (댓글 ${it.comments})" }.ifEmpty { "열린 이슈가 없습니다." }
                } else {
                    val issue = issues.firstOrNull { it.number == number } ?: return@tool ToolResult("열린 이슈 가운데 $number 번이 없습니다.", isError = true)
                    "${issue.title}\n\n${issue.body}\n\n" + api.comments(repo.fullName, number).joinToString("\n\n") { "${it.author}: ${it.body}" }
                }
                ToolResult(SecretGuard.redact(text))
            })
            add(tool(
                "github_builds", "빌드 결과 보기", "Shows recent automatic builds of ${repo.fullName}, or the log of the failed jobs of one.",
                ToolSchema.of("run" to "Number of the build; the list when left out"), ToolPolicy.ALLOW
            ) { args ->
                val api = github.api(repo)
                val run = args.text("run").toLongOrNull()
                val text = if (run == null) {
                    api.runs(repo.fullName).take(15).joinToString("\n") { "${it.id}: ${it.name} '${it.title}' ${it.branch} ${it.conclusion ?: it.status}" }.ifEmpty { "빌드 기록이 없습니다." }
                } else {
                    api.jobs(repo.fullName, run).filter { it.conclusion == "failure" }.take(2)
                        .map { job -> "${job.name}: ${job.failedSteps.joinToString()}\n${api.jobLog(repo.fullName, job.id, 20_000)}" }
                        .joinToString("\n\n").ifEmpty { "실패한 작업이 없습니다." }
                }
                ToolResult(SecretGuard.redact(text))
            })
            if (!forJob) add(tool(
                "github_change", "코드 수정 작업 시작",
                "Starts a background job that prepares a code change in ${repo.fullName}. Nothing is committed until the user has reviewed it.",
                ToolSchema.of("request" to "What to change, completely described", required = listOf("request")),
                ToolPolicy.ASK, "저장소 코드를 AI 서버로 보내 수정안을 만듭니다. 커밋은 확인한 뒤에만 합니다."
            ) { args ->
                val request = args.text("request")
                val id = work().add(
                    CodeHandler.KIND, request.take(40), WorkPayload(CodeSpec(repo.key, branch, request, target.model).encode()), target.conversationId
                )
                ToolResult("작업 $id 을 시작했습니다. 수정안이 나오면 사용자가 '작업' 화면에서 확인하고 커밋합니다.")
            })
        }
    }

    private fun part(text: String, args: JsonObject): ToolResult {
        val offset = args.text("offset").toIntOrNull()?.coerceAtLeast(0) ?: 0
        if (offset >= text.length && offset > 0) return ToolResult("파일의 끝입니다. 전체 ${text.length}자.")
        val end = (offset + PART_CHARS).coerceAtMost(text.length)
        val more = if (end < text.length) "\n\n(전체 ${text.length}자 가운데 $offset~$end. 이어서 읽으려면 offset=$end)" else ""
        return ToolResult(text.substring(offset, end) + more)
    }

    private fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()

    companion object {
        const val SOURCE = "앱"
        private const val MAX_SPEECH = 4_000
        private const val MAX_PICTURES = 8
        private const val MAX_LIST = 60
        private const val MAX_READ_BYTES = 5_000_000L
        private const val PART_CHARS = 20_000

        fun mimeOf(extension: String): String = when (extension) {
            "md" -> "text/markdown"
            "html", "htm" -> "text/html"
            "csv" -> "text/csv"
            "json" -> "application/json"
            "xml" -> "text/xml"
            "svg" -> "image/svg+xml"
            else -> "text/plain"
        }
    }
}

/** Argument schemas: every argument is a string, which all models fill in reliably. */
object ToolSchema {
    fun of(vararg fields: Pair<String, String>, required: List<String> = emptyList()): JsonObject = JsonObject(
        mapOf(
            "type" to JsonPrimitive("object"),
            "properties" to JsonObject(fields.associate { (name, text) ->
                name to JsonObject(mapOf("type" to JsonPrimitive("string"), "description" to JsonPrimitive(text)))
            }),
            "required" to kotlinx.serialization.json.JsonArray(required.map { JsonPrimitive(it) })
        )
    )
}
