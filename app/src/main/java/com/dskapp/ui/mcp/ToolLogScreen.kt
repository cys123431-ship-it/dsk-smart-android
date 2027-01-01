package com.dskapp.ui.mcp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.tools.ToolLog
import com.dskapp.data.tools.ToolLogEntry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class ToolLogFilter(val label: String) {
    ALL("전체"),
    SUCCESS("성공"),
    FAILURE("실패"),
    REJECTED("거절"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ToolLogScreen(log: ToolLog, onBack: () -> Unit) {
    val entries by log.entries.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(ToolLogFilter.ALL.name) }
    var clearRequested by rememberSaveable { mutableStateOf(false) }
    val filter = ToolLogFilter.entries.firstOrNull { it.name == filterName } ?: ToolLogFilter.ALL
    val visibleEntries = remember(entries, query, filter) {
        entries.asSequence()
            .filter { entry ->
                when (filter) {
                    ToolLogFilter.ALL -> true
                    ToolLogFilter.SUCCESS -> entry.outcome == "성공"
                    ToolLogFilter.FAILURE -> entry.outcome == "실패"
                    ToolLogFilter.REJECTED -> entry.outcome == "거절"
                }
            }
            .filter { entry ->
                query.isBlank() || listOf(entry.tool, entry.source, entry.args, entry.result)
                    .any { it.contains(query.trim(), ignoreCase = true) }
            }
            .sortedByDescending { it.time }
            .toList()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("도구 기록") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "뒤로")
                    }
                },
                actions = {
                    TextButton(
                        onClick = { clearRequested = true },
                        enabled = entries.isNotEmpty(),
                        modifier = Modifier.heightIn(min = 40.dp),
                    ) {
                        Text("기록 지우기")
                    }
                },
            )
        },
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
            item(key = "explanation") {
                Text(
                    text = "도구 실행 기록은 이 휴대폰에만 저장됩니다.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item(key = "search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("기록 검색") },
                    placeholder = { Text("도구나 출처 검색") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Clear, contentDescription = "검색어 지우기")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item(key = "filters") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ToolLogFilter.entries.forEach { option ->
                        FilterChip(
                            selected = filter == option,
                            onClick = { filterName = option.name },
                            label = { Text(option.label) },
                        )
                    }
                }
            }
            if (visibleEntries.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = if (entries.isEmpty()) "아직 도구 실행 기록이 없습니다." else "검색 결과가 없습니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            } else {
                itemsIndexed(
                    items = visibleEntries,
                    key = { index, entry -> "entry_${index}_${entry.time}_${entry.tool}" },
                ) { _, entry ->
                    ToolLogCard(entry)
                }
            }
        }
    }

    if (clearRequested) {
        AlertDialog(
            onDismissRequest = { clearRequested = false },
            title = { Text("기록을 지울까요?") },
            text = { Text("이 휴대폰에 저장된 도구 실행 기록을 모두 지웁니다. 지운 기록은 되돌릴 수 없습니다.") },
            confirmButton = {
                TextButton(onClick = {
                    log.clear()
                    clearRequested = false
                }) {
                    Text("지우기", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { clearRequested = false }) { Text("취소") }
            },
        )
    }
}

@Composable
private fun ToolLogCard(entry: ToolLogEntry) {
    var expanded by rememberSaveable(entry.time, entry.tool, entry.source) {
        mutableStateOf(false)
    }
    val formatter = remember { SimpleDateFormat("MM.dd HH:mm:ss", Locale.KOREA) }
    val outcomeColor = when (entry.outcome) {
        "성공" -> MaterialTheme.colorScheme.primary
        "실패" -> MaterialTheme.colorScheme.error
        "거절" -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatter.format(Date(entry.time)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = entry.outcome,
                    style = MaterialTheme.typography.labelLarge,
                    color = outcomeColor,
                )
            }
            Text(
                text = entry.tool,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${entry.source} · ${formatDuration(entry.durationMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.heightIn(min = 40.dp),
            ) {
                Text(if (expanded) "자세한 내용 접기" else "입력과 결과 보기")
            }
            if (expanded) {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column {
                            Text("입력", style = MaterialTheme.typography.labelMedium)
                            Text(
                                text = entry.args.ifBlank { "없음" },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Column {
                            Text("결과", style = MaterialTheme.typography.labelMedium)
                            Text(
                                text = entry.result.ifBlank { "없음" },
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatDuration(durationMs: Long): String =
    if (durationMs < 1_000) {
        "${durationMs}ms"
    } else {
        String.format(Locale.KOREA, "%.1f초", durationMs / 1_000.0)
    }
