package com.dskapp.data.work

import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.AiError
import com.dskapp.data.ai.AiImage
import com.dskapp.data.ai.AiMessage
import com.dskapp.data.ai.AiRole
import com.dskapp.data.ai.AnswerRequest
import com.dskapp.data.ai.AnswerSession
import com.dskapp.data.ai.AnswerSnapshot
import com.dskapp.data.ai.EffortChoice
import com.dskapp.data.ai.RequestOptions
import com.dskapp.data.ai.userMessage
import com.dskapp.data.log.ErrorLog
import com.dskapp.data.settings.AiAccount
import com.dskapp.data.tools.ToolRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Does the work of one kind of job. Must be able to go on from the payload it saved last. */
interface WorkHandler {
    val kind: String

    suspend fun run(job: WorkJob): Outcome

    enum class Outcome {
        DONE,

        /** The plan is ready; the job waits until the user approves it. */
        REVIEW
    }
}

/** Thrown to stop a job that can go on later, with a message that says what is missing. */
class WorkPaused(message: String) : Exception(message)

/** A running job as its handler sees it. Everything saved here survives the app being killed. */
class WorkJob internal constructor(
    item: WorkItem,
    private val dao: WorkDao,
    private val ai: AiClient,
    private val settings: () -> AiAccount,
    private val pause: suspend (Long) -> Unit
) {
    private val lock = Mutex()

    @Volatile
    var item: WorkItem = item
        private set

    val payload: WorkPayload get() = WorkPayload.decode(item.payload)

    suspend fun update(change: (WorkItem) -> WorkItem) = lock.withLock {
        val changed = change(item).copy(updatedAt = System.currentTimeMillis())
        dao.update(changed)
        item = changed
    }

    suspend fun save(payload: WorkPayload, status: String? = item.status) = update {
        // An instruction may have arrived after the handler read its copy.
        val notes = WorkPayload.decodeOrNull(it.payload)?.notes.orEmpty()
        it.copy(
            payload = payload.copy(notes = if (notes.size > payload.notes.size) notes else payload.notes).encode(),
            title = payload.title.ifBlank { it.title },
            done = payload.steps.count { step -> step.state == StepState.DONE },
            total = payload.steps.size,
            status = status
        )
    }

    suspend fun status(text: String) = update { it.copy(status = text) }

    suspend fun log(line: String) = update { it.copy(log = appendLog(it.log, line)) }

    /**
     * One answer from a model, written on when it was cut off. Short outages are waited out;
     * anything else pauses the job, so nothing finished so far is lost.
     */
    suspend fun ask(
        system: String,
        prompt: String,
        model: String?,
        feature: String,
        effort: EffortChoice? = null,
        images: List<AiImage> = emptyList(),
        /** False when only this model's server may see the content. */
        allowFallback: Boolean = true,
        tools: ToolRunner? = null,
        search: (suspend (List<String>, Boolean) -> String)? = null
    ): AnswerSnapshot {
        payload.maxCostUsd?.let { limit ->
            val spent = item.costUsd ?: 0.0
            if (spent >= limit) {
                throw WorkPaused(String.format(Locale.US, "이 작업에 정한 비용 한도($%.2f)에 닿아 멈췄습니다. 이 화면에서 한도를 바꾸고 이어서 진행할 수 있습니다.", limit))
            }
        }
        val current = settings().state.value
        for (attempt in 0..RETRY_WAITS.size) {
            val answer = AnswerSession(
                ai,
                search = search ?: { _, _ -> "" },
                callTools = { calls, last -> tools?.run(calls, last).orEmpty() }
            ).run(
                AnswerRequest(
                    system = system,
                    messages = listOf(AiMessage(AiRole.USER, prompt, images)),
                    model = model,
                    maxTokens = current.outputTokens(null),
                    options = RequestOptions(effort ?: current.effort, feature = feature, allowFallback = allowFallback),
                    autoContinue = true,
                    searchEnabled = search != null,
                    tools = tools?.specs.orEmpty()
                )
            )
            charge(answer, model ?: current.model)
            val error = answer.error
            if (error == null && answer.text.isNotBlank()) return answer
            val reason = error?.userMessage ?: "모델이 빈 답을 보냈습니다."
            log("모델 응답 실패: $reason")
            if (attempt == RETRY_WAITS.size || (error != null && !isTransient(error))) throw WorkPaused(reason)
            val wait = RETRY_WAITS[attempt]
            status("응답을 받지 못해 ${wait / 1000}초 뒤 다시 시도합니다")
            pause(wait)
        }
        error("unreachable")
    }

    private suspend fun charge(answer: AnswerSnapshot, asked: String) {
        val usage = answer.usage ?: return
        settings().recordUsage(usage)
        val cost = settings().costOf(
            answer.report?.answeredBy ?: asked, usage.promptTokens.toLong(), usage.completionTokens.toLong()
        ) ?: return
        update { it.copy(costUsd = (it.costUsd ?: 0.0) + cost) }
    }

    private fun isTransient(error: AiError): Boolean = when (error) {
        is AiError.Network, is AiError.RateLimited -> true
        is AiError.Provider -> error.status >= 500 || error.status == 408
        else -> false
    }

    internal companion object {
        val RETRY_WAITS = listOf(5_000L, 20_000L, 60_000L)
        private const val MAX_LOG = 20_000

        fun appendLog(log: String, line: String): String {
            val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.KOREA).format(Date())
            val text = ErrorLog.redact(line.trim())
            return (log + "$time $text\n").takeLast(MAX_LOG)
        }
    }
}

