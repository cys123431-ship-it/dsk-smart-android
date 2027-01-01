package com.dskapp.ui.usage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.settings.ModelPrice
import com.dskapp.data.settings.PlanType
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.data.usage.UsageRepository
import com.dskapp.data.usage.UsageStats
import com.dskapp.data.usage.UsageSummary
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class UsagePeriod {
    DAYS_7,
    DAYS_30,
    MONTHS_12,
}

data class UsageUiState(
    val period: UsagePeriod = UsagePeriod.DAYS_30,
    val thisMonth: UsageSummary = UsageSummary(
        key = "month",
        requests = 0,
        failures = 0,
        promptTokens = 0,
        completionTokens = 0,
        costUsd = 0.0,
        unpriced = 0,
        medianFirstTokenMs = null,
        tokensPerSecond = null,
    ),
    val byDay: List<UsageSummary> = emptyList(),
    val byMonth: List<UsageSummary> = emptyList(),
    val byModel: List<UsageSummary> = emptyList(),
    val byServer: List<UsageSummary> = emptyList(),
    val byFeature: List<UsageSummary> = emptyList(),
    val settings: SettingsRepository.AppSettings? = null,
    val serverPriceHints: Map<String, ModelInfo> = emptyMap(),
    val loading: Boolean = true,
)

private data class PeriodStatistics(
    val byDay: List<UsageSummary>,
    val byMonth: List<UsageSummary>,
    val byModel: List<UsageSummary>,
    val byServer: List<UsageSummary>,
    val byFeature: List<UsageSummary>,
)

