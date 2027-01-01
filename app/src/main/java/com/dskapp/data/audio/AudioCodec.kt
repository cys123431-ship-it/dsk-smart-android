package com.dskapp.data.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Turns any sound the phone can play (also of a video) into wav and wav into m4a, without a server. */
object AudioCodec {

    private const val WAIT_US = 10_000L

    fun hasAudio(input: File): Boolean = withExtractor(input) { audioTrack(it) != null }

    /** Length in seconds as the file states it; null when it does not. */
    fun seconds(input: File): Double? = withExtractor(input) { extractor ->
        val format = audioTrack(extractor)?.let(extractor::getTrackFormat) ?: return@withExtractor null
        if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0 else null
    }

    fun toWav(input: File, output: File, progress: Progress = Progress()) = withExtractor(input) { extractor ->
        val track = requireNotNull(audioTrack(extractor)) { "소리가 들어 있지 않은 파일입니다." }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val total = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val decoder = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
        var writer: WavWriter? = null
        var finished = false
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var isFloat = false
            val stall = StallGuard()
            while (!finished) {
                check(progress)
                stall.check()
                if (!inputEnded) {
                    val index = decoder.dequeueInputBuffer(WAIT_US)
                    if (index >= 0) {
                        stall.moved()
                        val size = extractor.readSampleData(requireNotNull(decoder.getInputBuffer(index)), 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val index = decoder.dequeueOutputBuffer(info, WAIT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        // The real format of the sound; the container may state another one.
                        val actual = decoder.outputFormat
                        channels = actual.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        rate = actual.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        isFloat = actual.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            actual.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    else -> if (index >= 0) {
                            stall.moved()
                        if (info.size > 0) {
                            val buffer = requireNotNull(decoder.getOutputBuffer(index))
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val samples = samples(buffer.slice().order(ByteOrder.nativeOrder()), isFloat)
                            val kept = if (channels > 2) toStereo(samples, channels) else samples
                            val target = writer ?: WavWriter(output, rate, channels.coerceAtMost(2)).also { writer = it }
                            target.write(kept, kept.size)
                            if (total > 0) progress.onProgress((info.presentationTimeUs.toFloat() / total).coerceIn(0f, 1f))
                        }
                        decoder.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) finished = true
                    }
                }
            }
            requireNotNull(writer) { "파일에서 소리를 읽지 못했습니다." }
        } finally {
            runCatching { decoder.stop() }
            decoder.release()
            writer?.close()
            if (!finished) output.delete()
        }
    }

    /** AAC in an m4a file. Rates above 48 kHz are brought down first by the caller. */
    fun toM4a(input: File, output: File, bitRate: Int = 128_000, progress: Progress = Progress()) {
        WavReader(input).use { reader ->
            require(reader.sampleRate in 8_000..48_000) { "이 음질(${reader.sampleRate}Hz)은 m4a로 바꿀 수 없습니다. wav로 저장해 주세요." }
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, reader.sampleRate, reader.channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32 * 1024)
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var track = -1
            var finished = false
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoder.start()
                val info = MediaCodec.BufferInfo()
                var inputEnded = false
                var written = 0L
                val stall = StallGuard()
                while (!finished) {
                    check(progress)
                    stall.check()
                    if (!inputEnded) {
                        val index = encoder.dequeueInputBuffer(WAIT_US)
                        if (index >= 0) {
                            stall.moved()
                            val buffer = requireNotNull(encoder.getInputBuffer(index)).order(ByteOrder.nativeOrder())
                            buffer.clear()
                            // Whole frames only, or left and right would swap.
                            val samples = ShortArray(buffer.remaining() / 2 / reader.channels * reader.channels)
                            val count = reader.read(samples)
                            val time = written * 1_000_000L / reader.sampleRate
                            if (count <= 0) {
                                encoder.queueInputBuffer(index, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded = true
                            } else {
                                buffer.asShortBuffer().put(samples, 0, count)
                                encoder.queueInputBuffer(index, 0, count * 2, time, 0)
                                written += count / reader.channels
                                progress.onProgress((written.toFloat() / reader.frames.coerceAtLeast(1)).coerceIn(0f, 1f))
                            }
                        }
                    }
                    when (val index = encoder.dequeueOutputBuffer(info, WAIT_US)) {
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            track = muxer.addTrack(encoder.outputFormat)
                            muxer.start()
                        }
                        else -> if (index >= 0) {
                            stall.moved()
                            val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (info.size > 0 && !isConfig && track >= 0) muxer.writeSampleData(track, requireNotNull(encoder.getOutputBuffer(index)), info)
                            encoder.releaseOutputBuffer(index, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) finished = true
                        }
                    }
                }
            } finally {
                runCatching { encoder.stop() }
                encoder.release()
                // stop() fails when nothing was written; the file is useless then.
                val closed = runCatching { if (track >= 0) muxer.stop() }.isSuccess
                muxer.release()
                if (!finished || !closed || track < 0) output.delete()
            }
            check(output.length() > 0) { "소리 파일을 만들지 못했습니다." }
        }
    }

    private fun check(progress: Progress) {
        if (!progress.isActive()) throw java.util.concurrent.CancellationException("멈췄습니다.")
    }

    private fun samples(buffer: ByteBuffer, isFloat: Boolean): ShortArray = if (isFloat) {
        val floats = buffer.asFloatBuffer()
        ShortArray(floats.remaining()) { (floats.get() * 32767f).coerceIn(-32768f, 32767f).toInt().toShort() }
    } else {
        ShortArray(buffer.remaining() / 2).also { buffer.asShortBuffer().get(it) }
    }

    /** Front left and right plus the centre, where speech usually is. */
    private fun toStereo(samples: ShortArray, channels: Int): ShortArray {
        val frames = samples.size / channels
        return ShortArray(frames * 2) { i ->
            val at = i / 2 * channels
            val centre = samples[at + 2] * 0.7f
            (samples[at + i % 2] * 0.7f + centre * 0.7f).coerceIn(-32768f, 32767f).toInt().toShort()
        }
    }

    private fun audioTrack(extractor: MediaExtractor): Int? = (0 until extractor.trackCount).firstOrNull {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
    }

    private fun <T> withExtractor(input: File, use: (MediaExtractor) -> T): T {
        val extractor = MediaExtractor()
        try {
            try {
                extractor.setDataSource(input.path)
            } catch (e: java.io.IOException) {
                throw IllegalArgumentException("이 휴대폰이 읽을 수 없는 형식입니다.")
            }
            return use(extractor)
        } finally {
            extractor.release()
        }
    }
}

/** Ends a conversion whose codec neither takes nor gives anything any more; some phones do that with damaged files. */
private class StallGuard {
    private var last = System.nanoTime()

    fun moved() {
        last = System.nanoTime()
    }

    fun check() {
        if (System.nanoTime() - last > 30_000_000_000L) throw java.io.IOException("소리를 변환하다가 멈췄습니다. 파일이 손상되었거나 이 휴대폰이 읽지 못하는 형식입니다.")
    }
}
