package com.dskapp.ui.audio

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dskapp.data.ai.Capability
import com.dskapp.data.audio.AudioCodec
import com.dskapp.data.audio.AudioEdit
import com.dskapp.data.audio.AudioEffects
import com.dskapp.data.audio.AudioHandler
import com.dskapp.data.audio.AudioSpec
import com.dskapp.data.audio.Progress
import com.dskapp.data.audio.Speaker
import com.dskapp.data.audio.TimeRange
import com.dskapp.data.audio.VoiceChoice
import com.dskapp.data.library.LibraryItem
import com.dskapp.data.library.LibraryKind
import com.dskapp.data.media.MediaMaker
import com.dskapp.data.work.WorkItem
import com.dskapp.data.work.WorkPayload
import com.dskapp.data.work.WorkState
import com.dskapp.di.ServiceLocator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class AudioStudioUiState(
    val sources: List<LibraryItem> = emptyList(),
    val edits: List<AudioEdit> = emptyList(),
    val splitAt: List<Double> = emptyList(),
    val importing: Boolean = false,
    val starting: Boolean = false,
    val message: String? = null,
    val decoding: Boolean = false,
    val decodeProgress: Float = 0f,
    val preparedPath: String? = null,
    val points: FloatArray = FloatArray(0),
    val seconds: Double = 0.0,
    val silent: List<TimeRange> = emptyList(),
    val positionSeconds: Double = 0.0,
    val playing: Boolean = false,
    val recorder: RecorderState = RecorderState(),
    val job: WorkItem? = null,
    val jobFiles: List<LibraryItem> = emptyList(),
    val phoneVoices: List<String> = emptyList(),
    val voicesLoading: Boolean = false,
    val previewBusy: Boolean = false,
    val importedText: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class AudioStudioViewModel(context: Context) : ViewModel() {
    private val appContext = context.applicationContext
    private val work = ServiceLocator.work(appContext)
    private val library = ServiceLocator.library(appContext)
    private val maker: MediaMaker = ServiceLocator.media(appContext)
    private val speaker: Speaker = ServiceLocator.speaker(appContext)
    private val studioDir = File(appContext.cacheDir, "studio").apply { mkdirs() }
    private val recorder = AudioRecorder(appContext)

    private val _state = MutableStateFlow(AudioStudioUiState())
    val state = _state.asStateFlow()
    val libraryItems = library.observeAll().stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        emptyList(),
    )

    private val jobId = MutableStateFlow<Long?>(null)
    private var decodeJob: Job? = null
    private var decodedFile: File? = null
    private var player: MediaPlayer? = null
    private var playerPath: String? = null
    private var playerPrepared = false
    private var wantsToPlay = false
    private var playbackEnd: Double? = null
    private var positionJob: Job? = null
    private var initialLoaded = false
    private var voicesLoaded = false

    init {
        viewModelScope.launch {
            recorder.state.collect { recording ->
                _state.update { it.copy(recorder = recording) }
            }
        }
        viewModelScope.launch {
            jobId.flatMapLatest { id ->
                if (id == null) flowOf(null) else work.observe(id)
            }.collect { item ->
                val files = if (item?.workState == WorkState.DONE) {
                    val ids = WorkPayload.decodeOrNull(item.payload)?.files.orEmpty()
                    withContext(Dispatchers.IO) { ids.mapNotNull { library.get(it) } }
                } else {
                    emptyList()
                }
                _state.update { it.copy(job = item, jobFiles = files) }
            }
        }
    }

    fun modelFor(capability: Capability): String? = maker.modelFor(capability)

    fun loadInitial(id: Long?) {
        if (initialLoaded || id == null) return
        initialLoaded = true
        viewModelScope.launch {
            try {
                val item = withContext(Dispatchers.IO) { library.get(id) }
                if (item == null || item.kind !in setOf(LibraryKind.AUDIO.name, LibraryKind.VIDEO.name)) {
                    showMessage("소리나 영상 파일을 찾지 못했습니다. 파일 보관함에서 확인해 주세요.")
                } else {
                    installSources(listOf(item))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("파일을 열지 못했습니다. 다시 선택해 주세요.")
            }
        }
    }

    fun addLibraryItem(item: LibraryItem, single: Boolean) {
        installSources(if (single) listOf(item) else _state.value.sources + item)
    }

    fun importSources(uris: List<Uri>, single: Boolean) {
        if (uris.isEmpty() || _state.value.importing) return
        viewModelScope.launch {
            _state.update { it.copy(importing = true) }
            try {
                val imported = mutableListOf<LibraryItem>()
                var failed = 0
                withContext(Dispatchers.IO) {
                    uris.forEach { uri ->
                        try {
                            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "소리 파일"
                            var mime: String? = null
                            appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                    if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                                }
                            }
                            mime = appContext.contentResolver.getType(uri) ?: "audio/*"
                            val input = appContext.contentResolver.openInputStream(uri)
                                ?: error("파일을 읽을 수 없습니다.")
                            input.use { imported += library.import(it, name, mime!!) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed += 1
                        }
                    }
                }
                if (imported.isNotEmpty()) {
                    installSources(if (single) imported.takeLast(1) else _state.value.sources + imported)
                }
                showMessage(
                    when {
                        failed > 0 -> "가져온 파일 ${imported.size}개, 가져오지 못한 파일 ${failed}개입니다."
                        single && imported.size > 1 -> "가장 마지막 파일을 선택했습니다."
                        imported.isNotEmpty() -> "파일 ${imported.size}개를 가져왔습니다."
                        else -> "파일을 가져오지 못했습니다. 파일이 열리는지 확인해 주세요."
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("파일을 가져오지 못했습니다. 잠시 후 다시 시도해 주세요.")
            } finally {
                _state.update { it.copy(importing = false) }
            }
        }
    }

    fun removeSource(id: Long) {
        installSources(_state.value.sources.filterNot { it.id == id })
    }

    fun moveSource(id: Long, offset: Int) {
        val current = _state.value.sources
        val from = current.indexOfFirst { it.id == id }
        val to = from + offset
        if (from < 0 || to !in current.indices) return
        installSources(current.toMutableList().apply { add(to, removeAt(from)) })
    }

    private fun installSources(items: List<LibraryItem>) {
        val unique = items.distinctBy { it.id }
        _state.update {
            it.copy(
                sources = unique,
                // Their times belong to the sound that was open before.
                edits = it.edits.filterNot { edit -> edit is AudioEdit.Keep || edit is AudioEdit.Remove },
                splitAt = emptyList(),
                points = FloatArray(0),
                seconds = 0.0,
                silent = emptyList(),
                preparedPath = null,
            )
        }
        prepareWaveform()
    }

    private fun prepareWaveform() {
        decodeJob?.cancel()
        stopPlayback()
        decodedFile?.delete()
        decodedFile = null
        val source = _state.value.sources.singleOrNull()
        if (source == null) {
            _state.update { it.copy(decoding = false, decodeProgress = 0f) }
            return
        }
        val target = File(studioDir, "decoded-${UUID.randomUUID()}.wav")
        decodeJob = viewModelScope.launch {
            // Decoding blocks its thread, so it asks by itself whether it is still wanted.
            val self = coroutineContext.job
            _state.update { it.copy(decoding = true, decodeProgress = 0f) }
            try {
                val wav = withContext(Dispatchers.IO) {
                    AudioCodec.toWav(
                        library.file(source),
                        target,
                        Progress({ self.isActive }) { progress ->
                            _state.update { it.copy(decodeProgress = progress.coerceIn(0f, 1f)) }
                        },
                    )
                    val seconds = AudioCodec.seconds(target) ?: 0.0
                    val silent = AudioEffects.analyse(target).silentRanges
                    val points = AudioEffects.waveform(target, 1_200, Progress({ self.isActive }))
                    Triple(seconds, silent, points)
                }
                if (_state.value.sources.singleOrNull()?.id != source.id) {
                    target.delete()
                } else {
                    decodedFile = target
                    _state.update {
                        it.copy(
                            preparedPath = target.path,
                            seconds = wav.first,
                            silent = wav.second,
                            points = wav.third,
                            decoding = false,
                            decodeProgress = 1f,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                target.delete()
                throw cancelled
            } catch (_: Exception) {
                target.delete()
                if (_state.value.sources.singleOrNull()?.id == source.id) {
                    _state.update { it.copy(decoding = false) }
                    showMessage("소리 파형을 읽지 못했습니다. 소리가 들어 있는 파일인지 확인해 주세요.")
                }
            }
        }
    }

    fun addEdit(edit: AudioEdit) {
        _state.update { it.copy(edits = it.edits + edit) }
    }

    fun removeEdit(index: Int) {
        _state.update { it.copy(edits = it.edits.filterIndexed { at, _ -> at != index }) }
    }

    fun addSplit(seconds: Double) {
        if (seconds <= 0.0 || seconds >= _state.value.seconds) return
        _state.update {
            it.copy(splitAt = (it.splitAt + seconds).distinct().sorted())
        }
    }

    fun removeSplit(seconds: Double) {
        _state.update { it.copy(splitAt = it.splitAt - seconds) }
    }

    fun start(spec: AudioSpec, conversationId: Long?) {
        if (_state.value.starting) return
        viewModelScope.launch {
            _state.update { it.copy(starting = true) }
            try {
                val title = spec.title.ifBlank {
                    spec.speakText.lineSequence().firstOrNull()?.take(40)
                        ?: _state.value.sources.firstOrNull()?.name?.substringBeforeLast('.')
                        ?: "소리 작업"
                }
                val id = withContext(Dispatchers.IO) {
                    work.add(
                        AudioHandler.KIND,
                        title,
                        WorkPayload(spec = spec.encode()),
                        conversationId,
                    )
                }
                jobId.value = id
                _state.update { it.copy(job = null, jobFiles = emptyList()) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("작업을 시작하지 못했습니다. 잠시 후 다시 시도해 주세요.")
            } finally {
                _state.update { it.copy(starting = false) }
            }
        }
    }

    fun cancelJob(id: Long) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { work.cancel(id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("작업을 멈추지 못했습니다. 다시 시도해 주세요.")
            }
        }
    }

    fun resumeJob(id: Long) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { work.resume(id) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("작업을 다시 시작하지 못했습니다. 다시 시도해 주세요.")
            }
        }
    }

    /** A recording that could not be stored; the next tap on the button tries again. */
    private var unsaved: RecordedAudio? = null

    fun startRecording(single: Boolean) {
        unsaved?.let {
            unsaved = null
            keep(it, single)
            return
        }
        try {
            recorder.start()
        } catch (_: Exception) {
            showMessage("녹음을 시작하지 못했습니다. 마이크를 다른 앱이 사용 중인지 확인해 주세요.")
        }
    }

    fun pauseRecording() {
        try {
            recorder.pause()
        } catch (_: Exception) {
            showMessage("녹음을 잠시 멈추지 못했습니다. 녹음을 저장하고 다시 시작해 주세요.")
        }
    }

    fun resumeRecording() {
        try {
            recorder.resume()
        } catch (_: Exception) {
            showMessage("녹음을 이어서 하지 못했습니다. 녹음을 저장하고 다시 시작해 주세요.")
        }
    }

    fun stopRecording(single: Boolean) {
        if (!_state.value.recorder.isRecording) return
        val recorded = recorder.stop()
        if (recorded == null) {
            showMessage("녹음을 저장하지 못했습니다. 조금 더 길게 녹음해 주세요.")
            return
        }
        keep(recorded, single)
    }

    private fun keep(recorded: RecordedAudio, single: Boolean) {
        viewModelScope.launch {
            _state.update { it.copy(importing = true) }
            try {
                val item = withContext(Dispatchers.IO) {
                    recorded.file.inputStream().use {
                        library.import(it, recorded.name, "audio/mp4")
                    }
                }
                recorded.file.delete()
                installSources(if (single) listOf(item) else _state.value.sources + item)
                showMessage("녹음을 저장했습니다.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                unsaved = recorded
                showMessage("녹음을 저장하지 못했습니다. 저장 공간을 비운 뒤 '녹음하기'를 누르면 이 녹음부터 다시 저장합니다.")
            } finally {
                _state.update { it.copy(importing = false) }
            }
        }
    }

    fun toggleOriginal(selection: ClosedFloatingPointRange<Float>?) {
        val current = _state.value
        val path = current.preparedPath ?: current.sources.singleOrNull()?.path ?: return
        val range = selection?.takeIf { it.endInclusive > it.start }
        val start = range?.start?.toDouble()?.times(current.seconds) ?: 0.0
        val end = range?.endInclusive?.toDouble()?.times(current.seconds)
        togglePlayback(path, start, end)
    }

    fun playResult(item: LibraryItem) {
        togglePlayback(item.path, 0.0, null)
    }

    /** Switches files without losing the comparison position. */
    fun switchPlayback(original: String?, result: LibraryItem?, showResult: Boolean) {
        val path = if (showResult) result?.path else original ?: return
        if (path == null) return
        val position = _state.value.positionSeconds
        val playing = _state.value.playing || wantsToPlay
        beginPlayback(path, position, null, playing)
    }

    private fun togglePlayback(path: String, start: Double, end: Double?) {
        if (player != null && playerPath == path) {
            if (_state.value.playing || wantsToPlay) {
                pausePlayback()
            } else {
                // Goes on where it was paused, unless that is outside the chosen part.
                val position = _state.value.positionSeconds
                if (position < start - 0.05 || (end != null && position >= end - 0.05)) seek(start)
                playbackEnd = end
                wantsToPlay = true
                if (playerPrepared) {
                    runCatching { player?.start() }
                    _state.update { it.copy(playing = true) }
                    watchPosition()
                }
            }
        } else {
            beginPlayback(path, start, end, true)
        }
    }

    private fun beginPlayback(path: String, start: Double, end: Double?, autoplay: Boolean) {
        releasePlayer(keepPosition = true)
        playerPath = path
        playbackEnd = end
        wantsToPlay = autoplay
        _state.update { it.copy(positionSeconds = start.coerceAtLeast(0.0), playing = autoplay) }
        try {
            val mediaPlayer = MediaPlayer()
            player = mediaPlayer
            mediaPlayer.setDataSource(path)
            mediaPlayer.setOnPreparedListener { ready ->
                if (player !== ready) return@setOnPreparedListener
                playerPrepared = true
                val target = (_state.value.positionSeconds * 1_000).toInt()
                    .coerceIn(0, ready.duration.coerceAtLeast(0))
                ready.seekTo(target)
                if (wantsToPlay) {
                    ready.start()
                    watchPosition()
                }
            }
            mediaPlayer.setOnCompletionListener {
                positionJob?.cancel()
                wantsToPlay = false
                playbackEnd = null
                _state.update { it.copy(playing = false, positionSeconds = 0.0) }
            }
            mediaPlayer.setOnErrorListener { broken, _, _ ->
                if (player === broken) {
                    releasePlayer(keepPosition = false)
                    showMessage("소리를 재생하지 못했습니다. 파일이 손상되지 않았는지 확인해 주세요.")
                }
                true
            }
            mediaPlayer.prepareAsync()
        } catch (_: Exception) {
            releasePlayer(keepPosition = false)
            showMessage("소리를 재생하지 못했습니다. 다른 파일로 시도해 주세요.")
        }
    }

    private fun watchPosition() {
        positionJob?.cancel()
        val current = player ?: return
        positionJob = viewModelScope.launch {
            while (isActive && player === current && playerPrepared) {
                val position = runCatching { current.currentPosition / 1_000.0 }.getOrDefault(0.0)
                _state.update { it.copy(positionSeconds = position) }
                val end = playbackEnd
                if (end != null && position >= end - 0.03) {
                    current.pause()
                    wantsToPlay = false
                    _state.update { it.copy(playing = false, positionSeconds = end) }
                    break
                }
                delay(100)
            }
        }
    }

    fun pausePlayback() {
        wantsToPlay = false
        runCatching { if (playerPrepared) player?.pause() }
        _state.update { it.copy(playing = false) }
    }

    fun seek(seconds: Double) {
        _state.update { it.copy(positionSeconds = seconds.coerceAtLeast(0.0)) }
        if (playerPrepared) {
            runCatching { player?.seekTo((seconds * 1_000).toInt().coerceAtLeast(0)) }
        }
    }

    fun stopPlayback() {
        releasePlayer(keepPosition = false)
    }

    private fun releasePlayer(keepPosition: Boolean) {
        positionJob?.cancel()
        playerPrepared = false
        wantsToPlay = false
        playbackEnd = null
        player?.let { old ->
            old.setOnPreparedListener(null)
            old.setOnCompletionListener(null)
            old.setOnErrorListener(null)
            runCatching { old.stop() }
            runCatching { old.release() }
        }
        player = null
        playerPath = null
        _state.update {
            it.copy(
                playing = false,
                positionSeconds = if (keepPosition) it.positionSeconds else 0.0,
            )
        }
    }

    fun loadPhoneVoices() {
        if (voicesLoaded || _state.value.voicesLoading) return
        voicesLoaded = true
        viewModelScope.launch {
            _state.update { it.copy(voicesLoading = true) }
            try {
                val voices = speaker.phoneVoices()
                _state.update { it.copy(phoneVoices = voices) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                voicesLoaded = false
                showMessage("휴대폰 목소리를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.")
            } finally {
                _state.update { it.copy(voicesLoading = false) }
            }
        }
    }

    fun previewSpeech(text: String, voice: VoiceChoice) {
        if (text.isBlank() || _state.value.previewBusy) return
        viewModelScope.launch {
            _state.update { it.copy(previewBusy = true) }
            val target = File(studioDir, "preview-${UUID.randomUUID()}.wav")
            try {
                speaker.speak(text.take(100), voice, target)
                beginPlayback(target.path, 0.0, null, true)
            } catch (cancelled: CancellationException) {
                target.delete()
                throw cancelled
            } catch (_: Exception) {
                target.delete()
                showMessage("목소리를 만들지 못했습니다. 휴대폰 소리 설정과 모델 연결을 확인해 주세요.")
            } finally {
                _state.update { it.copy(previewBusy = false) }
            }
        }
    }

    fun readLibraryText(item: LibraryItem) {
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) { library.file(item).readText() }
                _state.update { it.copy(importedText = text) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("글 파일을 읽지 못했습니다. 읽을 수 있는 글 파일인지 확인해 주세요.")
            }
        }
    }

    fun consumeImportedText() {
        _state.update { it.copy(importedText = null) }
    }

    fun save(item: LibraryItem, target: Uri) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { library.copyTo(item, target) }
                showMessage("파일을 저장했습니다.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showMessage("선택한 곳에 파일을 저장하지 못했습니다. 저장 공간을 확인해 주세요.")
            }
        }
    }

    fun share(item: LibraryItem) {
        try {
            library.share(listOf(item))
        } catch (_: Exception) {
            showMessage("파일을 공유하지 못했습니다. 파일을 공유할 수 있는 앱을 확인해 주세요.")
        }
    }

    fun showMessage(message: String) {
        _state.update { it.copy(message = message) }
    }

    fun consumeMessage() {
        _state.update { it.copy(message = null) }
    }

    override fun onCleared() {
        decodeJob?.cancel()
        decodedFile?.delete()
        releasePlayer(keepPosition = false)
        recorder.close()
        studioDir.deleteRecursively()
        super.onCleared()
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(AudioStudioViewModel::class.java)) {
                        "Unknown ViewModel class"
                    }
                    return AudioStudioViewModel(context.applicationContext) as T
                }
            }
    }
}
