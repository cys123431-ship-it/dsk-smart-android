package com.dskapp.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dskapp.data.chat.Attachment
import com.dskapp.ui.components.MessageBubble

/**
 * Conversation content: empty-state suggestions when there are no turns, otherwise the
 * message list. Auto-scrolls to the newest content while an answer streams in.
 */
@Composable
fun ChatContent(
    state: ChatUiState,
    onSuggestionClick: (String) -> Unit,
    onAttachmentClick: (Attachment) -> Unit,
    onEdit: (messageId: Long, text: String) -> Unit,
    onRegenerate: () -> Unit,
    speakingId: Long? = null,
    onSpeak: (ChatMessage) -> Unit = {},
    onToggleBookmark: (Long) -> Unit = {},
    onContinue: () -> Unit = {},
    actions: MessageActions? = null,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    // Follow the newest text until the user scrolls up to read; coming back to the end resumes.
    var follow by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to listState.canScrollForward }.collect { (moving, more) ->
            if (moving) follow = !more
        }
    }
    LaunchedEffect(state.messages.size) { follow = true }
    val last = state.messages.lastOrNull()
    LaunchedEffect(state.messages.size, last?.content?.length, last?.reasoning?.length) {
        // The offset is clamped to the end: an answer taller than the screen shows its last lines.
        if (follow && state.messages.isNotEmpty()) {
            listState.scrollToItem(state.messages.lastIndex, Int.MAX_VALUE / 2)
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        if (state.isEmpty) {
            EmptyState(
                suggestions = state.suggestions,
                onSuggestionClick = onSuggestionClick,
                modifier = Modifier.align(Alignment.Center)
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                items(state.messages, key = { it.id }) { message ->
                    MessageBubble(
                        message = message,
                        onAttachmentClick = onAttachmentClick,
                        canEdit = message.isUser && message.id > 0 && !state.isSending,
                        canRegenerate = message.id == state.regenerableId,
                        onEdit = { text -> onEdit(message.id, text) },
                        onRegenerate = onRegenerate,
                        usageText = answerFooterText(message.promptTokens, message.completionTokens, message.meta),
                        canContinue = message.id == state.continuableId,
                        onContinue = onContinue,
                        isSpeaking = message.id == speakingId,
                        onSpeak = { onSpeak(message) },
                        onToggleBookmark = { onToggleBookmark(message.id) },
                        actions = actions
                    )
                }
            }
        }
    }
}

/** ChatGPT-style greeting plus tappable suggestion chips. */
@Composable
private fun EmptyState(
    suggestions: List<String>,
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Icon(
                imageVector = Icons.Filled.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(14.dp)
            )
        }

        Spacer(Modifier.height(14.dp))

        Text(
            text = "무엇을 도와드릴까요?",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(6.dp))

        Text(
            text = "사진 해석, 문서 작성, 번역, 코딩까지\n채팅으로 요청해 보세요.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(Modifier.height(22.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            suggestions.forEach { suggestion ->
                SuggestionChip(text = suggestion, onClick = { onSuggestionClick(suggestion) })
            }
        }
    }
}

@Composable
private fun SuggestionChip(text: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shadowElevation = 0.dp,
        modifier = Modifier.widthIn(max = 420.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        )
    }
}
