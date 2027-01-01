package com.dskapp.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DataArray
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.data.ai.Capability
import com.dskapp.data.ai.InfoSource
import com.dskapp.data.ai.ModelInfo
import com.dskapp.data.settings.ModelPrice
import com.dskapp.data.settings.ServerPresets
import com.dskapp.data.settings.ServerState
import com.dskapp.di.ServiceLocator
import java.util.Locale

/** Icon and label of what a model can do. */
fun capabilityIcon(capability: Capability): ImageVector = when (capability) {
    Capability.CHAT -> Icons.Filled.ChatBubble
    Capability.REASONING -> Icons.Filled.Psychology
    Capability.TOOLS -> Icons.Filled.Build
    Capability.VISION -> Icons.Filled.Visibility
    Capability.AUDIO_IN -> Icons.Filled.AudioFile
    Capability.VIDEO_IN -> Icons.Filled.VideoLibrary
    Capability.FILE_IN -> Icons.Filled.Description
    Capability.OCR -> Icons.Filled.DocumentScanner
    Capability.IMAGE_GEN -> Icons.Filled.Image
    Capability.IMAGE_EDIT -> Icons.Filled.Edit
    Capability.TRANSCRIBE -> Icons.Filled.RecordVoiceOver
    Capability.SPEECH -> Icons.Filled.Audiotrack
    Capability.VIDEO_GEN -> Icons.Filled.Videocam
    Capability.MUSIC -> Icons.Filled.MusicNote
    Capability.EMBEDDING -> Icons.Filled.DataArray
}

data class ModelFilter(
    val query: String = "",
    val capability: Capability? = null,
    val freeOnly: Boolean = false,
    val serverId: String? = null
)

