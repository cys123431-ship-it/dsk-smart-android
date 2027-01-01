package com.dskapp.data.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.dskapp.data.audio.Cue
import com.dskapp.data.media.MediaFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import java.io.ByteArrayOutputStream
import java.io.File

class VideoInfo(val seconds: Double, val width: Int, val height: Int, val hasAudio: Boolean)

/** One piece of the finished video. */
sealed interface Clip {
    val file: File

    data class Film(override val file: File, val start: Double = 0.0, val end: Double? = null) : Clip
    data class Still(override val file: File, val seconds: Double) : Clip
}

/** Cuts and builds videos on the phone with Media3; nothing is uploaded. */
@UnstableApi
class VideoTools(context: Context) {

    private val app = context.applicationContext

    fun info(file: File): VideoInfo = MediaMetadataRetriever().run {
        try {
            setDataSource(file.path)
            fun number(key: Int) = extractMetadata(key)?.toDoubleOrNull() ?: 0.0
            val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt() % 180 != 0
            val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
            val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
            VideoInfo(
                number(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000.0,
                if (turned) height else width, if (turned) width else height,
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null
            )
        } catch (e: RuntimeException) {
            throw IllegalArgumentException("이 휴대폰이 읽을 수 없는 영상입니다.")
        } finally {
            release()
        }
    }

    /** JPEG pictures of the given moments, at most [maxSide] pixels wide or high. */
    fun frames(file: File, seconds: List<Double>, maxSide: Int = 768): List<Pair<Double, MediaFile>> = MediaMetadataRetriever().run {
        try {
            setDataSource(file.path)
            seconds.mapNotNull { at ->
                val full = getFrameAtTime((at * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@mapNotNull null
                val scale = maxSide.toFloat() / maxOf(full.width, full.height)
                val small = if (scale < 1f) Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true) else full
                val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
                if (small !== full) small.recycle()
                full.recycle()
                at to MediaFile(bytes, "image/jpeg")
            }
        } finally {
            release()
        }
    }

    class Options(
        /** Another sound instead of, or together with, the video's own. */
        val sound: File? = null,
        val keepOwnSound: Boolean = true,
        /** The new sound starts this much later; negative skips its beginning. */
        val soundOffset: Double = 0.0,
        /** Drawn into the picture. Times are those of the finished video. */
        val cues: List<Cue> = emptyList(),
        /** Height in pixels; null keeps the original. */
        val height: Int? = null,
        val rotate: Int = 0,
        /** Smaller files that every device plays when false; better quality per byte when true. */
        val hevc: Boolean = false
    )

    /** Joins [clips] into one mp4. Cancelling the coroutine ends the export and removes the file. */
    suspend fun build(clips: List<Clip>, output: File, options: Options = Options(), onProgress: suspend (Int) -> Unit = {}) {
        require(clips.isNotEmpty()) { "영상에 넣을 것이 없습니다." }
        val first = clips.first()
        val size = when (first) {
            is Clip.Film -> info(first.file).let { it.width to it.height }
            is Clip.Still -> 1920 to 1080
        }
        val needsOneSize = clips.size > 1 || clips.any { it is Clip.Still } || options.height != null
        val composition = composition(clips, options, size, needsOneSize)
        var finished = false
        try {
            withContext(Dispatchers.Main) {
                coroutineScope {
                    val done = CompletableDeferred<Unit>()
                    val transformer = Transformer.Builder(app)
                        .setVideoMimeType(if (options.hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
                        .setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) { done.complete(Unit) }
                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                done.completeExceptionally(IllegalStateException("영상을 만들지 못했습니다(${exportException.errorCodeName}). 이 휴대폰이 지원하지 않는 형식일 수 있습니다."))
                            }
                        })
                        .build()
                    transformer.start(composition, output.path)
                    val watcher = launch {
                        val holder = ProgressHolder()
                        while (true) {
                            delay(1_000)
                            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                        }
                    }
                    try {
                        done.await()
                    } finally {
                        watcher.cancel()
                        if (!done.isCompleted || done.isCancelled) transformer.cancel()
                    }
                }
            }
            finished = true
        } finally {
            if (!finished) output.delete()
        }
    }

    private fun composition(clips: List<Clip>, options: Options, size: Pair<Int, Int>, oneSize: Boolean): Composition {
        val height = (options.height ?: size.second).let { it - it % 2 }.coerceAtLeast(2)
        val width = (size.first.toDouble() / size.second * height).toInt().let { it - it % 2 }.coerceAtLeast(2)
        val items = clips.map { clip ->
            val effects = buildList<Effect> {
                if (options.rotate % 360 != 0) add(ScaleAndRotateTransformation.Builder().setRotationDegrees(-options.rotate.toFloat()).build())
                if (oneSize) add(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))
            }
            val media = MediaItem.Builder().setUri(Uri.fromFile(clip.file))
            when (clip) {
                is Clip.Film -> media.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs((clip.start * 1000).toLong())
                        .apply { clip.end?.let { setEndPositionMs((it * 1000).toLong()) } }.build()
                )
                is Clip.Still -> media.setImageDurationMs((clip.seconds * 1000).toLong())
            }
            EditedMediaItem.Builder(media.build())
                .setRemoveAudio(options.sound != null && !options.keepOwnSound)
                .setEffects(Effects(emptyList(), effects))
                .apply { if (clip is Clip.Still) setFrameRate(30) }
                .build()
        }
        val sequences = mutableListOf(EditedMediaItemSequence.Builder(items).experimentalSetForceAudioTrack(clips.any { it is Clip.Film }).build())
        options.sound?.let { sound ->
            val skip = (-options.soundOffset).coerceAtLeast(0.0)
            val item = EditedMediaItem.Builder(
                MediaItem.Builder().setUri(Uri.fromFile(sound)).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs((skip * 1000).toLong()).build()
                ).build()
            ).setRemoveVideo(true).build()
            val sequence = EditedMediaItemSequence.Builder()
            if (options.soundOffset > 0) sequence.addGap((options.soundOffset * 1_000_000).toLong())
            sequences += sequence.addItem(item).build()
        }
        val overlay = if (options.cues.isEmpty()) emptyList() else listOf<Effect>(OverlayEffect(listOf(SubtitleOverlay(options.cues, height))))
        return Composition.Builder(sequences).setEffects(Effects(emptyList(), overlay)).build()
    }

    /** White words on a dark strip near the bottom edge. */
    private class SubtitleOverlay(private val cues: List<Cue>, private val height: Int) : TextOverlay() {
        private val settings: OverlaySettings = StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(0f, -0.85f).setOverlayFrameAnchor(0f, -1f)
            // The text is drawn at 100 px; this makes it about a twentieth of the picture's height.
            .setScale(height / 2000f, height / 2000f).build()

        override fun getText(presentationTimeUs: Long): SpannableString {
            val now = presentationTimeUs / 1_000_000.0
            val text = cues.firstOrNull { now >= it.start && now < it.end }?.text.orEmpty()
            // An empty overlay has no size, which the renderer does not accept.
            return SpannableString(text.ifEmpty { " " }).apply {
                setSpan(ForegroundColorSpan(android.graphics.Color.WHITE), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                if (text.isNotEmpty()) setSpan(BackgroundColorSpan(0xB0000000.toInt()), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }

        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings = settings
    }
}