/**
 * The queue of long jobs. At most [parallel] run at a time, the rest wait in the order they
 * were added. [keepAlive] is called whenever work starts, to hold the process with a service.
 */
class WorkRunner(
    private val dao: WorkDao,
    private val ai: AiClient,
    private val settings: () -> AiAccount,
    handlers: List<WorkHandler>,
    private val keepAlive: () -> Unit,
    private val onFinished: (WorkItem) -> Unit,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = System::currentTimeMillis
) {
    private val handlers = handlers.associateBy { it.kind }
    private val jobs = ConcurrentHashMap<Long, Job>()
    private val running = ConcurrentHashMap<Long, WorkJob>()

    /** Why a running job is being stopped; a job cancelled without a reason was killed. */
    private val stopAs = ConcurrentHashMap<Long, WorkState>()
    private val queueLock = Mutex()

    private val _active = MutableStateFlow(0)

    /** Number of jobs running right now. */
    val active: StateFlow<Int> = _active.asStateFlow()

    @Volatile
    var parallel: Int = 2

    private val startTimes = ConcurrentHashMap<Long, Long>()

    /** When a running job was started, for showing its time while it runs. */
    fun runningSince(id: Long): Long? = startTimes[id]

    fun observeAll(): Flow<List<WorkItem>> = dao.observeAll()
    fun observe(id: Long): Flow<WorkItem?> = dao.observe(id)

    suspend fun add(kind: String, title: String, payload: WorkPayload, conversationId: Long? = null): Long {
        require(kind in handlers) { "알 수 없는 작업입니다: $kind" }
        val id = dao.insert(
            WorkItem(
                kind = kind,
                title = title.ifBlank { "작업" },
                state = WorkState.QUEUED.name,
                payload = payload.encode(),
                createdAt = now(),
                updatedAt = now(),
                conversationId = conversationId
            )
        )
        pump()
        return id
    }

    /** After a restart: what was running when the app was killed goes on from its last save. */
    suspend fun restore() {
        for (item in dao.inState(WorkState.RUNNING.name)) {
            if (jobs.containsKey(item.id)) continue
            dao.update(
                item.copy(state = WorkState.QUEUED.name, log = WorkJob.appendLog(item.log, "앱이 꺼졌다가 다시 시작해 이어서 진행합니다."))
            )
        }
        pump()
    }

    suspend fun pause(id: Long) = stop(id, WorkState.PAUSED)
    suspend fun cancel(id: Long) = stop(id, WorkState.CANCELLED)

    suspend fun pauseAll(reason: String) {
        // The waiting ones first, or each stopped job would make room for the next.
        for (item in dao.inState(WorkState.QUEUED.name)) {
            dao.update(item.copy(state = WorkState.PAUSED.name, error = reason, updatedAt = now()))
        }
        for (id in jobs.keys.toList()) {
            stop(id, WorkState.PAUSED)
            dao.get(id)?.let { dao.update(it.copy(error = reason)) }
        }
    }

    /** Goes on with a paused, failed or cancelled job, or approves a plan under review. */
    suspend fun resume(id: Long, edited: WorkPayload? = null) {
        val item = dao.get(id) ?: return
        if (item.workState == WorkState.RUNNING || item.workState == WorkState.QUEUED) return
        val payload = edited ?: WorkPayload.decodeOrNull(item.payload)
        if (edited == null && item.workState != WorkState.REVIEW && payload?.awaitsApproval == true) {
            // Cancelled before the plan was approved: back to the plan, not past it.
            dao.update(item.copy(state = WorkState.REVIEW.name, error = null, updatedAt = now()))
            return
        }
        dao.update(
            item.copy(
                state = WorkState.QUEUED.name,
                payload = payload?.copy(awaitsApproval = false)?.encode() ?: item.payload,
                error = null,
                updatedAt = now()
            )
        )
        pump()
    }

    /** Adds an instruction; a running job follows it from its next step on. */
    suspend fun instruct(id: Long, text: String) {
        val add: (WorkItem) -> WorkItem = { item ->
            val payload = WorkPayload.decode(item.payload)
            item.copy(payload = payload.copy(notes = payload.notes + text.trim()).encode(), log = WorkJob.appendLog(item.log, "추가 지시: $text"))
        }
        val job = running[id]
        if (job != null) job.update(add) else dao.get(id)?.let { dao.update(add(it)) }
    }

    suspend fun delete(id: Long) {
        stop(id, WorkState.CANCELLED)
        dao.delete(id)
    }

    private suspend fun stop(id: Long, state: WorkState) {
        val running = jobs[id]
        if (running != null) {
            stopAs[id] = state
            running.cancelAndJoin()
            stopAs.remove(id)
        }
        val item = dao.get(id) ?: return
        if (!item.workState.isFinished && item.workState != state) {
            dao.update(item.copy(state = state.name, updatedAt = now()))
        }
    }

    suspend fun pump(): Unit = queueLock.withLock {
        for (item in dao.inState(WorkState.QUEUED.name)) {
            if (jobs.size >= parallel) break
            if (jobs.containsKey(item.id)) continue
            val started = item.copy(state = WorkState.RUNNING.name, error = null, updatedAt = now())
            dao.update(started)
            val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { execute(started) }
            jobs[item.id] = job
            _active.value = jobs.size
            keepAlive()
            job.start()
        }
    }

    private suspend fun execute(item: WorkItem) {
        val job = WorkJob(item, dao, ai, settings, pause)
        running[item.id] = job
        val startedAt = now()
        startTimes[item.id] = startedAt
        var state = WorkState.FAILED
        var problem: String? = null
        try {
            val handler = handlers[item.kind] ?: error("이 버전에서는 할 수 없는 작업입니다.")
            state = when (handler.run(job)) {
                WorkHandler.Outcome.DONE -> WorkState.DONE
                WorkHandler.Outcome.REVIEW -> WorkState.REVIEW
            }
        } catch (e: CancellationException) {
            state = stopAs[item.id] ?: WorkState.PAUSED
            throw e
        } catch (e: WorkPaused) {
            state = WorkState.PAUSED
            problem = e.message
        } catch (e: Exception) {
            ErrorLog.record("work", "${item.kind}: ${e.message}", e)
            problem = e.message ?: "알 수 없는 오류"
        } finally {
            withContext(NonCancellable) {
                runCatching {
                    job.update {
                        val payload = if (state != WorkState.REVIEW) it.payload else WorkPayload.decode(it.payload).copy(awaitsApproval = true).encode()
                        it.copy(
                            state = state.name,
                            payload = payload,
                            error = problem,
                            workedMs = it.workedMs + (now() - startedAt),
                            log = WorkJob.appendLog(it.log, problem?.let { p -> "${state.label}: $p" } ?: state.label)
                        )
                    }
                }.onFailure { ErrorLog.record("work", "could not store the state: ${it.message}", it) }
                running.remove(item.id)
                startTimes.remove(item.id)
                jobs.remove(item.id)
                _active.value = jobs.size
                if (state != WorkState.CANCELLED && !stopAs.containsKey(item.id)) onFinished(job.item)
                pump()
            }
        }
    }
}