/** Pure: which keys to show, in order. Favourites first (in their saved order), then the rest in given order. */
fun filterModels(
    models: List<String>,
    infos: (String) -> ModelInfo?,
    favorites: List<String>,
    filter: ModelFilter
): List<String> {
    val words = filter.query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val ordered = favorites.filter { it in models } + models.filterNot { it in favorites }

    return ordered.filter { key ->
        val display = ServerPresets.display(key)
        val info = infos(key)
        val matchesQuery = words.all { word -> display.contains(word, ignoreCase = true) }
        val matchesCapability = filter.capability?.let { info?.can(it) == true } ?: true
        val matchesPrice = !filter.freeOnly || info?.isFree == true
        val matchesServer = filter.serverId?.let { ServerPresets.split(key).first == it } ?: true
        matchesQuery && matchesCapability && matchesPrice && matchesServer
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    title: String,
    selected: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
    defaultLabel: String? = null,
    showAuto: Boolean = false,
    needs: Capability = Capability.CHAT
) {
    val repository = ServiceLocator.settings(LocalContext.current)
    val state by repository.state.collectAsStateWithLifecycle()
    val modelInfoVersion by repository.modelInfo.models.collectAsStateWithLifecycle()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var query by rememberSaveable { mutableStateOf("") }
    var capability by rememberSaveable { mutableStateOf<Capability?>(null) }
    var freeOnly by rememberSaveable { mutableStateOf(false) }
    var serverId by rememberSaveable { mutableStateOf<String?>(null) }

    val readyServers = state.servers.filter(ServerState::isReady)
    val multipleServers = readyServers.size > 1
    val models = remember(state.knownModels, state.servers, modelInfoVersion, needs) {
        if (needs == Capability.CHAT) {
            state.knownModels
        } else {
            state.servers.filter(ServerState::isReady).flatMap { server ->
                // Picture and speech models are only in the capability store.
                modelInfoVersion[server.id].orEmpty()
                    .filter { it.can(needs) }
                    .map { ServerPresets.qualify(server.id, it.id) }
            }.distinct()
        }
    }
    val infos = remember(models, modelInfoVersion) {
        models.associateWith(repository::infoOf)
    }
    val filter = ModelFilter(query, capability, freeOnly, serverId)
    val filtered = filterModels(models, infos::get, state.routing.favorites, filter)
    val filtering = query.isNotBlank() || capability != null || freeOnly || serverId != null
    val recents = if (filtering) {
        emptyList()
    } else {
        state.routing.recents.filter { it in filtered }.take(4)
    }
    val hasNameGuess = filtered.any { key ->
        infos[key]?.allCaps?.any { capabilityItem ->
            infos[key]?.sourceOf(capabilityItem) == InfoSource.NAME
        } == true
    }

    fun choose(key: String?) {
        if (key != null) {
            repository.updateRouting { it.used(key) }
        }
        onSelect(key)
        onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasNameGuess) {
                    Text(
                        text = "흐린 아이콘은 이름으로 추정한 기능입니다.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("모델 검색") },
                    leadingIcon = {
                        Icon(Icons.Filled.Search, contentDescription = null)
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Filled.Clear, contentDescription = "검색어 지우기")
                            }
                        }
                    }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = capability == Capability.VISION,
                        onClick = {
                            capability = capability.takeUnless { it == Capability.VISION }
                                ?: Capability.VISION
                        },
                        label = { Text(Capability.VISION.label) },
                        modifier = Modifier.heightIn(min = 40.dp)
                    )
                    FilterChip(
                        selected = capability == Capability.REASONING,
                        onClick = {
                            capability = capability.takeUnless { it == Capability.REASONING }
                                ?: Capability.REASONING
                        },
                        label = { Text(Capability.REASONING.label) },
                        modifier = Modifier.heightIn(min = 40.dp)
                    )
                    FilterChip(
                        selected = freeOnly,
                        onClick = { freeOnly = !freeOnly },
                        label = { Text("무료") },
                        modifier = Modifier.heightIn(min = 40.dp)
                    )
                    if (multipleServers) {
                        readyServers.forEach { server ->
                            FilterChip(
                                selected = serverId == server.id,
                                onClick = {
                                    serverId = serverId.takeUnless { it == server.id } ?: server.id
                                },
                                label = {
                                    Text(
                                        server.name,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.heightIn(min = 40.dp)
                            )
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (defaultLabel != null) {
                    item(key = "choice:default") {
                        ChoiceRow(
                            title = defaultLabel,
                            selected = selected == null,
                            onClick = { choose(null) }
                        )
                    }
                }

                if (showAuto) {
                    item(key = "choice:auto") {
                        ChoiceRow(
                            title = "자동 선택",
                            note = "질문마다 알맞은 모델을 고릅니다. 즐겨찾기를 정하면 그 안에서 고릅니다.",
                            selected = selected == ServerPresets.AUTO_MODEL,
                            onClick = { choose(ServerPresets.AUTO_MODEL) }
                        )
                    }
                }

                if (recents.isNotEmpty()) {
                    item(key = "section:recents") {
                        Text(
                            text = "최근 사용",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                    items(
                        items = recents,
                        key = { "recent:$it" }
                    ) { key ->
                        ModelListRow(
                            modelKey = key,
                            info = infos[key],
                            serverName = modelServerName(key, readyServers, multipleServers),
                            price = state.routing.prices[key],
                            unavailable = key in state.unavailableModels,
                            favorite = key in state.routing.favorites,
                            selected = selected == key,
                            onSelect = { choose(key) },
                            onToggleFavorite = {
                                repository.updateRouting { it.toggleFavorite(key) }
                            }
                        )
                    }
                    item(key = "section:all") {
                        Text(
                            text = "전체 모델",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }
                }

                items(
                    items = filtered,
                    key = { "model:$it" }
                ) { key ->
                    ModelListRow(
                        modelKey = key,
                        info = infos[key],
                        serverName = modelServerName(key, readyServers, multipleServers),
                        price = state.routing.prices[key],
                        unavailable = key in state.unavailableModels,
                        favorite = key in state.routing.favorites,
                        selected = selected == key,
                        onSelect = { choose(key) },
                        onToggleFavorite = {
                            repository.updateRouting { it.toggleFavorite(key) }
                        }
                    )
                }

                if (filtered.isEmpty()) {
                    item(key = "state:empty") {
                        Text(
                            text = "조건에 맞는 모델이 없습니다. 검색어나 필터를 바꿔 보세요.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelListRow(
    modelKey: String,
    info: ModelInfo?,
    serverName: String?,
    price: ModelPrice?,
    unavailable: Boolean,
    favorite: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ServerPresets.split(modelKey).second,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = modelSubtitle(info, serverName, price, unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                CapabilityIcons(info)
            }
            Spacer(modifier = Modifier.width(4.dp))
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                    contentDescription = if (favorite) "즐겨찾기 해제" else "즐겨찾기 추가",
                    tint = if (favorite) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

@Composable
private fun ChoiceRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    note: String? = null
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (note != null) {
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CapabilityIcons(info: ModelInfo?) {
    val capabilities = info?.allCaps.orEmpty().filter { it != Capability.CHAT }
    if (capabilities.isEmpty()) return

    Row(
        modifier = Modifier.padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        capabilities.forEach { capability ->
            val guessed = info?.sourceOf(capability) == InfoSource.NAME
            Icon(
                imageVector = capabilityIcon(capability),
                contentDescription = capability.label,
                modifier = Modifier
                    .size(16.dp)
                    .alpha(if (guessed) 0.5f else 1f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun modelServerName(
    key: String,
    readyServers: List<ServerState>,
    multipleServers: Boolean
): String? {
    if (!multipleServers) return null
    val serverId = ServerPresets.split(key).first
    return readyServers.firstOrNull { it.id == serverId }?.name
        ?: ServerPresets.preset(serverId)?.name
}

private fun modelSubtitle(
    info: ModelInfo?,
    serverName: String?,
    ownPrice: ModelPrice?,
    unavailable: Boolean
): String = buildList {
    serverName?.let(::add)
    info?.contextTokens?.let { add("입력 ${tokenLimit(it)}") }
    priceLabel(info, ownPrice)?.let(::add)
    if (unavailable) add("⚠ 최근 응답 실패")
}.joinToString(" · ").ifEmpty { "모델 정보가 아직 없습니다." }

private fun priceLabel(info: ModelInfo?, ownPrice: ModelPrice?): String? {
    if (info?.isFree == true) return "무료"
    val input = ownPrice?.input ?: info?.priceIn ?: return null
    val output = ownPrice?.output ?: info?.priceOut ?: return null
    if (input == 0.0 && output == 0.0) return "무료"
    return "$${priceNumber(input)}/$${priceNumber(output)}"
}

private fun priceNumber(value: Double): String =
    String.format(Locale.US, "%.2f", value)

private fun tokenLimit(tokens: Int): String = when {
    tokens >= 1_000_000 && tokens % 1_000_000 == 0 -> "${tokens / 1_000_000}M"
    tokens >= 1_000 && tokens % 1_000 == 0 -> "${tokens / 1_000}K"
    tokens >= 1_000_000 -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000 -> String.format(Locale.US, "%.1fK", tokens / 1_000.0)
    else -> tokens.toString()
}
