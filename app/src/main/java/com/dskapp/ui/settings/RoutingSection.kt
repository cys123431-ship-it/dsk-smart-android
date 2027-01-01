package com.dskapp.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.settings.AutoPreference
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.ServerState
import com.dskapp.data.settings.SettingsRepository
import com.dskapp.ui.components.ModelPickerSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val MAX_FALLBACKS = 5

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoutingSection(repository: SettingsRepository) {
    val state by repository.state.collectAsStateWithLifecycle()
    val modelInfo by repository.modelInfo.models.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val routing = state.routing

    var showFallbackPicker by rememberSaveable { mutableStateOf(false) }
    var capabilityPickerName by rememberSaveable { mutableStateOf<String?>(null) }
    var actionMessage by remember { mutableStateOf<String?>(null) }

    fun updateRouting(change: (com.dskapp.data.settings.RoutingSettings) -> com.dskapp.data.settings.RoutingSettings) {
        scope.launch {
            try {
                repository.updateRouting(change)
                actionMessage = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                actionMessage = "설정을 저장하지 못했습니다. 다시 시도하세요."
            }
        }
    }

    Text("모델 선택과 서버 전환", style = MaterialTheme.typography.titleMedium)

    Text("자동 선택 기준", style = MaterialTheme.typography.bodyMedium)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        AutoPreference.entries.forEach { preference ->
            FilterChip(
                selected = routing.autoPreference == preference,
                onClick = {
                    updateRouting { it.copy(autoPreference = preference) }
                },
                label = { Text(preference.label) },
                modifier = Modifier.heightIn(min = 40.dp)
            )
        }
    }
    Text(
        text = "대화의 모델이 ‘자동 선택’일 때 적용합니다. 즐겨찾기가 있으면 그 모델만 살펴봅니다. 품질은 공개 점수를, 속도와 안정성은 이 휴대폰에 기록된 결과를 사용합니다.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Text("서버가 멈췄을 때 대신 쓸 모델", style = MaterialTheme.typography.bodyMedium)
    routing.fallbacks.forEachIndexed { index, modelKey ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${index + 1}. ${ServerPresets.display(modelKey)}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                IconButton(
                    onClick = {
                        updateRouting { current ->
                            current.copy(fallbacks = moved(current.fallbacks, modelKey, -1))
                        }
                    },
                    enabled = index > 0,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "위로 올리기"
                    )
                }
                IconButton(
                    onClick = {
                        updateRouting { current ->
                            current.copy(fallbacks = moved(current.fallbacks, modelKey, 1))
                        }
                    },
                    enabled = index < routing.fallbacks.lastIndex,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = "아래로 내리기"
                    )
                }
                IconButton(
                    onClick = {
                        updateRouting { current ->
                            current.copy(fallbacks = current.fallbacks - modelKey)
                        }
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "목록에서 빼기"
                    )
                }
            }
        }
    }
    if (routing.fallbacks.size < MAX_FALLBACKS) {
        TextButton(
            onClick = { showFallbackPicker = true },
            modifier = Modifier.heightIn(min = 40.dp)
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Text("모델 추가")
        }
    }
    Text(
        text = "목록이 비어 있으면 다른 모델로 바꾸지 않습니다. 바꿀 때는 같은 대화와 첨부 파일을 그 모델의 서버로 보냅니다. 첫 글자가 도착하기 전에만 순서대로 시도하며 최대 5개까지 고를 수 있습니다.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    Text("기능별 모델", style = MaterialTheme.typography.bodyMedium)
    featureCapabilities().forEach { capability ->
        val available = hasReadyCapability(state.servers, modelInfo, capability)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(capability.label, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = routing.modelFor(capability)?.let(ServerPresets::display) ?: noChoiceLabel(capability),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (available) {
                    TextButton(
                        onClick = { capabilityPickerName = capability.name },
                        modifier = Modifier.heightIn(min = 40.dp)
                    ) {
                        Text("모델 고르기")
                    }
                } else {
                    Text(
                        text = "등록한 서버에 이 기능을 하는 모델이 없습니다",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (capability == Capability.VISION) {
            Text(
                text = "대화에 고른 모델이 사진을 볼 수 없을 때 사용합니다.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    actionMessage?.let { message ->
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error
        )
    }

    if (showFallbackPicker) {
        ModelPickerSheet(
            title = "대신 쓸 모델 추가",
            selected = null,
            onSelect = { modelKey ->
                showFallbackPicker = false
                if (modelKey != null && modelKey != ServerPresets.AUTO_MODEL &&
                    modelKey !in routing.fallbacks && routing.fallbacks.size < MAX_FALLBACKS
                ) {
                    updateRouting { current ->
                        if (modelKey in current.fallbacks || current.fallbacks.size >= MAX_FALLBACKS) {
                            current
                        } else {
                            current.copy(fallbacks = current.fallbacks + modelKey)
                        }
                    }
                }
            },
            onDismiss = { showFallbackPicker = false },
            defaultLabel = null,
            showAuto = false,
            needs = Capability.CHAT
        )
    }

    val capabilityPicker = capabilityPickerName?.let { name ->
        featureCapabilities().firstOrNull { it.name == name }
    }
    if (capabilityPicker != null) {
        ModelPickerSheet(
            title = capabilityPicker.label,
            selected = routing.modelFor(capabilityPicker),
            onSelect = { modelKey ->
                capabilityPickerName = null
                updateRouting { it.withModel(capabilityPicker, modelKey) }
            },
            onDismiss = { capabilityPickerName = null },
            defaultLabel = noChoiceLabel(capabilityPicker),
            showAuto = false,
            needs = capabilityPicker
        )
    }
}

private fun featureCapabilities(): List<Capability> = listOf(
    Capability.VISION,
    Capability.IMAGE_GEN,
    Capability.IMAGE_EDIT,
    Capability.TRANSCRIBE,
    Capability.SPEECH,
    Capability.VIDEO_GEN
)

private fun hasReadyCapability(
    servers: List<ServerState>,
    modelInfo: Map<String, List<ModelInfo>>,
    capability: Capability
): Boolean = servers.any { server -> server.isReady && modelInfo[server.id].orEmpty().any { it.can(capability) } }

/** Pictures go to another model only when the user names one; the rest is picked when used. */
private fun noChoiceLabel(capability: Capability): String =
    if (capability == Capability.VISION) "정하지 않음" else "자동"

/** Works on the list as it is now: with quick taps the shown position may already be old. */
private fun moved(models: List<String>, key: String, by: Int): List<String> {
    val from = models.indexOf(key)
    val to = from + by
    if (from < 0 || to !in models.indices) return models
    return models.toMutableList().apply { add(to, removeAt(from)) }
}
