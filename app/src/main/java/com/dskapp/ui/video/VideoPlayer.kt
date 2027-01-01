package com.dskapp.ui.video

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.FrameLayout
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** Lets the screen read the position and seek. */
class PlayerHandle {
    private var player: Player? = null
    private var currentPosition by mutableLongStateOf(0L)

    val positionMs: Long get() = currentPosition

    fun seekTo(ms: Long) {
        currentPosition = ms.coerceAtLeast(0L)
        player?.seekTo(currentPosition)
    }

    fun pause() {
        player?.pause()
    }

    internal fun attach(player: Player) {
        this.player = player
        player.seekTo(currentPosition)
    }

    internal fun update(position: Long) {
        currentPosition = position.coerceAtLeast(0L)
    }

    internal fun detach(player: Player) {
        currentPosition = player.currentPosition.coerceAtLeast(0L)
        if (this.player === player) this.player = null
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VideoPlayer(
    file: File,
    modifier: Modifier = Modifier,
    state: PlayerHandle? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val retainedHandle = rememberSaveable(
        file.absolutePath,
        saver = Saver<PlayerHandle, Long>(
            save = { it.positionMs },
            restore = { PlayerHandle().apply { seekTo(it) } },
        ),
    ) { PlayerHandle() }
    val handle = state ?: retainedHandle
    var speed by rememberSaveable(file.absolutePath) { mutableStateOf(1.0f) }
    var playbackError by remember(file.absolutePath) { mutableStateOf(false) }
    val player = remember(file.absolutePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            handle.attach(this)
        }
    }
    val audio = isAudioFile(file)

    LaunchedEffect(player, speed) {
        player.setPlaybackSpeed(speed)
    }
    LaunchedEffect(player, handle) {
        while (true) {
            handle.update(player.currentPosition)
            delay(250)
        }
    }
    DisposableEffect(player, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playbackError = true
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                handle.update(player.currentPosition)
                player.pause()
            }
        }
        player.addListener(listener)
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.removeListener(listener)
            handle.detach(player)
            player.release()
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AndroidView(
            factory = { viewContext ->
                PlayerView(viewContext).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    )
                    useController = true
                    controllerAutoShow = true
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    this.player = player
                }
            },
            update = { it.player = player },
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (audio) Modifier.height(112.dp)
                    else Modifier.aspectRatio(16f / 9f)
                ),
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "재생 속도",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            listOf(0.5f, 1.0f, 1.5f, 2.0f).forEach { value ->
                FilterChip(
                    selected = speed == value,
                    onClick = { speed = value },
                    label = { Text("${value}배", maxLines = 1) },
                    modifier = Modifier.heightIn(min = 40.dp),
                )
            }
        }
        if (playbackError) {
            Text(
                text = "이 파일을 재생할 수 없습니다. 파일이 손상되지 않았는지 확인해 주세요.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaPlayerDialog(
    path: String,
    name: String,
    mime: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = remember(path) { File(path) }
    var message by rememberSaveable(path) { mutableStateOf<String?>(null) }
    var saving by rememberSaveable(path) { mutableStateOf(false) }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(mime.ifBlank { "*/*" })
    ) { target ->
        if (target == null) return@rememberLauncherForActivityResult
        scope.launch {
            saving = true
            message = null
            try {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(target)
                        ?: error("저장 위치를 열 수 없습니다.")
                    output.use { destination ->
                        file.inputStream().use { source -> source.copyTo(destination) }
                    }
                }
                message = "파일을 저장했습니다."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "파일을 저장하지 못했습니다. 저장 위치를 확인하고 다시 시도해 주세요."
            } finally {
                saving = false
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                name,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            VideoPlayer(file = file, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { saveLauncher.launch(name) },
                    enabled = !saving,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null)
                    Text(if (saving) "저장 중…" else "저장", maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            message = shareMedia(context, file, mime)
                        }
                    },
                    enabled = !saving,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null)
                    Text("공유", maxLines = 1)
                }
            }
            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Filled.Close, contentDescription = null)
                Text("닫기")
            }
        }
    }
}

private suspend fun shareMedia(context: Context, file: File, mime: String): String = try {
    val uri = withContext(Dispatchers.IO) {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime.ifBlank { "*/*" }
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "파일 공유"))
    "공유할 앱을 골라 주세요."
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    "파일을 공유하지 못했습니다. 공유할 수 있는 앱을 확인해 주세요."
}

private fun isAudioFile(file: File): Boolean =
    file.extension.lowercase(Locale.ROOT) in setOf(
        "aac", "flac", "m4a", "mp3", "oga", "ogg", "opus", "wav", "wma"
    )
