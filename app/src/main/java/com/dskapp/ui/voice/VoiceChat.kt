package com.dskapp.ui.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dskapp.ui.chat.ChatUiState
import kotlinx.coroutines.delay

private enum class Turn { LISTENING, THINKING, SPEAKING, PAUSED }

/**
 * Talking back and forth: listens, sends what was said, reads the answer aloud and listens again.
 * The thread is the ordinary one, so everything said can be read there afterwards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceChat(
    state: ChatUiState,
    reader: SpeechReader,
    onSay: (String) -> Unit,
    onStopAnswer: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    val speakingId by reader.speakingId.collectAsStateWithLifecycle()
    var turn by remember { mutableStateOf(Turn.PAUSED) }
    var heard by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }
    /** Last message when the question was sent; the answer is the next one of the model. */
    var askedAfter by remember { mutableStateOf<Long?>(null) }
    var silences by remember { mutableIntStateOf(0) }
    /** Counts up to start the microphone again, also when the turn is already LISTENING. */
    var listenRound by remember { mutableIntStateOf(0) }
    val currentState by rememberUpdatedState(state)
    val say by rememberUpdatedState(onSay)

    fun listen() {
        hint = null
        heard = ""
        turn = Turn.LISTENING
        listenRound++
    }

    val microphone = remember {
        VoiceInputController(
            context = context,
            onPartial = { heard = it },
            onFinal = { text ->
                heard = text
                silences = 0
                askedAfter = currentState.messages.lastOrNull { it.id > 0 }?.id ?: 0L
                turn = Turn.THINKING
                say(text)
            },
            onError = { message ->
                // A pause for thought must not end the conversation; only the third silence does.
                silences++
                if (silences < MAX_SILENCES) listenRound++ else {
                    hint = message
                    turn = Turn.PAUSED
                }
            },
            onStateChanged = {}
        )
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else hint = "대화하려면 마이크 권한이 필요합니다."
    }
    fun start() {
        silences = 0
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    LaunchedEffect(Unit) { start() }
    LaunchedEffect(listenRound) {
        if (listenRound == 0 || turn != Turn.LISTENING) return@LaunchedEffect
        // The recogniser reports "busy" when it is asked again at once.
        delay(300)
        if (turn == Turn.LISTENING) microphone.start()
    }

    // Read the answer once it is complete and stored.
    val answer = state.messages.lastOrNull()?.takeIf { !it.isUser && it.id > 0 && it.id > (askedAfter ?: Long.MAX_VALUE) }
    LaunchedEffect(turn, state.isSending, answer?.id) {
        if (turn != Turn.THINKING || state.isSending) return@LaunchedEffect
        if (answer == null) {
            // The send button may have been refused, e.g. because no server is set up.
            delay(1_500)
            hint = "답변을 받지 못했습니다."
            turn = Turn.PAUSED
        } else if (answer.isError) {
            hint = answer.content.take(200)
            turn = Turn.PAUSED
        } else {
            turn = Turn.SPEAKING
            reader.speak(answer.id, answer.content)
            // Nothing to read, e.g. only a picture.
            if (reader.speakingId.value == null) listen()
        }
    }
    LaunchedEffect(speakingId) { if (speakingId == null && turn == Turn.SPEAKING) listen() }

    DisposableEffect(owner) {
        view.keepScreenOn = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                turn = Turn.PAUSED
                microphone.release()
                reader.stop()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            view.keepScreenOn = false
            microphone.release()
            reader.stop()
        }
    }

    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val (icon, label) = when (turn) {
                Turn.LISTENING -> Icons.Filled.Mic to "듣고 있습니다"
                Turn.THINKING -> Icons.Filled.HourglassTop to (if (state.toolRequest != null) "확인을 기다립니다" else "답을 준비하고 있습니다")
                Turn.SPEAKING -> Icons.AutoMirrored.Filled.VolumeUp to "읽고 있습니다"
                Turn.PAUSED -> Icons.Filled.MicOff to "멈췄습니다"
            }
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(72.dp))
            Text(label, style = MaterialTheme.typography.titleLarge)
            Text(
                text = hint ?: if (turn == Turn.SPEAKING) answer?.content.orEmpty() else heard.ifEmpty { "말을 마치고 잠시 기다리면 보냅니다." },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(min = 72.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onClose) { Text("끝내기") }
                when (turn) {
                    Turn.LISTENING -> Button(onClick = { microphone.release(); turn = Turn.PAUSED }) { Text("잠시 멈춤") }
                    Turn.THINKING -> Button(onClick = { onStopAnswer(); start() }) { Text("그만두고 다시 말하기") }
                    Turn.SPEAKING -> Button(onClick = { turn = Turn.PAUSED; reader.stop(); start() }) { Text("끊고 말하기") }
                    Turn.PAUSED -> Button(onClick = ::start) { Text("말하기") }
                }
            }
        }
    }
}

private const val MAX_SILENCES = 3
