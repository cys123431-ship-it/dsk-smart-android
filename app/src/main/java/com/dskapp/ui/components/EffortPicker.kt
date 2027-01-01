package com.dskapp.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dskapp.data.ai.EffortChoice

/** Pick a reasoning effort, optionally with an explicit "use the app default" entry. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EffortPicker(
    selected: EffortChoice?,
    onSelect: (EffortChoice?) -> Unit,
    modifier: Modifier = Modifier,
    defaultLabel: String? = null
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (defaultLabel != null) {
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text(defaultLabel) },
                modifier = Modifier.heightIn(min = 40.dp)
            )
        }
        EffortChoice.entries.forEach { choice ->
            FilterChip(
                selected = selected == choice,
                onClick = { onSelect(choice) },
                label = { Text(choice.label) },
                modifier = Modifier.heightIn(min = 40.dp)
            )
        }
    }
}