/** Loads usage outside the main thread and saves cost settings without blocking the UI. */
@OptIn(ExperimentalCoroutinesApi::class)
class UsageViewModel(
    usage: UsageRepository,
    private val settings: SettingsRepository,
) : ViewModel() {

    private val selectedPeriod = MutableStateFlow(UsagePeriod.DAYS_30)
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val events: SharedFlow<String> = _events

    private val monthSummary = usage.observeSince(UsageStats.monthStart(System.currentTimeMillis()))
        .map { entries -> UsageStats.summarize("month", entries) }
        .flowOn(Dispatchers.Default)

    private val periodStatistics = selectedPeriod
        .flatMapLatest { period ->
            usage.observeSince(periodStart(period, System.currentTimeMillis()))
                .map { entries ->
                    PeriodStatistics(
                        byDay = if (period == UsagePeriod.MONTHS_12) {
                            emptyList()
                        } else {
                            val days = if (period == UsagePeriod.DAYS_7) 7 else 30
                            UsageStats.byDay(entries, days, System.currentTimeMillis())
                        },
                        byMonth = if (period == UsagePeriod.MONTHS_12) {
                            UsageStats.byMonth(entries)
                        } else {
                            emptyList()
                        },
                        byModel = UsageStats.byModel(entries),
                        byServer = UsageStats.byServer(entries),
                        byFeature = UsageStats.byFeature(entries),
                    )
                }
        }
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5000), replay = 1)

    private val priceHints = combine(periodStatistics, settings.state) { statistics, current ->
        val keys = (statistics.byModel.map { it.key } + current.routing.prices.keys).distinct()
        // Model information may come from files, so never read it on the UI thread.
        withContext(Dispatchers.IO) {
            buildMap {
                keys.forEach { key ->
                    val info = settings.infoOf(key)
                    if (info != null && (info.priceIn != null || info.priceOut != null)) {
                        put(key, info)
                    }
                }
            }
        }
    }.catch { error ->
        if (error is CancellationException) throw error
        _events.tryEmit("서버가 알려 준 가격을 확인하지 못했습니다.")
        emit(emptyMap())
    }

    val uiState: StateFlow<UsageUiState> = combine(
        selectedPeriod,
        monthSummary,
        periodStatistics,
        settings.state,
        priceHints,
    ) { period, month, statistics, current, hints ->
        UsageUiState(
            period = period,
            thisMonth = month,
            byDay = statistics.byDay,
            byMonth = statistics.byMonth,
            byModel = statistics.byModel,
            byServer = statistics.byServer,
            byFeature = statistics.byFeature,
            settings = current,
            serverPriceHints = hints,
            loading = false,
        )
    }.catch { error ->
        if (error is CancellationException) throw error
        _events.tryEmit("통계를 불러오지 못했습니다. 잠시 후 다시 열어 주세요.")
        emit(UsageUiState(loading = false))
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        UsageUiState(),
    )

    fun selectPeriod(period: UsagePeriod) {
        selectedPeriod.value = period
    }

    fun saveBudget(text: String, stopAtLimit: Boolean) {
        budgetValidationMessage(text)?.let {
            _events.tryEmit(it)
            return
        }
        val limit = if (text.isBlank()) null else parseDecimal(text)
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settings.updateRouting {
                    it.copy(monthlyBudgetUsd = limit, stopAtBudget = stopAtLimit)
                }
                _events.emit("비용 한도를 저장했습니다.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _events.emit("비용 한도를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.")
            }
        }
    }

    fun saveServerPlan(serverId: String, plan: PlanType) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settings.saveServerPlan(serverId, plan)
                _events.emit("서버 요금제를 저장했습니다.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _events.emit("서버 요금제를 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.")
            }
        }
    }

    fun validatePrice(inputText: String, outputText: String): String? {
        if (inputText.isBlank() || outputText.isBlank()) {
            return "입력과 출력 가격을 모두 입력해 주세요."
        }
        val input = parseDecimal(inputText)
        val output = parseDecimal(outputText)
        if (input == null || output == null) {
            return "숫자는 1.5 또는 1,5처럼 입력해 주세요."
        }
        if (input < 0.0 || output < 0.0) {
            return "가격은 0보다 작게 입력할 수 없습니다."
        }
        return null
    }

    fun savePrice(modelKey: String, inputText: String, outputText: String): Boolean {
        validatePrice(inputText, outputText)?.let {
            _events.tryEmit(it)
            return false
        }
        val input = parseDecimal(inputText) ?: return false
        val output = parseDecimal(outputText) ?: return false
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settings.updateRouting {
                    it.copy(prices = it.prices + (modelKey to ModelPrice(input, output)))
                }
                _events.emit("모델 가격을 저장했습니다.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _events.emit("모델 가격을 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.")
            }
        }
        return true
    }

    fun removePrice(modelKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                settings.updateRouting { it.copy(prices = it.prices - modelKey) }
                _events.emit("직접 정한 가격을 지웠습니다.")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _events.emit("가격을 지우지 못했습니다. 잠시 후 다시 시도해 주세요.")
            }
        }
    }

    private fun budgetValidationMessage(text: String): String? {
        if (text.isBlank()) return null
        val value = parseDecimal(text)
            ?: return "숫자는 10.5 또는 10,5처럼 입력해 주세요."
        if (value <= 0.0) return "비용 한도는 0보다 커야 합니다. 한도를 두지 않으려면 비워 두세요."
        return null
    }

    private fun parseDecimal(text: String): Double? =
        text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun periodStart(period: UsagePeriod, now: Long): Long =
        Calendar.getInstance().apply {
            timeInMillis = now
            when (period) {
                UsagePeriod.DAYS_7 -> add(Calendar.DAY_OF_YEAR, -6)
                UsagePeriod.DAYS_30 -> add(Calendar.DAY_OF_YEAR, -29)
                UsagePeriod.MONTHS_12 -> {
                    set(Calendar.DAY_OF_MONTH, 1)
                    add(Calendar.MONTH, -11)
                }
            }
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    companion object {
        fun factory(
            usage: UsageRepository,
            settings: SettingsRepository,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    UsageViewModel(usage, settings) as T
            }
    }
}
