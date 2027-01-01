package com.dskapp.data.work

import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.AiError
import com.dskapp.data.ai.AiMessage
import com.dskapp.data.ai.AiResult
import com.dskapp.data.ai.ModelListing
import com.dskapp.data.ai.ProviderConfig
import com.dskapp.data.ai.RequestOptions
import com.dskapp.data.ai.StreamReport
import com.dskapp.data.ai.TokenUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class WorkRunnerTest {
    private lateinit var scope: CoroutineScope
    private lateinit var dao: FakeWorkDao
    private lateinit var keepAliveCalls: AtomicInteger
    private lateinit var finished: CopyOnWriteArrayList<WorkItem>
    private lateinit var runner: WorkRunner

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        dao = FakeWorkDao()
        keepAliveCalls = AtomicInteger()
        finished = CopyOnWriteArrayList()
        runner = newRunner(listOf(BlockingHandler()))
    }

    @After
    fun tearDown() {
        scope.coroutineContext.cancelChildren()
    }

    @Test
    fun jobsRunInOrderAndEndDone() = runTest {
        val handler = BlockingHandler()
        useHandlers(handler)
        runner.parallel = 1
        val ids = List(3) { index ->
            runner.add(KIND, "작업 $index", payload("$index"))
        }

        ids.forEach { id -> handler.gate(id).release.open() }
        await { ids.map { dao.get(it)!!.workState }.all { it == WorkState.DONE } }
        await { dao.inState(WorkState.QUEUED.name).isEmpty() }

        assertEquals(ids, handler.starts.toList())
        assertEquals(WorkState.DONE, dao.get(ids.last())!!.workState)
    }

    @Test
    fun atMostParallelJobsRunAndWaitingJobStartsWhenOneEnds() = runTest {
        val handler = BlockingHandler()
        useHandlers(handler)
        runner.parallel = 2
        val ids = List(3) { index -> runner.add(KIND, "작업 $index", payload("$index")) }

        await { dao.get(ids[0])!!.workState == WorkState.RUNNING }
        handler.gate(ids[0]).entered.await()
        await { dao.get(ids[1])!!.workState == WorkState.RUNNING }
        handler.gate(ids[1]).entered.await()
        assertEquals(2, handler.runningNow.get())
        assertEquals(2, handler.maxRunning.get())
        assertEquals(WorkState.QUEUED, dao.get(ids[2])!!.workState)

        handler.gate(ids[0]).release.open()
        await { dao.get(ids[0])!!.workState == WorkState.DONE }
        await { dao.get(ids[2])!!.workState == WorkState.RUNNING }
        handler.gate(ids[2]).entered.await()
        assertEquals(2, handler.maxRunning.get())

        handler.gate(ids[1]).release.open()
        handler.gate(ids[2]).release.open()
        await { ids.all { dao.get(it)!!.workState == WorkState.DONE } }
        assertEquals(2, handler.maxRunning.get())
    }

    @Test
    fun reviewWaitsAndResumeUsesEditedPayload() = runTest {
        val seenSpecs = CopyOnWriteArrayList<String>()
        val runs = AtomicInteger()
        useHandlers(
            object : WorkHandler {
                override val kind: String = KIND

                override suspend fun run(job: WorkJob): WorkHandler.Outcome {
                    seenSpecs += job.payload.spec
                    return if (runs.getAndIncrement() == 0) {
                        WorkHandler.Outcome.REVIEW
                    } else {
                        WorkHandler.Outcome.DONE
                    }
                }
            }
        )
        val id = runner.add(KIND, "검토", payload("first"))

        await { dao.get(id)!!.workState == WorkState.REVIEW }
        delay(100)
        assertEquals(1, runs.get())

        runner.resume(id, payload("edited"))
        await { dao.get(id)!!.workState == WorkState.DONE }
        assertEquals(listOf("first", "edited"), seenSpecs)
        assertEquals("edited", WorkPayload.decode(dao.get(id)!!.payload).spec)
    }

    @Test
    fun planCancelledBeforeApprovalIsShownAgainAndNotRun() = runTest {
        val runs = AtomicInteger()
        useHandlers(
            object : WorkHandler {
                override val kind: String = KIND
                override suspend fun run(job: WorkJob): WorkHandler.Outcome =
                    if (runs.getAndIncrement() == 0) WorkHandler.Outcome.REVIEW else WorkHandler.Outcome.DONE
            }
        )
        val id = runner.add(KIND, "검토", payload("plan"))
        await { dao.get(id)!!.workState == WorkState.REVIEW }

        runner.cancel(id)
        assertEquals(WorkState.CANCELLED, dao.get(id)!!.workState)
        runner.resume(id)
        assertEquals(WorkState.REVIEW, dao.get(id)!!.workState)
        delay(100)
        assertEquals(1, runs.get())

        runner.resume(id, WorkPayload.decode(dao.get(id)!!.payload))
        await { dao.get(id)!!.workState == WorkState.DONE }
        assertEquals(2, runs.get())
    }

    @Test
    fun workPausedStoresMessageAsPaused() = runTest {
        useHandlers(
            throwingHandler(KIND) {
                throw WorkPaused("사용자의 확인이 필요합니다.")
            }
        )
        val id = runner.add(KIND, "멈춤", payload("pause"))

        val item = awaitItem(id) { it.workState == WorkState.PAUSED }
        assertEquals("사용자의 확인이 필요합니다.", item.error)
    }

    @Test
    fun exceptionFailsOneJobAndQueueContinues() = runTest {
        useHandlers(
            throwingHandler("broken") { throw IllegalStateException("작업을 끝내지 못했습니다.") },
            ImmediateHandler()
        )
        val failedId = runner.add("broken", "실패", payload("bad"))
        val doneId = runner.add(KIND, "다음", payload("good"))

        val failed = awaitItem(failedId) { it.workState == WorkState.FAILED }
        val done = awaitItem(doneId) { it.workState == WorkState.DONE }
        assertEquals("작업을 끝내지 못했습니다.", failed.error)
        assertEquals(WorkState.DONE, done.workState)
    }

    @Test
    fun pauseWhileRunningKeepsSavedPayloadAndResumeContinues() = runTest {
        val release = Signal()
        val entered = Signal()
        useHandlers(
            object : WorkHandler {
                override val kind: String = KIND

                override suspend fun run(job: WorkJob): WorkHandler.Outcome {
                    if (job.payload.phase == "saved") {
                        job.save(job.payload.copy(result = "continued"))
                        return WorkHandler.Outcome.DONE
                    }
                    job.save(job.payload.copy(spec = "saved-before-pause", phase = "saved"))
                    entered.open()
                    release.await()
                    fail("The running handler should have been cancelled.")
                    return WorkHandler.Outcome.DONE
                }
            }
        )
        val id = runner.add(KIND, "이어하기", payload("initial"))
        entered.await()

        runner.pause(id)
        val paused = dao.get(id)!!
        assertEquals(WorkState.PAUSED, paused.workState)
        assertEquals("saved-before-pause", WorkPayload.decode(paused.payload).spec)

        runner.resume(id)
        val resumed = awaitItem(id) { it.workState == WorkState.DONE }
        val saved = WorkPayload.decode(resumed.payload)
        assertEquals("saved-before-pause", saved.spec)
        assertEquals("continued", saved.result)
    }

    @Test
    fun cancelStopsRunningJob() = runTest {
        val handler = BlockingHandler()
        useHandlers(handler)
        val id = runner.add(KIND, "취소", payload("cancel"))
        handler.gate(id).entered.await()

        runner.cancel(id)
        assertEquals(WorkState.CANCELLED, dao.get(id)!!.workState)
        assertTrue(finished.none { it.id == id })
    }

    @Test
    fun pauseAllLeavesNothingRunningOrQueued() = runTest {
        val handler = BlockingHandler()
        useHandlers(handler)
        runner.parallel = 1
        val runningId = runner.add(KIND, "실행", payload("running"))
        val waitingId = runner.add(KIND, "대기", payload("waiting"))
        handler.gate(runningId).entered.await()

        runner.pauseAll("기기를 재시작합니다.")
        val running = dao.get(runningId)!!
        val waiting = dao.get(waitingId)!!
        assertEquals(WorkState.PAUSED, running.workState)
        assertEquals(WorkState.PAUSED, waiting.workState)
        assertEquals("기기를 재시작합니다.", running.error)
        assertEquals("기기를 재시작합니다.", waiting.error)
        assertEquals(0, runner.active.value)
        assertTrue(dao.inState(WorkState.RUNNING.name).isEmpty())
        assertTrue(dao.inState(WorkState.QUEUED.name).isEmpty())
    }

    @Test
    fun restoreRequeuesRunningItemsFromKilledApp() = runTest {
        val handler = ImmediateHandler()
        useHandlers(handler)
        val leftBehind = item(state = WorkState.RUNNING, spec = "restore")
        val id = dao.insert(leftBehind)

        runner.restore()
        val restored = awaitItem(id) { it.workState == WorkState.DONE }

        assertTrue(handler.seenSpecs.contains("restore"))
        assertTrue(restored.log.contains("이어서 진행합니다"))
    }

    @Test
    fun deleteRemovesRunningJob() = runTest {
        val handler = BlockingHandler()
        useHandlers(handler)
        val id = runner.add(KIND, "삭제", payload("delete"))
        handler.gate(id).entered.await()

        runner.delete(id)
        assertEquals(null, dao.get(id))
        assertTrue(finished.none { it.id == id })
    }

    @Test
    fun keepAliveAndOnFinishedAreCalledWithExpectedOutcomes() = runTest {
        val handler = BlockingHandler()
        useHandlers(handler, ImmediateHandler("failed") { throw IllegalStateException("실패했습니다.") })
        val stoppedId = runner.add(KIND, "중지", payload("stopped"))
        val failedId = runner.add("failed", "실패", payload("failed"))
        handler.gate(stoppedId).entered.await()
        runner.cancel(stoppedId)
        val doneId = runner.add(KIND, "완료", payload("done"))
        handler.gate(doneId).entered.await()
        handler.gate(doneId).release.open()

        awaitItem(doneId) { it.workState == WorkState.DONE }
        awaitItem(failedId) { it.workState == WorkState.FAILED }
        await { finished.map { it.id }.containsAll(listOf(doneId, failedId)) }

        assertTrue(keepAliveCalls.get() >= 3)
        assertTrue(finished.any { it.id == doneId && it.workState == WorkState.DONE })
        assertTrue(finished.any { it.id == failedId && it.workState == WorkState.FAILED })
        assertTrue(finished.none { it.id == stoppedId })
    }

    private fun newRunner(handlers: List<WorkHandler>): WorkRunner = WorkRunner(
        dao = dao,
        ai = UnusedAiClient,
        settings = { error("not used") },
        handlers = handlers,
        keepAlive = { keepAliveCalls.incrementAndGet() },
        onFinished = { finished += it },
        scope = scope
    )

    private fun useHandlers(vararg handlers: WorkHandler) {
        scope.coroutineContext.cancelChildren()
        runner = newRunner(handlers.toList())
        finished.clear()
        keepAliveCalls.set(0)
    }

    private fun payload(spec: String) = WorkPayload(spec = spec, title = "작업")

    private fun item(state: WorkState, spec: String) = WorkItem(
        kind = KIND,
        title = "작업",
        state = state.name,
        payload = payload(spec).encode(),
        createdAt = 1L,
        updatedAt = 1L
    )

    private suspend fun awaitItem(id: Long, predicate: (WorkItem) -> Boolean): WorkItem {
        await { dao.get(id)?.let(predicate) == true }
        return dao.get(id)!!
    }

    private suspend fun await(condition: suspend () -> Boolean) {
        val completed = withTimeoutOrNull(TIMEOUT_MS) {
            while (!condition()) {
                yield()
                delay(5)
            }
        }
        assertTrue("Condition was not met within $TIMEOUT_MS ms.", completed != null)
    }

    private fun runTest(test: suspend CoroutineScope.() -> Unit) = runBlocking {
        withTimeout(TIMEOUT_MS) {
            test()
        }
    }

    private class Gate {
        val entered = Signal()
        val release = Signal()
    }

    /** Stays open once opened, so neither side has to be first. */
    private class Signal {
        private val opened = CompletableDeferred<Unit>()
        fun open() {
            opened.complete(Unit)
        }
        suspend fun await() = opened.await()
    }

    private class BlockingHandler : WorkHandler {
        override val kind: String = KIND
        val gates = ConcurrentHashMap<Long, Gate>()
        val runningNow = AtomicInteger()
        val maxRunning = AtomicInteger()
        val starts = CopyOnWriteArrayList<Long>()

        fun gate(id: Long): Gate = gates.computeIfAbsent(id) { Gate() }

        override suspend fun run(job: WorkJob): WorkHandler.Outcome {
            val gate = gate(job.item.id)
            val running = runningNow.incrementAndGet()
            maxRunning.updateAndGet { previous -> maxOf(previous, running) }
            starts += job.item.id
            try {
                gate.entered.open()
                gate.release.await()
                return WorkHandler.Outcome.DONE
            } catch (e: CancellationException) {
                throw e
            } finally {
                runningNow.decrementAndGet()
            }
        }
    }

    private class ImmediateHandler(
        override val kind: String = KIND,
        private val action: suspend (WorkJob) -> Unit = {}
    ) : WorkHandler {
        val seenSpecs = CopyOnWriteArrayList<String>()

        override suspend fun run(job: WorkJob): WorkHandler.Outcome {
            seenSpecs += job.payload.spec
            action(job)
            return WorkHandler.Outcome.DONE
        }
    }

    private fun throwingHandler(kind: String, action: suspend () -> Unit): WorkHandler =
        object : WorkHandler {
            override val kind: String = kind

            override suspend fun run(job: WorkJob): WorkHandler.Outcome {
                action()
                return WorkHandler.Outcome.DONE
            }
        }

    internal class FakeWorkDao : WorkDao {
        private val lock = Any()
        private val rows = LinkedHashMap<Long, WorkItem>()
        private val all = MutableStateFlow<List<WorkItem>>(emptyList())
        private val observers = HashMap<Long, MutableStateFlow<WorkItem?>>()
        private var nextId = 1L

        override suspend fun insert(item: WorkItem): Long = synchronized(lock) {
            val id = if (item.id == 0L) nextId else item.id
            nextId = maxOf(nextId, id + 1)
            rows[id] = item.copy(id = id)
            publish(id)
            id
        }

        override suspend fun update(item: WorkItem): Unit = synchronized(lock) {
            rows[item.id] = item
            publish(item.id)
        }

        override suspend fun get(id: Long): WorkItem? = synchronized(lock) { rows[id] }

        override fun observe(id: Long): Flow<WorkItem?> = synchronized(lock) {
            observers.getOrPut(id) { MutableStateFlow(rows[id]) }
        }

        override fun observeAll(): Flow<List<WorkItem>> = all

        override suspend fun inState(state: String): List<WorkItem> = synchronized(lock) {
            rows.values
                .filter { it.state == state }
                .sortedWith(compareBy(WorkItem::createdAt, WorkItem::id))
        }

        override suspend fun delete(id: Long): Unit = synchronized(lock) {
            rows.remove(id)
            publish(id)
        }

        private fun publish(id: Long) {
            observers.getOrPut(id) { MutableStateFlow(rows[id]) }.value = rows[id]
            all.value = rows.values.sortedWith(
                compareByDescending<WorkItem> { it.createdAt }.thenByDescending { it.id }
            )
        }
    }

    private object UnusedAiClient : AiClient {
        override suspend fun complete(
            systemPrompt: String,
            messages: List<AiMessage>,
            maxTokens: Int,
            model: String?,
            options: RequestOptions
        ): AiResult = error("not used")

        override fun stream(
            systemPrompt: String,
            messages: List<AiMessage>,
            maxTokens: Int,
            model: String?,
            options: RequestOptions,
            onText: (String) -> Unit,
            onError: (AiError) -> Unit,
            onUsage: (TokenUsage) -> Unit,
            onReasoning: (String) -> Unit,
            onTruncated: () -> Unit,
            onEnd: (StreamReport) -> Unit
        ): Flow<Unit> = error("not used")

        override suspend fun listModels(): Result<ModelListing> = error("not used")

        override suspend fun listModelsFor(config: ProviderConfig): Result<ModelListing> =
            error("not used")

        override fun testHttpClient(): OkHttpClient = error("not used")
    }

    private companion object {
        const val KIND = "test"
        const val TIMEOUT_MS = 5_000L
    }
}
