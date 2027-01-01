package com.dskapp.data.work

import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.AiError
import com.dskapp.data.ai.AiMessage
import com.dskapp.data.ai.AiResult
import com.dskapp.data.ai.ModelListing
import com.dskapp.data.ai.ProviderConfig
import com.dskapp.data.ai.RequestOptions
import com.dskapp.data.ai.StopReason
import com.dskapp.data.ai.StreamReport
import com.dskapp.data.ai.TokenUsage
import com.dskapp.data.chat.ChatDao
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.settings.AiAccount
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.tools.ToolRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

/** A whole task from plan to checked answer, with a model that answers by rule. */
class TaskHandlerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dao = WorkRunnerTest.FakeWorkDao()
    private val ai = RuleClient()
    private val account = Account()
    private val noChats = Proxy.newProxyInstance(ChatDao::class.java.classLoader, arrayOf(ChatDao::class.java)) { _, method, _ ->
        error("no conversation here, but ${method.name} was called")
    } as ChatDao
    private val runner = WorkRunner(
        dao = dao,
        ai = ai,
        settings = { account },
        handlers = listOf(
            TaskHandler(ChatRepository(noChats), { ToolRunner(emptyList(), { _, _ -> true }, {}) }, { _, _ -> "" })
        ),
        keepAlive = {},
        onFinished = {},
        scope = scope,
        pause = {}
    )

    @After
    fun tearDown() = scope.cancel()

    private fun spec(review: Boolean = false, reviewers: List<String> = emptyList()) = TaskSpec(
        request = "여행 계획을 세워 줘", model = "main", reviewPlan = review, reviewers = reviewers,
        useTools = false, useWeb = false, material = "숙소는 바다 근처"
    )

    @Test
    fun cancelledPlanIsNotCarriedOutWithoutApproval() = runBlocking {
        val id = runner.add(TaskHandler.KIND, "여행", WorkPayload(spec(review = true).encode()))
        reaches(id, WorkState.REVIEW)
        runner.cancel(id)
        runner.resume(id)

        assertEquals(WorkState.REVIEW, dao.get(id)!!.workState)
        assertEquals(1, ai.prompts.size)

        runner.resume(id, payload(id))
        reaches(id, WorkState.DONE)
        assertTrue(payload(id).steps.all { it.state == StepState.DONE })
        assertEquals("정리한 답", payload(id).result)
    }

    @Test
    fun pausedReviewGoesOnWithTheReviewerThatWasMissing() = runBlocking {
        ai.hangOn = "second"
        val id = runner.add(TaskHandler.KIND, "여행", WorkPayload(spec(reviewers = listOf("first", "second")).encode()))
        withTimeout(TIMEOUT_MS) { while (ai.askedOf("second") == 0) delay(5) }
        runner.pause(id)
        assertEquals(1, payload(id).findings.size)

        ai.hangOn = null
        runner.resume(id)
        reaches(id, WorkState.DONE)

        assertEquals("the first opinion was paid for once", 1, ai.askedOf("first"))
        assertEquals(2, payload(id).findings.size)
        assertEquals("고친 답", payload(id).result)
        // A checker that does not know the material would call a right answer wrong.
        assertTrue(ai.prompts.filter { it.first == "first" || it.first == "second" }.all { "숙소는 바다 근처" in it.second })
    }

    @Test
    fun costLimitStopsTheTaskAndAHigherLimitLetsItGoOn() = runBlocking {
        account.cost = 0.6
        val id = runner.add(TaskHandler.KIND, "여행", WorkPayload(spec().encode(), maxCostUsd = 1.0))
        reaches(id, WorkState.PAUSED)
        assertTrue(dao.get(id)!!.error!!.contains("비용 한도"))
        val asked = ai.prompts.size

        runner.resume(id)
        reaches(id, WorkState.PAUSED)
        assertEquals("nothing more is spent at the limit", asked, ai.prompts.size)

        runner.resume(id, payload(id).copy(maxCostUsd = 10.0))
        reaches(id, WorkState.DONE)
        assertEquals("정리한 답", payload(id).result)
    }

    private suspend fun payload(id: Long) = WorkPayload.decode(dao.get(id)!!.payload)

    private suspend fun reaches(id: Long, state: WorkState) = withTimeout(TIMEOUT_MS) {
        while (dao.get(id)!!.workState != state || runner.active.value > 0) delay(5)
    }

    private class Account : AiAccount {
        var cost: Double? = null
        override val state = MutableStateFlow(SettingsRepository.AppSettings(baseUrl = "https://example.com", hasApiKey = true, model = "main"))
        override fun recordUsage(usage: TokenUsage) = Unit
        override fun costOf(modelKey: String, promptTokens: Long, completionTokens: Long): Double? = cost
    }

    private class RuleClient : AiClient {
        val prompts = CopyOnWriteArrayList<Pair<String, String>>()

        @Volatile
        var hangOn: String? = null

        fun askedOf(model: String) = prompts.count { it.first == model }

        override fun stream(
            systemPrompt: String, messages: List<AiMessage>, maxTokens: Int, model: String?, options: RequestOptions,
            onText: (String) -> Unit, onError: (AiError) -> Unit, onUsage: (TokenUsage) -> Unit,
            onReasoning: (String) -> Unit, onTruncated: () -> Unit, onEnd: (StreamReport) -> Unit
        ): Flow<Unit> = flow {
            val prompt = messages.last().text
            prompts += model.orEmpty() to prompt
            if (model == hangOn) awaitCancellation()
            onText(
                when {
                    "일을 나누는 사람" in systemPrompt ->
                        """{"title":"여행","steps":[{"title":"조사","brief":"찾기","role":"조사"},{"title":"일정","brief":"짜기","role":"작성"}]}"""
                    "답을 검토합니다" in systemPrompt -> "날짜가 빠졌습니다."
                    "답을 고칩니다" in systemPrompt -> "고친 답"
                    "답 하나로 정리" in systemPrompt -> "정리한 답"
                    else -> "단계 결과"
                }
            )
            onUsage(TokenUsage(10, 10))
            onEnd(StreamReport(StopReason.COMPLETE))
            emit(Unit)
        }

        override suspend fun complete(
            systemPrompt: String, messages: List<AiMessage>, maxTokens: Int, model: String?, options: RequestOptions
        ): AiResult = error("not used")
        override suspend fun listModels(): Result<ModelListing> = error("not used")
        override suspend fun listModelsFor(config: ProviderConfig): Result<ModelListing> = error("not used")
        override fun testHttpClient(): okhttp3.OkHttpClient = error("not used")
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
