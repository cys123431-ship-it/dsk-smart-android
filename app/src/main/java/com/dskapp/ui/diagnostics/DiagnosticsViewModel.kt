package com.dskapp.ui.diagnostics

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.BuildConfig
import com.dskapp.data.ai.ApiType
import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.CapabilityProbe
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.ai.ModelRefresher
import com.dskapp.data.ai.AiClient
import com.dskapp.data.ai.userText
import com.dskapp.data.chat.AnswerMeta
import com.dskapp.data.chat.ChatRepository
import com.dskapp.data.log.DiagnosticReport
import com.dskapp.data.log.ErrorLog
import com.dskapp.data.log.ServerCheck
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.usage.UsageRepository
import com.dskapp.di.ServiceLocator
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One answer's reception figures. Message contents are deliberately not retained here. */
data class ReceptionCheck(
    val id: String,
    val model: String,
    val stopReason: String,
    val receivedChars: Int,
    val storedChars: Int,
    val continues: Int,
    val createdAt: Long,
    val tooShort: Boolean,
)

data class DiagnosticsUiState(
    val checkingServers: Boolean = false,
    val serverChecks: List<ServerCheck> = emptyList(),
    val selectedModel: String? = null,
    val modelInfo: ModelInfo? = null,
    val testingModel: Boolean = false,
    val testResults: Map<Capability, CapabilityProbe.Outcome> = emptyMap(),
    val loadingReceptions: Boolean = false,
    val receptions: List<ReceptionCheck> = emptyList(),
    val errorCount: Int = 0,
    val lastErrorTime: String? = null,
    val errorLog: String = "",
    val exporting: Boolean = false,
    val message: String? = null,
)

private data class ErrorSnapshot(
    val count: Int,
    val lastTime: String?,
    val text: String,
)

