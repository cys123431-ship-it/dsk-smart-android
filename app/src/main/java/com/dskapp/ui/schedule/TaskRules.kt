package com.dskapp.ui.schedule

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dskapp.data.schedule.ScheduleCalc
import com.dskapp.data.schedule.ScheduledTask
import java.time.LocalDate

private const val DAY_MS = 86_400_000L

/** How often, until when and under what conditions a task runs. Folded away: most tasks need none of it. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun TaskRules(task: ScheduledTask, onChange: (ScheduledTask) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var pickingEnd by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = { open = !open }) { Text(if (open) "반복·조건 접기" else "반복·조건 더 정하기") }
        if (!open) return@Column

        @Composable
        fun <T> choices(title: String, values: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                values.forEach { (label, value) -> FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) }) }
            }
        }
        choices("주기", listOf("매주" to 1, "2주마다" to 2, "4주마다" to 4), task.everyWeeks) { weeks ->
            onChange(task.copy(everyWeeks = weeks, startDay = task.startDay ?: LocalDate.now(ScheduleCalc.ZONE).toEpochDay()))
        }
        choices("하루에", listOf("한 번" to null, "1시간마다" to 1, "3시간마다" to 3, "6시간마다" to 6), task.everyHours) { onChange(task.copy(everyHours = it)) }
        choices("끝나는 때", listOf("계속" to null, "한 번만" to 1, "5번" to 5, "10번" to 10, "30번" to 30), task.maxRuns) {
            // Choosing a number again starts counting from the beginning.
            onChange(task.copy(maxRuns = it, runCount = 0))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { pickingEnd = true }) {
                Text(task.endDay?.let { day -> LocalDate.ofEpochDay(day).let { "${it.year}년 ${it.monthValue}월 ${it.dayOfMonth}일까지" } } ?: "마지막 날 정하기")
            }
            if (task.endDay != null) TextButton(onClick = { onChange(task.copy(endDay = null)) }) { Text("없애기") }
        }
        OutlinedTextField(
            value = task.condition,
            onValueChange = { onChange(task.copy(condition = it)) },
            label = { Text("이럴 때만 알리기 (선택)") },
            placeholder = { Text("예: 오늘 서울에 비가 올 때") },
            supportingText = { Text("실행할 때마다 AI가 확인하고, 맞지 않으면 알리지 않습니다. 확인에도 사용량이 듭니다.") },
            maxLines = 3,
            modifier = Modifier.fillMaxWidth()
        )
        @Composable
        fun switch(text: String, checked: Boolean, onToggle: (Boolean) -> Unit) = Row(
            verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { onToggle(!checked) }
        ) {
            Text(text, modifier = Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = onToggle)
        }
        switch("와이파이에서만 실행", task.onlyOnWifi) { onChange(task.copy(onlyOnWifi = it)) }
        switch("충전 중일 때만 실행", task.onlyWhenCharging) { onChange(task.copy(onlyWhenCharging = it)) }
        if (!task.usePhoneAgent) {
            choices("실패하면", listOf("다시 안 함" to 0, "1번 더" to 1, "2번 더" to 2, "5번 더" to 5), task.retries) { onChange(task.copy(retries = it)) }
        }
    }
    if (pickingEnd) {
        val state = rememberDatePickerState(initialSelectedDateMillis = (task.endDay ?: LocalDate.now(ScheduleCalc.ZONE).plusMonths(1).toEpochDay()) * DAY_MS)
        DatePickerDialog(
            onDismissRequest = { pickingEnd = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onChange(task.copy(endDay = Math.floorDiv(it, DAY_MS))) }
                    pickingEnd = false
                }) { Text("확인") }
            },
            dismissButton = { TextButton(onClick = { pickingEnd = false }) { Text("취소") } }
        ) { DatePicker(state) }
    }
}
