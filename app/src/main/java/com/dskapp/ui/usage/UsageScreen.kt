package com.dskapp.ui.usage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.settings.PlanType
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.usage.UsageSummary
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

private enum class ChartMeasure(val label: String) {
    COST("비용"),
    TOKENS("토큰"),
    REQUESTS("요청 수"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UsageScreen(
    viewModel: UsageViewModel,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var chartMeasureName by rememberSaveable { mutableStateOf(ChartMeasure.COST.name) }
    var selectedBarIndex by rememberSaveable { mutableStateOf(-1) }
    var showAllModels by rememberSaveable { mutableStateOf(false) }
    var showAllServers by rememberSaveable { mutableStateOf(false) }
    var showAllFeatures by rememberSaveable { mutableStateOf(false) }
    var editingModel by rememberSaveable { mutableStateOf<String?>(null) }

    var budgetText by rememberSaveable { mutableStateOf("") }
    var stopAtBudget by rememberSaveable { mutableStateOf(false) }
    var budgetInitialized by rememberSaveable { mutableStateOf(false) }

    val chartMeasure = ChartMeasure.valueOf(chartMeasureName)
    val currentSettings = state.settings

    LaunchedEffect(viewModel) {
        viewModel.events.collect { snackbarHostState.showSnackbar(it) }
    }

    LaunchedEffect(currentSettings, budgetInitialized) {
        if (!budgetInitialized && currentSettings != null) {
            budgetText = currentSettings.routing.monthlyBudgetUsd?.let(::editableDecimal).orEmpty()
            stopAtBudget = currentSettings.routing.stopAtBudget
            budgetInitialized = true
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("비용과 통계") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "period") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    UsagePeriod.entries.forEach { period ->
                        val label = when (period) {
                            UsagePeriod.DAYS_7 -> "7일"
                            UsagePeriod.DAYS_30 -> "30일"
                            UsagePeriod.MONTHS_12 -> "12개월"
                        }
                        FilterChip(
                            selected = state.period == period,
                            onClick = {
                                selectedBarIndex = -1
                                viewModel.selectPeriod(period)
                            },
                            label = { Text(label) },
                            modifier = Modifier.heightIn(min = 40.dp),
                        )
                    }
                }
            }

            item(key = "this_month") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("이번 달", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = formatUsd(state.thisMonth.costUsd),
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        StatRow("요청", "${formatInteger(state.thisMonth.requests.toLong())}건")
                        StatRow(
                            "입력 토큰",
                            "${formatInteger(state.thisMonth.promptTokens)}개",
                        )
                        StatRow(
                            "출력 토큰",
                            "${formatInteger(state.thisMonth.completionTokens)}개",
                        )
                        StatRow("실패", "${formatInteger(state.thisMonth.failures.toLong())}건")

                        val monthlyLimit = currentSettings?.routing?.monthlyBudgetUsd
                        if (monthlyLimit != null) {
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = {
                                    when {
                                        monthlyLimit > 0.0 ->
                                            (state.thisMonth.costUsd / monthlyLimit)
                                                .toFloat()
                                                .coerceIn(0f, 1f)
                                        state.thisMonth.costUsd > 0.0 -> 1f
                                        else -> 0f
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "${formatUsd(state.thisMonth.costUsd)} / ${formatUsd(monthlyLimit)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (state.thisMonth.unpriced > 0) {
                            Text(
                                text = "가격을 모르는 요청 ${state.thisMonth.unpriced}건은 비용에 넣지 않았습니다.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "cost_explanation") {
                Text(
                    text = "비용은 토큰 수에 가격을 곱한 예상값이며 실제 청구액과 다를 수 있습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item(key = "chart") {
                val monthly = state.period == UsagePeriod.MONTHS_12
                UsageChart(
                    bars = if (monthly) state.byMonth else state.byDay,
                    monthly = monthly,
                    measure = chartMeasure,
                    onMeasureChange = {
                        chartMeasureName = it.name
                        selectedBarIndex = -1
                    },
                    selectedIndex = selectedBarIndex,
                    onSelect = { selectedBarIndex = it },
                )
            }

            item(key = "models_title") {
                SectionTitle("모델별")
            }
            val modelRows = if (showAllModels) state.byModel else state.byModel.take(8)
            if (modelRows.isEmpty()) {
                item(key = "models_empty") { EmptyText() }
            } else {
                items(modelRows, key = { "model:${it.key}" }) { summary ->
                    SummaryCard(ServerPresets.display(summary.key), summary)
                }
            }
            if (state.byModel.size > 8) {
                item(key = "models_more") {
                    MoreButton(
                        expanded = showAllModels,
                        onClick = { showAllModels = !showAllModels },
                    )
                }
            }

            item(key = "servers_title") {
                SectionTitle("서버별")
            }
            val serverRows = if (showAllServers) state.byServer else state.byServer.take(8)
            if (serverRows.isEmpty()) {
                item(key = "servers_empty") { EmptyText() }
            } else {
                items(serverRows, key = { "server:${it.key}" }) { summary ->
                    SummaryCard(
                        title = ServerPresets.preset(summary.key)?.name ?: "지운 서버",
                        summary = summary,
                    )
                }
            }
            if (state.byServer.size > 8) {
                item(key = "servers_more") {
                    MoreButton(
                        expanded = showAllServers,
                        onClick = { showAllServers = !showAllServers },
                    )
                }
            }

            item(key = "features_title") {
                SectionTitle("용도별")
            }
            val featureRows = if (showAllFeatures) state.byFeature else state.byFeature.take(8)
            if (featureRows.isEmpty()) {
                item(key = "features_empty") { EmptyText() }
            } else {
                items(featureRows, key = { "feature:${it.key}" }) { summary ->
                    SummaryCard(summary.key.ifBlank { "기타" }, summary)
                }
            }
            if (state.byFeature.size > 8) {
                item(key = "features_more") {
                    MoreButton(
                        expanded = showAllFeatures,
                        onClick = { showAllFeatures = !showAllFeatures },
                    )
                }
            }

            item(key = "budget") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("비용 한도", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = budgetText,
                            onValueChange = { budgetText = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("한 달 한도 (달러)") },
                            placeholder = { Text("한도 없음") },
                            supportingText = {
                                Text("비워 두면 한도를 두지 않습니다. 쉼표나 마침표로 입력할 수 있습니다.")
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 40.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("한도를 넘으면 보내지 않기")
                                Text(
                                    text = "끄면 한도의 80%부터 알림만 보여 드립니다.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = stopAtBudget,
                                onCheckedChange = { stopAtBudget = it },
                            )
                        }
                        Button(
                            onClick = { viewModel.saveBudget(budgetText, stopAtBudget) },
                            enabled = currentSettings != null,
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text("저장")
                        }
                    }
                }
            }

            item(key = "plans") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text("서버 요금제", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "정액제·무제한과 무료 서버는 요청 비용을 $0로 계산합니다.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val readyServers = currentSettings?.servers.orEmpty().filter { it.isReady }
                        if (readyServers.isEmpty()) {
                            Text(
                                text = "준비된 서버가 없습니다.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        readyServers.forEach { server ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = server.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    PlanType.entries.forEach { plan ->
                                        FilterChip(
                                            selected = server.plan == plan,
                                            onClick = {
                                                viewModel.saveServerPlan(server.id, plan)
                                            },
                                            label = { Text(plan.label) },
                                            modifier = Modifier.heightIn(min = 40.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "prices_title") {
                SectionTitle("모델별 가격")
            }
            val priceModels = (state.byModel.map { it.key } +
                currentSettings?.routing?.prices?.keys.orEmpty())
                .distinct()
                .sortedBy { ServerPresets.display(it) }
            if (priceModels.isEmpty()) {
                item(key = "prices_empty") {
                    Text(
                        text = "이 기간에 사용한 모델이나 직접 가격을 정한 모델이 여기에 나타납니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(priceModels, key = { "price:$it" }) { modelKey ->
                    val ownPrice = currentSettings?.routing?.prices?.get(modelKey)
                    Card(
                        onClick = { editingModel = modelKey },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = ServerPresets.display(modelKey),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (ownPrice == null) {
                                    "직접 정한 가격이 없습니다."
                                } else {
                                    "입력 ${formatRate(ownPrice.input)} / 출력 ${formatRate(ownPrice.output)} · 100만 토큰당"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    val modelKey = editingModel
    if (modelKey != null) {
        val ownPrice = currentSettings?.routing?.prices?.get(modelKey)
        var inputPrice by rememberSaveable(modelKey) {
            mutableStateOf(ownPrice?.input?.let(::editableDecimal).orEmpty())
        }
        var outputPrice by rememberSaveable(modelKey) {
            mutableStateOf(ownPrice?.output?.let(::editableDecimal).orEmpty())
        }
        var priceError by rememberSaveable(modelKey) { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { editingModel = null },
            title = {
                Text(
                    text = ServerPresets.display(modelKey),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "100만 토큰당 가격을 달러로 입력해 주세요.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = inputPrice,
                        onValueChange = {
                            inputPrice = it
                            priceError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("입력 가격") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    OutlinedTextField(
                        value = outputPrice,
                        onValueChange = {
                            outputPrice = it
                            priceError = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("출력 가격") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    )
                    state.serverPriceHints[modelKey]?.let { hint ->
                        Text(
                            text = serverPriceHint(hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    priceError?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val validation = viewModel.validatePrice(inputPrice, outputPrice)
                        if (validation != null) {
                            priceError = validation
                        } else if (viewModel.savePrice(modelKey, inputPrice, outputPrice)) {
                            editingModel = null
                        }
                    },
                ) {
                    Text("저장")
                }
            },
            dismissButton = {
                Row {
                    if (ownPrice != null) {
                        TextButton(
                            onClick = {
                                viewModel.removePrice(modelKey)
                                editingModel = null
                            },
                        ) {
                            Text("지우기")
                        }
                    }
                    TextButton(onClick = { editingModel = null }) {
                        Text("닫기")
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsageChart(
    bars: List<UsageSummary>,
    monthly: Boolean,
    measure: ChartMeasure,
    onMeasureChange: (ChartMeasure) -> Unit,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("그래프", style = MaterialTheme.typography.titleMedium)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ChartMeasure.entries.forEach { option ->
                    FilterChip(
                        selected = measure == option,
                        onClick = { onMeasureChange(option) },
                        label = { Text(option.label) },
                        modifier = Modifier.heightIn(min = 40.dp),
                    )
                }
            }

            if (bars.isEmpty()) {
                Text(
                    text = "기록이 없어 그래프가 비어 있습니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val values = bars.map { chartValue(it, measure) }
                val highestValue = values.maxOrNull() ?: 0.0
                val highestIndex = values.indices
                    .maxByOrNull { values[it] }
                    ?.takeIf { values[it] > 0.0 }
                val total = values.sum()
                val highestText = if (highestIndex == null) {
                    "가장 높은 값: 없음"
                } else {
                    "가장 높은 값: ${chartDateLabel(bars[highestIndex].key, monthly)} · " +
                        formatChartValue(measure, values[highestIndex])
                }
                val highestDescription = if (highestIndex == null) {
                    if (monthly) "가장 높은 달은 없습니다." else "가장 높은 날은 없습니다."
                } else {
                    val period = if (monthly) "달" else "날"
                    "가장 높은 ${period}은 ${chartDateLabel(bars[highestIndex].key, monthly)}, " +
                        "${formatChartValue(measure, values[highestIndex])}입니다."
                }
                val description =
                    "전체 ${measure.label} ${formatChartValue(measure, total)}입니다. $highestDescription"

                Text(
                    text = highestText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    // Forty-pixel-wide slots keep every bar touchable on narrow phones.
                    val requiredWidth = 40.dp * bars.size
                    val chartWidth = if (requiredWidth > maxWidth) requiredWidth else maxWidth
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                    ) {
                        val barColor = MaterialTheme.colorScheme.primary
                        Canvas(
                            modifier = Modifier
                                .width(chartWidth)
                                .height(180.dp)
                                .pointerInput(bars) {
                                    detectTapGestures { offset ->
                                        if (size.width > 0 && bars.isNotEmpty()) {
                                            val slotWidth = size.width.toFloat() / bars.size
                                            val index = (offset.x / slotWidth)
                                                .toInt()
                                                .coerceIn(0, bars.lastIndex)
                                            onSelect(index)
                                        }
                                    }
                                }
                                .semantics(mergeDescendants = true) {
                                    contentDescription = description
                                },
                        ) {
                            val slotWidth = size.width / bars.size
                            val barWidth = slotWidth * 0.62f
                            values.forEachIndexed { index, value ->
                                if (value > 0.0 && highestValue > 0.0) {
                                    val normalized = (value / highestValue).toFloat()
                                    val barHeight = (size.height * normalized)
                                        .coerceAtLeast(2.dp.toPx())
                                    drawRect(
                                        color = barColor,
                                        topLeft = Offset(
                                            x = index * slotWidth + (slotWidth - barWidth) / 2f,
                                            y = size.height - barHeight,
                                        ),
                                        size = Size(barWidth, barHeight),
                                    )
                                }
                            }
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = chartDateLabel(bars.first().key, monthly),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = chartDateLabel(bars.last().key, monthly),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }

                if (selectedIndex in bars.indices) {
                    Text(
                        text = "${chartDateLabel(bars[selectedIndex].key, monthly)} · " +
                            formatChartValue(measure, values[selectedIndex]),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SummaryCard(title: String, summary: UsageSummary) {
    val answered = summary.requests - summary.failures
    val allUnpriced = answered == 0 || summary.unpriced >= answered
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (allUnpriced) "가격 모름" else formatUsd(summary.costUsd),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "요청 ${formatInteger(summary.requests.toLong())}건 · " +
                    "성공률 ${(summary.successRate * 100).roundToInt()}%",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = summary.medianFirstTokenMs?.let {
                    "첫 답변 ${String.format(Locale.US, "%.1f", it / 1000.0)}초"
                } ?: "첫 답변 시간 정보 없음",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = summary.tokensPerSecond?.let {
                    "초당 토큰 ${String.format(Locale.US, "%.1f", it)}개"
                } ?: "초당 토큰 정보 없음",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun EmptyText() {
    Text(
        text = "아직 기록이 없습니다.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MoreButton(expanded: Boolean, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(if (expanded) "8개만 보기" else "모두 보기")
    }
}

private fun chartValue(summary: UsageSummary, measure: ChartMeasure): Double =
    when (measure) {
        ChartMeasure.COST -> summary.costUsd
        ChartMeasure.TOKENS -> summary.totalTokens.toDouble()
        ChartMeasure.REQUESTS -> summary.requests.toDouble()
    }

private fun formatChartValue(measure: ChartMeasure, value: Double): String =
    when (measure) {
        ChartMeasure.COST -> formatUsd(value)
        ChartMeasure.TOKENS -> "${formatInteger(value.toLong())}개"
        ChartMeasure.REQUESTS -> "${formatInteger(value.toLong())}건"
    }

private fun chartDateLabel(key: String, monthly: Boolean): String {
    val parts = key.split("-")
    if (monthly && parts.size >= 2) {
        val month = parts[1].toIntOrNull()
        if (month != null) return "${parts[0]}년 ${month}월"
    }
    if (!monthly && parts.size >= 2) {
        val month = parts[0].toIntOrNull()
        val day = parts[1].toIntOrNull()
        if (month != null && day != null) return "${month}월 ${day}일"
    }
    return key
}

private fun formatUsd(value: Double): String =
    String.format(Locale.US, "$%.2f", value)

private fun formatRate(value: Double): String {
    val formatted = String.format(Locale.US, "%.6f", value)
        .trimEnd('0')
        .trimEnd('.')
    return "$$formatted"
}

private fun editableDecimal(value: Double): String =
    if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

private fun formatInteger(value: Long): String =
    NumberFormat.getIntegerInstance(Locale.KOREA).format(value)

private fun serverPriceHint(info: ModelInfo): String {
    val input = info.priceIn?.let(::formatRate) ?: "가격 모름"
    val output = info.priceOut?.let(::formatRate) ?: "가격 모름"
    return "서버가 알려 준 가격: 입력 $input / 출력 $output · 100만 토큰당"
}