/** Runs explicit diagnostics and prepares a redacted text report. */
class DiagnosticsViewModel(
    context: Context,
    private val settings: SettingsRepository,
    private val chats: ChatRepository,
    usage: UsageRepository,
    private val ai: AiClient,
    private val refresher: ModelRefresher,
) : ViewModel() {

    private val appContext = context.applicationContext
    private val initialModel = settings.state.value.model.takeUnless {
        it.isBlank() || it == ServerPresets.AUTO_MODEL
    }
    private val _state = MutableStateFlow(
        DiagnosticsUiState(
            selectedModel = initialModel,
            modelInfo = initialModel?.let(settings::infoOf),
        )
    )
    val state: StateFlow<DiagnosticsUiState> = _state.asStateFlow()

    private var serverCheckJob: Job? = null

    init {
        refreshReceptions()
        refreshErrorLog()
    }

    /** Checks ready servers one at a time so failures stay attributable and timing is meaningful. */
    fun checkServers() {
        if (_state.value.checkingServers) return
        val servers = settings.state.value.servers.filter { it.isReady }
        if (servers.isEmpty()) {
            _state.update { it.copy(message = "검사할 수 있는 서버가 없습니다. 서버 주소와 키를 먼저 확인하세요.") }
            return
        }
        _state.update { it.copy(checkingServers = true, serverChecks = emptyList(), message = null) }
        serverCheckJob = viewModelScope.launch {
            try {
                for (server in servers) {
                    val started = SystemClock.elapsedRealtime()
                    try {
                        val listing = withContext(Dispatchers.IO) {
                            val result = ai.listModelsFor(settings.serverConfig(server.id)).getOrThrow()
                            refresher.saveInfo(server.id, result)
                            result
                        }
                        val took = SystemClock.elapsedRealtime() - started
                        _state.update { current ->
                            current.copy(
                                serverChecks = current.serverChecks + ServerCheck(
                                    serverId = server.id,
                                    name = server.name,
                                    ok = true,
                                    detail = "모델 목록을 받았습니다.",
                                    tookMs = took,
                                    models = listing.all.size,
                                )
                            )
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        val took = SystemClock.elapsedRealtime() - started
                        val detail = failureDetail("응답을 받지 못했습니다.", error)
                        withContext(Dispatchers.IO) {
                            ErrorLog.record("diagnostics", "${server.name} 서버 검사 실패", error)
                        }
                        _state.update { current ->
                            current.copy(
                                serverChecks = current.serverChecks + ServerCheck(
                                    serverId = server.id,
                                    name = server.name,
                                    ok = false,
                                    detail = detail,
                                    tookMs = took,
                                    models = 0,
                                )
                            )
                        }
                    }
                }
                _state.update { it.copy(message = "모든 서버 검사를 마쳤습니다.") }
            } finally {
                _state.update { it.copy(checkingServers = false, modelInfo = it.selectedModel?.let(settings::infoOf)) }
                serverCheckJob = null
                refreshErrorLog()
            }
        }
    }

    fun stopServerChecks() {
        serverCheckJob?.cancel()
    }

    fun selectModel(modelKey: String?) {
        if (_state.value.testingModel) return
        _state.update {
            it.copy(
                selectedModel = modelKey,
                modelInfo = modelKey?.let(settings::infoOf),
                testResults = emptyMap(),
            )
        }
    }

    /** Saves only definitive results; an unreachable server does not condemn the model. */
    fun testSelectedModel() {
        if (_state.value.testingModel) return
        val modelKey = _state.value.selectedModel
        if (modelKey == null) {
            _state.update { it.copy(message = "먼저 검사할 모델을 선택하세요.") }
            return
        }
        val (serverId, model) = ServerPresets.split(modelKey)
        viewModelScope.launch {
            _state.update { it.copy(testingModel = true, testResults = emptyMap(), message = null) }
            try {
                for (capability in CapabilityProbe.TESTABLE) {
                    val outcome = withContext(Dispatchers.IO) {
                        CapabilityProbe.test(ai, modelKey, capability)
                    }
                    val works = when (outcome) {
                        CapabilityProbe.Outcome.Works -> true
                        is CapabilityProbe.Outcome.Fails -> false
                        is CapabilityProbe.Outcome.Unknown -> null
                    }
                    if (works != null) {
                        withContext(Dispatchers.IO) {
                            settings.modelInfo.saveTest(serverId, model, capability, works)
                        }
                    }
                    _state.update { current ->
                        current.copy(
                            testResults = current.testResults + (capability to outcome),
                            modelInfo = settings.infoOf(modelKey),
                        )
                    }
                }
                _state.update { it.copy(message = "모델 기능 시험을 마쳤습니다.") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(message = failureDetail("기능 시험을 마치지 못했습니다.", error)) }
            } finally {
                _state.update { it.copy(testingModel = false) }
            }
        }
    }

    /** Reads only the ten newest threads and keeps the newest twenty answers with metadata. */
    fun refreshReceptions() {
        viewModelScope.launch {
            _state.update { it.copy(loadingReceptions = true) }
            try {
                val checks = withContext(Dispatchers.IO) {
                    val conversations = chats.allConversations()
                        .sortedByDescending { it.updatedAt }
                        .take(10)
                    conversations.flatMap { conversation ->
                        chats.messages(conversation.id).mapNotNull { message ->
                            if (!message.role.toString().equals("assistant", ignoreCase = true)) {
                                return@mapNotNull null
                            }
                            val meta = AnswerMeta.decode(message.meta) ?: return@mapNotNull null
                            ReceptionCheck(
                                id = "${conversation.id}:${message.id}",
                                model = ServerPresets.display(meta.model),
                                stopReason = meta.stopReason.userText,
                                receivedChars = meta.receivedChars,
                                storedChars = meta.storedChars,
                                continues = meta.continues,
                                createdAt = message.createdAt,
                                tooShort = messageStoredMuchShorter(meta),
                            )
                        }
                    }.sortedByDescending { it.createdAt }.take(20)
                }
                _state.update { it.copy(receptions = checks) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(message = failureDetail("답변 기록을 읽지 못했습니다.", error)) }
            } finally {
                _state.update { it.copy(loadingReceptions = false) }
            }
        }
    }

    fun refreshErrorLog() {
        viewModelScope.launch {
            try {
                val snapshot = withContext(Dispatchers.IO) {
                    ErrorSnapshot(
                        count = ErrorLog.entryCount(),
                        lastTime = ErrorLog.lastEntryTime(),
                        text = ErrorLog.read().takeLast(ERROR_TEXT_LIMIT),
                    )
                }
                _state.update {
                    it.copy(
                        errorCount = snapshot.count,
                        lastErrorTime = snapshot.lastTime,
                        errorLog = snapshot.text,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(message = failureDetail("오류 기록을 읽지 못했습니다.", error)) }
            }
        }
    }

    fun clearErrorLog() {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { ErrorLog.clear() }
                _state.update {
                    it.copy(
                        errorCount = 0,
                        lastErrorTime = null,
                        errorLog = "",
                        message = "오류 기록을 지웠습니다.",
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(message = failureDetail("오류 기록을 지우지 못했습니다.", error)) }
            }
        }
    }

    /**
     * Writes the report off the main thread, then gives the file to the screen for FileProvider
     * sharing. Sharing errors also surface through the same snackbar path as export failures.
     */
    fun exportReport(onReady: (File) -> Unit) {
        if (_state.value.exporting) return
        viewModelScope.launch {
            _state.update { it.copy(exporting = true, message = null) }
            try {
                val file = withContext(Dispatchers.IO) {
                    val report = createReport()
                    val directory = File(appContext.cacheDir, "exports")
                    if (!directory.exists() && !directory.mkdirs()) {
                        throw IllegalStateException("export directory could not be created")
                    }
                    val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    File(directory, "diagnostics-$timestamp.txt").apply {
                        writeText(report, Charsets.UTF_8)
                    }
                }
                onReady(file)
                refreshErrorLog()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(message = failureDetail("진단 기록을 내보내지 못했습니다.", error)) }
            } finally {
                _state.update { it.copy(exporting = false) }
            }
        }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    private fun createReport(): String {
        val snapshot = state.value
        val latestErrors = ErrorLog.read().takeLast(ERROR_TEXT_LIMIT)
        val servers = settings.state.value.servers
        val serverText = if (servers.isEmpty()) {
            "등록된 서버가 없습니다."
        } else {
            servers.joinToString("\n") { server ->
                "- ${server.name} · ${apiTypeLabel(server.apiType)} · 모델 ${server.models.size}개"
            }
        }
        val checksText = if (snapshot.serverChecks.isEmpty()) {
            "아직 서버를 검사하지 않았습니다."
        } else {
            snapshot.serverChecks.joinToString("\n") { check ->
                "- ${check.name} · ${if (check.ok) "정상" else "실패"} · " +
                    "${check.tookMs?.let { "${it}밀리초" } ?: "시간 없음"} · " +
                    "모델 ${check.models}개 · ${check.detail}"
            }
        }
        val receptionText = if (snapshot.receptions.isEmpty()) {
            "확인할 답변 기록이 없습니다."
        } else {
            snapshot.receptions.joinToString("\n") { row ->
                "- ${formatTime(row.createdAt)} · ${row.model} · 받은 ${row.receivedChars}자 · " +
                    "저장 ${row.storedChars}자 · 이어 받기 ${row.continues}회 · ${row.stopReason}"
            }
        }
        return DiagnosticReport.build(
            listOf(
                "앱과 기기" to (
                    "앱 버전: ${BuildConfig.VERSION_NAME}\n" +
                        "Android: ${Build.VERSION.RELEASE}\n" +
                        "기기: ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                        "현재 스레드 수: ${Thread.activeCount()}개"
                    ),
                "서버" to serverText,
                "최근 서버 검사" to checksText,
                "답변 수신 점검" to receptionText,
                "오류 기록" to latestErrors.ifBlank { "오류 기록이 없습니다." },
            )
        )
    }

    private fun messageStoredMuchShorter(meta: AnswerMeta): Boolean =
        meta.receivedChars > 0 && meta.storedChars < meta.receivedChars * 0.9

    private fun apiTypeLabel(type: ApiType): String = when (type) {
        ApiType.AUTO -> "연결 방식 자동 인식"
        ApiType.CHAT -> "채팅 연결 방식"
        ApiType.RESPONSES -> "응답 연결 방식"
        else -> "연결 방식 ${type.name}"
    }

    private fun formatTime(time: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREA).format(Date(time))

    private fun failureDetail(prefix: String, error: Exception): String {
        val reason = error.message?.takeIf { it.isNotBlank() }
            ?.let { DiagnosticReport.redact(it).take(240) }
        return reason?.let { "$prefix\n$it" } ?: prefix
    }

    companion object {
        private const val ERROR_TEXT_LIMIT = 20_000

        fun factory(context: Context): ViewModelProvider.Factory {
            val appContext = context.applicationContext
            return object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    if (!modelClass.isAssignableFrom(DiagnosticsViewModel::class.java)) {
                        throw IllegalArgumentException("Unsupported ViewModel: ${modelClass.name}")
                    }
                    @Suppress("UNCHECKED_CAST")
                    return DiagnosticsViewModel(
                        context = appContext,
                        settings = ServiceLocator.settings(appContext),
                        chats = ServiceLocator.chats(appContext),
                        usage = ServiceLocator.usage(appContext),
                        ai = ServiceLocator.aiClient(appContext),
                        refresher = ServiceLocator.modelRefresher(appContext),
                    ) as T
                }
            }
        }
    }
}
