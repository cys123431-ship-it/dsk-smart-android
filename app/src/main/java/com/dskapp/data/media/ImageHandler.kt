package com.dskapp.data.media

import com.dskapp.data.ai.Capability
import com.dskapp.data.chat.AttachmentCodec
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.library.LibraryRepository
import com.dskapp.data.work.StepState
import com.dskapp.data.work.WorkHandler
import com.dskapp.data.work.WorkJob
import com.dskapp.data.work.WorkPaused
import com.dskapp.data.work.WorkStep
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ImageSpec(
    val wish: String,
    val style: ImageStyle = ImageStyle.AUTO,
    val size: String? = null,
    val quality: String? = null,
    /** Pictures per model. */
    val count: Int = 1,
    /** Several models draw the same thing, to compare. Empty uses the model chosen in the settings. */
    val models: List<String> = emptyList(),
    val transparent: Boolean = false,
    val improve: Boolean = true,
    /** Library ids of the pictures to change or to follow. */
    val references: List<Long> = emptyList(),
    /** Path of the mask, a PNG the editor drew. */
    val mask: String? = null
) {
    fun encode(): String = Json.encodeToString(serializer(), this)
}

/** Draws in the background; each model is a step, so a failure keeps what the others made. */
class ImageHandler(private val maker: MediaMaker, private val library: LibraryRepository, private val chats: ChatRepository) : WorkHandler {

    override val kind = KIND

    override suspend fun run(job: WorkJob): WorkHandler.Outcome {
        val spec = json.decodeFromString(ImageSpec.serializer(), job.payload.spec)
        val capability = if (spec.references.isEmpty()) Capability.IMAGE_GEN else Capability.IMAGE_EDIT
        if (job.payload.steps.isEmpty()) {
            val models = spec.models.ifEmpty {
                listOf(try { maker.require(capability) } catch (e: MediaError) { throw WorkPaused(e.message.orEmpty()) })
            }
            job.status("지시문을 다듬고 있습니다")
            val prompt = if (spec.improve) maker.improvePrompt(spec.wish, spec.style, spec.references.isNotEmpty()) else maker.plainPrompt(spec.wish, spec.style)
            job.save(job.payload.copy(steps = models.map { WorkStep("그리기", brief = prompt, model = it) }))
        }
        val references = spec.references.map { id ->
            val item = library.get(id) ?: throw WorkPaused("바탕이 될 그림을 지워서 계속할 수 없습니다.")
            val (bytes, mime) = com.dskapp.data.image.uploadBytes(library.file(item), item.mime, spec.mask != null)
            MediaFile(bytes, mime)
        }
        val mask = spec.mask?.let { MediaFile(java.io.File(it).readBytes(), "image/png") }
        var failure: MediaError? = null
        for ((index, step) in job.payload.steps.withIndex()) {
            if (step.state == StepState.DONE) continue
            val model = step.model ?: continue
            job.save(job.payload.withStep(index, step.copy(state = StepState.RUNNING)), "그리고 있습니다")
            try {
                val made = draw(job, ImageRequest(model, step.brief, spec.size, spec.quality, spec.count, spec.transparent, references, mask))
                job.save(
                    job.payload.copy(files = job.payload.files + made.map { it.id })
                        .withStep(index, step.copy(state = StepState.DONE, result = "${made.size}장"))
                )
            } catch (e: MediaError) {
                failure = e
                job.log(e.message.orEmpty())
                job.save(job.payload.withStep(index, step.copy(state = StepState.FAILED, note = e.message)))
            }
        }
        val files = job.payload.files.mapNotNull { library.get(it) }
        if (files.isEmpty()) throw WorkPaused(failure?.message ?: "그림을 만들지 못했습니다.")
        job.status("그림 ${files.size}장을 만들었습니다")
        job.item.conversationId?.let { conversation ->
            chats.appendMessage(conversation, "assistant", "그림을 만들었습니다: ${spec.wish.take(200)}", AttachmentCodec.encode(files.map { it.asAttachment() }))
        }
        return WorkHandler.Outcome.DONE
    }

    /** A busy server is asked again; everything else would fail or cost the same way twice. */
    private suspend fun draw(job: WorkJob, request: ImageRequest): List<com.dskapp.data.library.LibraryItem> {
        for (wait in listOf(10_000L, 30_000L)) {
            try {
                return maker.draw(request, job.item.conversationId) { job.log(it) }
            } catch (e: MediaError) {
                if (e.problem != MediaProblem.BUSY) throw e
                job.status("서버가 바빠 ${wait / 1000}초 뒤 다시 시도합니다")
                delay(wait)
            }
        }
        return maker.draw(request, job.item.conversationId) { job.log(it) }
    }

    companion object {
        const val KIND = "image"
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    }
}
