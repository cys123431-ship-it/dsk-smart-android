package com.dskapp.data.audio

import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.math.tanh

data class TimeRange(val start: Double, val end: Double)

class AudioStats(val peak: Double, val rms: Double, val silentRanges: List<TimeRange>)

class Progress(
    val isActive: () -> Boolean = { true },
    val onProgress: (Float) -> Unit = {}
)

object AudioEffects {
    fun keep(
        input: File,
        output: File,
        ranges: List<TimeRange>,
        fadeMs: Int = 5,
        progress: Progress = Progress()
    ) {
        require(fadeMs >= 0) { "페이드 시간은 0 이상이어야 합니다." }
        validateRanges(ranges)
        withOutput(listOf(input), output) {
            WavReader(input).use { reader ->
                val selected = ranges.map {
                    it.toFrames(reader.frames, reader.sampleRate, ceilEnd = true)
                }.filter { it.end > it.start }
                val total = selected.sumOf { it.end - it.start }
                var completed = 0L
                report(progress, 0f)

                WavWriter(output, reader.sampleRate, reader.channels).use { writer ->
                    for (range in selected) {
                        val length = range.end - range.start
                        val fades = minOf(
                            (fadeMs.toDouble() * reader.sampleRate / 1000.0).roundToLong(),
                            length / 2L
                        )
                        copyFrames(reader, writer, range.start, range.end, fades, progress) {
                            completed += it
                            report(progress, ratio(completed, total))
                        }
                    }
                }
            }
            report(progress, 1f)
        }
    }

    fun remove(
        input: File,
        output: File,
        ranges: List<TimeRange>,
        progress: Progress = Progress()
    ) {
        validateRanges(ranges)
        withOutput(listOf(input), output) {
            WavReader(input).use { reader ->
                val removed = mergedFrameRanges(ranges, reader.frames, reader.sampleRate)
                val kept = mutableListOf<FrameRange>()
                var cursor = 0L
                for (range in removed) {
                    if (cursor < range.start) kept.add(FrameRange(cursor, range.start))
                    cursor = maxOf(cursor, range.end)
                }
                if (cursor < reader.frames) kept.add(FrameRange(cursor, reader.frames))

                WavWriter(output, reader.sampleRate, reader.channels).use { writer ->
                    var completed = 0L
                    report(progress, 0f)
                    for (range in kept) {
                        copyFrames(reader, writer, range.start, range.end, 0L, progress) {
                            completed += it
                            report(progress, ratio(completed, reader.frames))
                        }
                    }
                }
            }
            report(progress, 1f)
        }
    }

    fun split(
        input: File,
        at: List<Double>,
        output: (Int) -> File,
        progress: Progress = Progress()
    ): List<File> {
        require(at.all { it.isFinite() && it >= 0.0 }) { "자르는 시간이 올바르지 않습니다." }

        val metadata = audioRead {
            WavReader(input).use { Triple(it.sampleRate, it.channels, it.frames) }
        }
        val sampleRate = metadata.first
        val channels = metadata.second
        val totalFrames = metadata.third
        val cuts = at.map { (it * sampleRate).roundToLong() }
            .filter { it > 0L && it < totalFrames }
            .distinct()
            .sorted()
        val boundaries = listOf(0L) + cuts + listOf(totalFrames)
        val files = cuts.indices.plus(cuts.size).map(output)
        require(files.map { it.canonicalPath }.toSet().size == files.size) {
            "각 조각은 서로 다른 파일로 저장해야 합니다."
        }

        var completed = 0L
        report(progress, 0f)
        val results = mutableListOf<File>()
        for (index in files.indices) try {
            val file = files[index]
            withOutput(listOf(input), file) {
                WavReader(input).use { reader ->
                    WavWriter(file, sampleRate, channels).use { writer ->
                        copyFrames(
                            reader,
                            writer,
                            boundaries[index],
                            boundaries[index + 1],
                            0L,
                            progress
                        ) {
                            completed += it
                            report(progress, ratio(completed, totalFrames))
                        }
                    }
                }
            }
            results.add(file)
        } catch (failure: Throwable) {
            // The caller gets no list, so it could not find the finished pieces either.
            results.forEach { it.delete() }
            throw failure
        }
        report(progress, 1f)
        return results
    }

    fun merge(
        inputs: List<File>,
        output: File,
        gapSeconds: Double = 0.0,
        progress: Progress = Progress()
    ) {
        require(inputs.isNotEmpty()) { "합칠 음원을 하나 이상 선택하세요." }
        require(gapSeconds.isFinite() && gapSeconds >= 0.0) { "간격이 올바르지 않습니다." }

        withOutput(inputs, output) {
            val formats = inputs.map { file ->
                WavReader(file).use { Triple(it.sampleRate, it.channels, it.frames) }
            }
            val sampleRate = formats.maxOf { it.first }
            val channels = formats.maxOf { it.second }
            val gapFrames = (gapSeconds * sampleRate).roundToLong()
            val total = formats.sumOf {
                it.third.toDouble() * sampleRate / it.first
            } + gapFrames.toDouble() * (formats.size - 1).coerceAtLeast(0)
            var completed = 0L

            WavWriter(output, sampleRate, channels).use { writer ->
                val buffer = ShortArray(BLOCK_FRAMES * channels)
                formats.forEachIndexed { index, format ->
                    if (index > 0 && gapFrames > 0L) {
                        var remaining = gapFrames
                        while (remaining > 0L) {
                            checkActive(progress)
                            val count = minOf(remaining, BLOCK_FRAMES.toLong()).toInt()
                            buffer.fill(0, 0, count * channels)
                            writer.write(buffer, count * channels)
                            remaining -= count
                            completed += count
                            report(progress, ratio(completed.toDouble(), total))
                        }
                    }

                    WavReader(inputs[index]).use { reader ->
                        val resampler = ResamplingReader(reader, sampleRate, channels, false, progress)
                        while (true) {
                            val count = resampler.readFrames(buffer)
                            if (count == 0) break
                            writer.write(buffer, count * channels)
                            completed += count
                            report(progress, ratio(completed.toDouble(), total))
                        }
                    }
                }
            }
            report(progress, 1f)
        }
    }

    fun gain(
        input: File,
        output: File,
        decibels: Double,
        progress: Progress = Progress()
    ) {
        require(decibels.isFinite()) { "음량 값이 올바르지 않습니다." }
        changeGain(input, output, decibels, 1.0, decibels > 0.0, 0.0, 1.0, progress)
    }

    fun normalize(
        input: File,
        output: File,
        targetDb: Double = -16.0,
        progress: Progress = Progress()
    ) {
        require(targetDb.isFinite()) { "목표 음량이 올바르지 않습니다." }
        requireDistinct(listOf(input), output)
        val meanSquare = audioRead {
            val first = scanGated(input, 1.0e-6, subProgress(progress, 0.0, 0.25))
            if (first == 0.0) {
                report(progress, 0.5f)
                0.0
            } else {
                scanGated(input, maxOf(1.0e-6, first * 0.1), subProgress(progress, 0.25, 0.5))
            }
        }
        val loudness = if (meanSquare > 0.0) 10.0 * log10(meanSquare) else Double.NEGATIVE_INFINITY
        val decibels = if (loudness.isFinite()) targetDb - loudness else 0.0
        val ceiling = 10.0.pow(-1.0 / 20.0)
        changeGain(input, output, decibels, ceiling, true, 0.5, 1.0, progress)
    }

    fun level(
        input: File,
        output: File,
        targetDb: Double = -18.0,
        maxGainDb: Double = 18.0,
        progress: Progress = Progress()
    ) {
        require(targetDb.isFinite() && maxGainDb.isFinite() && maxGainDb >= 0.0) {
            "자동 음량 설정이 올바르지 않습니다."
        }

        withOutput(listOf(input), output) {
            WavReader(input).use { reader ->
                WavWriter(output, reader.sampleRate, reader.channels).use { writer ->
                    val blockFrames = maxOf(1, (reader.sampleRate * 0.05).roundToInt())
                    val buffer = ShortArray(blockFrames * reader.channels)
                    var previousGain = 1.0
                    var smoothedGain = 1.0
                    val smoothing = 1.0 - kotlin.math.exp(-0.05)
                    var completed = 0L
                    report(progress, 0f)

                    while (true) {
                        checkActive(progress)
                        val count = reader.read(buffer)
                        if (count < 0) break
                        val framesInBlock = count / reader.channels
                        var squareSum = 0.0
                        for (i in 0 until count) {
                            val value = buffer[i].toDouble() / FULL_SCALE
                            squareSum += value * value
                        }
                        val rms = sqrt(squareSum / count)
                        val rmsDb = if (rms > 0.0) 20.0 * log10(rms) else Double.NEGATIVE_INFINITY

                        if (rmsDb >= -50.0) {
                            val wantedDb = (targetDb - rmsDb).coerceIn(-60.0, maxGainDb)
                            val wantedGain = 10.0.pow(wantedDb / 20.0)
                            smoothedGain += smoothing * (wantedGain - smoothedGain)
                        }

                        for (frame in 0 until framesInBlock) {
                            val blend = (frame + 1).toDouble() / framesInBlock
                            val currentGain = previousGain + (smoothedGain - previousGain) * blend
                            for (channel in 0 until reader.channels) {
                                val index = frame * reader.channels + channel
                                val value = buffer[index].toDouble() / FULL_SCALE * currentGain
                                buffer[index] = toSample(softLimit(value, 1.0))
                            }
                        }
                        writer.write(buffer, count)
                        previousGain = smoothedGain
                        completed += framesInBlock
                        report(progress, ratio(completed, reader.frames))
                    }
                }
            }
            report(progress, 1f)
        }
    }

    fun analyse(
        input: File,
        silenceDb: Double = -40.0,
        minSilence: Double = 0.7,
        progress: Progress = Progress()
    ): AudioStats {
        require(silenceDb.isFinite() && minSilence.isFinite() && minSilence >= 0.0) {
            "무음 분석 설정이 올바르지 않습니다."
        }

        return audioRead {
            WavReader(input).use { reader ->
                val blockFrames = maxOf(1, (reader.sampleRate * 0.02).roundToInt())
                val buffer = ShortArray(blockFrames * reader.channels)
                val silences = mutableListOf<TimeRange>()
                var silenceStart = -1.0
                var processedFrames = 0L
                var squareSum = 0.0
                var sampleTotal = 0L
                var peak = 0.0
                report(progress, 0f)

                while (true) {
                    checkActive(progress)
                    val count = reader.read(buffer)
                    if (count < 0) break
                    var blockSquares = 0.0
                    for (i in 0 until count) {
                        val value = abs(buffer[i].toInt()) / FULL_SCALE
                        peak = maxOf(peak, value)
                        squareSum += value * value
                        blockSquares += value * value
                    }
                    sampleTotal += count
                    val blockRms = sqrt(blockSquares / count)
                    val blockDb = if (blockRms > 0.0) 20.0 * log10(blockRms) else Double.NEGATIVE_INFINITY
                    val blockStart = processedFrames.toDouble() / reader.sampleRate
                    processedFrames += count / reader.channels

                    if (blockDb <= silenceDb) {
                        if (silenceStart < 0.0) silenceStart = blockStart
                    } else if (silenceStart >= 0.0) {
                        silences.add(TimeRange(silenceStart, blockStart))
                        silenceStart = -1.0
                    }
                    report(progress, ratio(processedFrames, reader.frames))
                }
                if (silenceStart >= 0.0) {
                    silences.add(TimeRange(silenceStart, reader.seconds))
                }

                val rms = if (sampleTotal == 0L) 0.0 else sqrt(squareSum / sampleTotal)
                AudioStats(
                    peak.coerceIn(0.0, 1.0),
                    rms,
                    silences.filter { it.end - it.start >= minSilence }
                )
            }
        }.also { report(progress, 1f) }
    }

    fun removeSilence(
        input: File,
        output: File,
        silenceDb: Double = -40.0,
        minSilence: Double = 0.7,
        keepSeconds: Double = 0.25,
        progress: Progress = Progress()
    ) {
        require(keepSeconds.isFinite() && keepSeconds >= 0.0) { "남길 무음 시간이 올바르지 않습니다." }
        requireDistinct(listOf(input), output)
        val stats = analyse(input, silenceDb, minSilence, subProgress(progress, 0.0, 0.5))
        val removals = stats.silentRanges.mapNotNull {
            val start = it.start + keepSeconds
            val end = it.end - keepSeconds
            if (end > start) TimeRange(start, end) else null
        }
        remove(input, output, removals, subProgress(progress, 0.5, 1.0))
    }

    fun waveform(input: File, points: Int, progress: Progress = Progress()): FloatArray {
        require(points > 0) { "파형 점의 수는 0보다 커야 합니다." }

        return audioRead {
            WavReader(input).use { reader ->
                val result = FloatArray(points)
                val buffer = ShortArray(BLOCK_FRAMES * reader.channels)
                var frame = 0L
                report(progress, 0f)

                for (point in 0 until points) {
                    val end = ((point + 1).toDouble() * reader.frames / points).toLong()
                    var peak = 0.0
                    while (frame < end) {
                        checkActive(progress)
                        val wanted = minOf(BLOCK_FRAMES.toLong(), end - frame).toInt()
                        val target = if (wanted == BLOCK_FRAMES) buffer else ShortArray(wanted * reader.channels)
                        val count = reader.read(target)
                        if (count < 0) break
                        for (i in 0 until count) {
                            peak = maxOf(peak, abs(target[i].toInt()) / FULL_SCALE)
                        }
                        frame += count / reader.channels
                        report(progress, ratio(frame, reader.frames))
                    }
                    result[point] = peak.coerceIn(0.0, 1.0).toFloat()
                }
                result
            }
        }.also { report(progress, 1f) }
    }

    fun fade(
        input: File,
        output: File,
        inSeconds: Double,
        outSeconds: Double,
        progress: Progress = Progress()
    ) {
        require(inSeconds.isFinite() && outSeconds.isFinite() && inSeconds >= 0.0 && outSeconds >= 0.0) {
            "페이드 시간이 올바르지 않습니다."
        }

        withOutput(listOf(input), output) {
            WavReader(input).use { reader ->
                WavWriter(output, reader.sampleRate, reader.channels).use { writer ->
                    val buffer = ShortArray(BLOCK_FRAMES * reader.channels)
                    val fadeIn = (inSeconds * reader.sampleRate).roundToLong().coerceIn(0L, reader.frames)
                    val fadeOut = (outSeconds * reader.sampleRate).roundToLong().coerceIn(0L, reader.frames)
                    var processed = 0L
                    report(progress, 0f)

                    while (true) {
                        checkActive(progress)
                        val count = reader.read(buffer)
                        if (count < 0) break
                        val framesInBuffer = count / reader.channels
                        for (frame in 0 until framesInBuffer) {
                            val absolute = processed + frame
                            var multiplier = 1.0
                            if (fadeIn > 0L && absolute < fadeIn) {
                                multiplier = minOf(multiplier, absolute.toDouble() / fadeIn)
                            }
                            if (fadeOut > 0L && absolute >= reader.frames - fadeOut) {
                                multiplier = minOf(
                                    multiplier,
                                    (reader.frames - 1L - absolute).toDouble() / fadeOut
                                )
                            }
                            for (channel in 0 until reader.channels) {
                                val index = frame * reader.channels + channel
                                buffer[index] = (buffer[index] * multiplier).roundToInt()
                                    .coerceIn(-32768, 32767).toShort()
                            }
                        }
                        writer.write(buffer, count)
                        processed += framesInBuffer
                        report(progress, ratio(processed, reader.frames))
                    }
                }
            }
            report(progress, 1f)
        }
    }

    fun mix(
        voice: File,
        music: File,
        output: File,
        musicDb: Double = -18.0,
        loopMusic: Boolean = true,
        progress: Progress = Progress()
    ) {
        require(musicDb.isFinite()) { "배경 음악 음량이 올바르지 않습니다." }

        withOutput(listOf(voice, music), output) {
            WavReader(voice).use { voiceReader ->
                WavReader(music).use { musicReader ->
                    WavWriter(output, voiceReader.sampleRate, voiceReader.channels).use { writer ->
                        val channels = voiceReader.channels
                        val voiceBuffer = ShortArray(BLOCK_FRAMES * channels)
                        val musicBuffer = ShortArray(BLOCK_FRAMES * channels)
                        val result = ShortArray(BLOCK_FRAMES * channels)
                        val musicGain = 10.0.pow(musicDb / 20.0)
                        val resampler = ResamplingReader(
                            musicReader,
                            voiceReader.sampleRate,
                            channels,
                            voiceReader.sampleRate < musicReader.sampleRate,
                            progress
                        )
                        var completed = 0L
                        report(progress, 0f)

                        while (true) {
                            checkActive(progress)
                            val voiceCount = voiceReader.read(voiceBuffer)
                            if (voiceCount < 0) break
                            val wantedFrames = voiceCount / channels
                            musicBuffer.fill(0, 0, voiceCount)
                            var receivedFrames = 0
                            while (receivedFrames < wantedFrames) {
                                val count = resampler.readFrames(
                                    musicBuffer,
                                    receivedFrames,
                                    wantedFrames - receivedFrames
                                )
                                if (count > 0) {
                                    receivedFrames += count
                                } else if (loopMusic && resampler.totalFrames > 0L) {
                                    resampler.reset()
                                } else {
                                    break
                                }
                            }

                            for (i in 0 until voiceCount) {
                                val voiceSample = voiceBuffer[i].toDouble() / FULL_SCALE
                                val musicSample = musicBuffer[i].toDouble() / FULL_SCALE * musicGain
                                result[i] = toSample(softLimit(voiceSample + musicSample, 1.0))
                            }
                            writer.write(result, voiceCount)
                            completed += wantedFrames
                            report(progress, ratio(completed, voiceReader.frames))
                        }
                    }
                }
            }
            report(progress, 1f)
        }
    }

    fun toMono(
        input: File,
        output: File,
        sampleRate: Int = 16000,
        progress: Progress = Progress()
    ) {
        require(sampleRate > 0) { "표본 추출 빈도는 0보다 커야 합니다." }

        withOutput(listOf(input), output) {
            WavReader(input).use { reader ->
                WavWriter(output, sampleRate, 1).use { writer ->
                    val resampler = ResamplingReader(
                        reader,
                        sampleRate,
                        1,
                        sampleRate < reader.sampleRate,
                        progress
                    )
                    val buffer = ShortArray(BLOCK_FRAMES)
                    val total = resampler.totalFrames
                    var completed = 0L
                    report(progress, 0f)
                    while (true) {
                        val count = resampler.readFrames(buffer)
                        if (count == 0) break
                        writer.write(buffer, count)
                        completed += count
                        report(progress, ratio(completed, total))
                    }
                }
            }
            report(progress, 1f)
        }
    }

    fun cutPoints(seconds: Double, silentRanges: List<TimeRange>, maxSeconds: Double): List<Double> {
        require(seconds.isFinite() && seconds >= 0.0 && maxSeconds.isFinite() && maxSeconds > 0.0) {
            "조각 길이가 올바르지 않습니다."
        }
        val result = mutableListOf<Double>()
        if (seconds == 0.0) return result

        var start = 0.0
        while (seconds - start > maxSeconds) {
            val ideal = start + maxSeconds
            val searchStart = ideal - minOf(10.0, maxSeconds * 0.3)
            val cut = silentRanges.mapNotNull { silence ->
                if (!silence.start.isFinite() || !silence.end.isFinite() || silence.end <= silence.start) {
                    return@mapNotNull null
                }
                if (silence.end <= start || silence.end < searchStart || silence.start > ideal) {
                    return@mapNotNull null
                }
                val candidate = if (ideal in silence.start..silence.end) ideal else silence.end
                candidate.takeIf { it > start && it <= ideal }
            }.maxOrNull() ?: ideal
            result.add(cut)
            start = cut
        }
        return result
    }

    private data class FrameRange(val start: Long, val end: Long)

    private const val BLOCK_FRAMES = 4096
    private const val FULL_SCALE = 32768.0

    private fun validateRanges(ranges: List<TimeRange>) {
        require(ranges.all {
            it.start.isFinite() && it.end.isFinite() && it.start >= 0.0 && it.end >= it.start
        }) { "선택한 시간 범위가 올바르지 않습니다." }
    }

    private fun TimeRange.toFrames(total: Long, sampleRate: Int, ceilEnd: Boolean): FrameRange {
        val first = (start * sampleRate).toLong().coerceIn(0L, total)
        val rawEnd = end * sampleRate
        val last = (if (ceilEnd) ceil(rawEnd) else floor(rawEnd)).toLong().coerceIn(0L, total)
        return FrameRange(first, last.coerceAtLeast(first))
    }

    private fun mergedFrameRanges(
        ranges: List<TimeRange>,
        total: Long,
        sampleRate: Int
    ): List<FrameRange> {
        val sorted = ranges.map { it.toFrames(total, sampleRate, ceilEnd = true) }
            .filter { it.end > it.start }
            .sortedBy { it.start }
        val result = mutableListOf<FrameRange>()
        for (range in sorted) {
            val previous = result.lastOrNull()
            if (previous != null && range.start <= previous.end) {
                result[result.lastIndex] = FrameRange(previous.start, maxOf(previous.end, range.end))
            } else {
                result.add(range)
            }
        }
        return result
    }

    private fun copyFrames(
        reader: WavReader,
        writer: WavWriter,
        from: Long,
        to: Long,
        fadeFrames: Long,
        progress: Progress,
        onFrames: (Long) -> Unit
    ) {
        require(to >= from) { "녹음 구간이 올바르지 않습니다." }
        reader.seek(from)
        val buffer = ShortArray(BLOCK_FRAMES * reader.channels)
        val length = to - from
        var copied = 0L

        while (copied < length) {
            checkActive(progress)
            val wanted = minOf(BLOCK_FRAMES.toLong(), length - copied).toInt()
            val target = if (wanted == BLOCK_FRAMES) buffer else ShortArray(wanted * reader.channels)
            val count = reader.read(target)
            if (count < 0) throw IOException("음원 파일을 끝까지 읽지 못했습니다.")
            val framesInBuffer = count / reader.channels

            if (fadeFrames > 0L) {
                for (frame in 0 until framesInBuffer) {
                    val position = copied + frame
                    var multiplier = 1.0
                    if (position < fadeFrames) {
                        multiplier = minOf(multiplier, position.toDouble() / fadeFrames)
                    }
                    if (position >= length - fadeFrames) {
                        multiplier = minOf(multiplier, (length - 1L - position).toDouble() / fadeFrames)
                    }
                    for (channel in 0 until reader.channels) {
                        val index = frame * reader.channels + channel
                        target[index] = (target[index] * multiplier).roundToInt()
                            .coerceIn(-32768, 32767).toShort()
                    }
                }
            }
            writer.write(target, count)
            copied += framesInBuffer
            onFrames(framesInBuffer.toLong())
        }
    }

    private fun changeGain(
        input: File,
        output: File,
        decibels: Double,
        ceiling: Double,
        applyLimiter: Boolean,
        progressStart: Double,
        progressEnd: Double,
        progress: Progress
    ) {
        withOutput(listOf(input), output) {
            WavReader(input).use { reader ->
                WavWriter(output, reader.sampleRate, reader.channels).use { writer ->
                    val buffer = ShortArray(BLOCK_FRAMES * reader.channels)
                    val factor = 10.0.pow(decibels / 20.0)
                    var completed = 0L
                    report(progress, progressStart.toFloat())
                    while (true) {
                        checkActive(progress)
                        val count = reader.read(buffer)
                        if (count < 0) break
                        for (i in 0 until count) {
                            var value = buffer[i].toDouble() / FULL_SCALE * factor
                            if (applyLimiter) value = softLimit(value, ceiling)
                            buffer[i] = toSample(value)
                        }
                        writer.write(buffer, count)
                        completed += count / reader.channels
                        val part = ratio(completed, reader.frames)
                        report(progress, (progressStart + (progressEnd - progressStart) * part).toFloat())
                    }
                }
            }
            report(progress, progressEnd.toFloat())
        }
    }

    private fun scanGated(input: File, gateSquare: Double, progress: Progress): Double {
        WavReader(input).use { reader ->
            val blockFrames = maxOf(1, (reader.sampleRate * 0.1).roundToInt())
            val buffer = ShortArray(blockFrames * reader.channels)
            var acceptedSum = 0.0
            var acceptedBlocks = 0L
            var processed = 0L
            report(progress, 0f)

            while (true) {
                checkActive(progress)
                val count = reader.read(buffer)
                if (count < 0) break
                var sum = 0.0
                for (i in 0 until count) {
                    val value = buffer[i].toDouble() / FULL_SCALE
                    sum += value * value
                }
                val mean = sum / count
                if (mean >= gateSquare) {
                    acceptedSum += mean
                    acceptedBlocks++
                }
                processed += count / reader.channels
                report(progress, ratio(processed, reader.frames))
            }
            report(progress, 1f)
            return if (acceptedBlocks == 0L) 0.0 else acceptedSum / acceptedBlocks
        }
    }

    private fun softLimit(value: Double, ceiling: Double): Double {
        val amount = abs(value)
        val threshold = ceiling * 0.8
        if (amount <= threshold) return value
        val headroom = ceiling - threshold
        val limited = threshold + headroom * tanh((amount - threshold) / headroom)
        return if (value < 0.0) -limited else limited
    }

    private fun toSample(value: Double): Short {
        return (value * FULL_SCALE).roundToInt().coerceIn(-32768, 32767).toShort()
    }

    private fun checkActive(progress: Progress) {
        if (!progress.isActive()) throw CancellationException("작업이 취소되었습니다.")
    }

    private fun report(progress: Progress, fraction: Float) {
        progress.onProgress(fraction.coerceIn(0f, 1f))
    }

    private fun subProgress(progress: Progress, start: Double, end: Double): Progress {
        return Progress(progress.isActive) { value ->
            report(progress, (start + (end - start) * value).toFloat())
        }
    }

    private fun ratio(done: Long, total: Long): Float {
        return if (total <= 0L) 1f else (done.toDouble() / total).toFloat().coerceIn(0f, 1f)
    }

    private fun ratio(done: Double, total: Double): Float {
        return if (total <= 0.0) 1f else (done / total).toFloat().coerceIn(0f, 1f)
    }

    private fun requireDistinct(inputs: List<File>, output: File) {
        val destination = output.canonicalFile
        require(inputs.all { it.canonicalFile != destination }) { "입력 파일과 출력 파일은 달라야 합니다." }
    }

    private fun withOutput(inputs: List<File>, output: File, block: () -> Unit) {
        requireDistinct(inputs, output)
        val parent = output.absoluteFile.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("저장할 폴더를 만들지 못했습니다.")
        }
        try {
            block()
        } catch (cancelled: CancellationException) {
            output.delete()
            throw cancelled
        } catch (failure: Throwable) {
            output.delete()
            if (failure is IOException) {
                throw IOException("음원 파일을 처리하지 못했습니다.", failure)
            }
            throw failure
        }
    }

    private fun <T> audioRead(block: () -> T): T {
        return try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            throw IOException("음원 파일을 읽지 못했습니다.", failure)
        }
    }

    private interface FrameSource {
        fun readFrame(frame: ShortArray): Boolean
        fun reset()
    }

    private class BufferedFrames(private val reader: WavReader, private val progress: Progress) : FrameSource {
        private val buffer = ShortArray(BLOCK_FRAMES * reader.channels)
        private var available = 0
        private var offset = 0

        override fun readFrame(frame: ShortArray): Boolean {
            if (offset >= available) {
                checkActive(progress)
                available = reader.read(buffer)
                offset = 0
                if (available < 0) return false
            }
            buffer.copyInto(frame, 0, offset, offset + reader.channels)
            offset += reader.channels
            return true
        }

        override fun reset() {
            reader.seek(0L)
            available = 0
            offset = 0
        }
    }

    private class MovingAverageSource(
        private val raw: FrameSource,
        private val channels: Int,
        private val frameCount: Long,
        windowSize: Int
    ) : FrameSource {
        private val window = windowSize.coerceAtLeast(1)
        private val half = window / 2
        private val ring = Array(window) { ShortArray(channels) }
        private val sums = LongArray(channels)
        private val last = ShortArray(channels)
        private var produced = 0L
        private var oldest = 0

        init {
            reset()
        }

        override fun readFrame(frame: ShortArray): Boolean {
            if (produced >= frameCount) return false
            for (channel in 0 until channels) {
                frame[channel] = (sums[channel].toDouble() / window).roundToInt()
                    .coerceIn(-32768, 32767).toShort()
            }
            produced++
            if (produced < frameCount) {
                for (channel in 0 until channels) sums[channel] -= ring[oldest][channel]
                if (raw.readFrame(ring[oldest])) {
                    ring[oldest].copyInto(last)
                } else {
                    last.copyInto(ring[oldest])
                }
                for (channel in 0 until channels) sums[channel] += ring[oldest][channel]
                oldest = (oldest + 1) % window
            }
            return true
        }

        override fun reset() {
            raw.reset()
            sums.fill(0L)
            last.fill(0)
            produced = 0L
            oldest = 0
            if (frameCount == 0L) return

            val first = ShortArray(channels)
            if (!raw.readFrame(first)) return
            first.copyInto(last)
            for (index in 0 until window) {
                if (index <= half) {
                    first.copyInto(ring[index])
                } else if (raw.readFrame(ring[index])) {
                    ring[index].copyInto(last)
                } else {
                    last.copyInto(ring[index])
                }
                for (channel in 0 until channels) sums[channel] += ring[index][channel]
            }
        }
    }

    private class ResamplingReader(
        private val reader: WavReader,
        private val targetRate: Int,
        private val targetChannels: Int,
        lowPass: Boolean,
        private val progress: Progress
    ) {
        private val raw = BufferedFrames(reader, progress)
        private val source: FrameSource = if (lowPass) {
            MovingAverageSource(raw, reader.channels, reader.frames, reader.sampleRate / targetRate)
        } else {
            raw
        }
        private val first = ShortArray(reader.channels)
        private val second = ShortArray(reader.channels)
        private var sourceIndex = 0L
        private var hasSecond = false
        private var outputIndex = 0L

        val totalFrames: Long = (reader.frames.toDouble() * targetRate / reader.sampleRate).roundToLong()

        init {
            prime()
        }

        fun reset() {
            outputIndex = 0L
            source.reset()
            prime()
        }

        fun readFrames(output: ShortArray, frameOffset: Int = 0, maxFrames: Int = output.size / targetChannels): Int {
            checkActive(progress)
            val wanted = minOf(maxFrames, output.size / targetChannels - frameOffset, (totalFrames - outputIndex).toInt())
            if (wanted <= 0) return 0

            for (frame in 0 until wanted) {
                val position = outputIndex.toDouble() * reader.sampleRate / targetRate
                val required = floor(position).toLong().coerceIn(0L, (reader.frames - 1L).coerceAtLeast(0L))
                while (sourceIndex < required && hasSecond) {
                    second.copyInto(first)
                    sourceIndex++
                    hasSecond = source.readFrame(second)
                }
                val blend = if (hasSecond && sourceIndex < reader.frames - 1L) {
                    (position - sourceIndex).coerceIn(0.0, 1.0)
                } else {
                    0.0
                }
                writeConvertedFrame(output, (frameOffset + frame) * targetChannels, blend)
                outputIndex++
            }
            return wanted
        }

        private fun prime() {
            sourceIndex = 0L
            first.fill(0)
            second.fill(0)
            if (source.readFrame(first)) {
                hasSecond = source.readFrame(second)
            } else {
                hasSecond = false
            }
        }

        private fun writeConvertedFrame(output: ShortArray, offset: Int, blend: Double) {
            if (targetChannels == 1) {
                var sum = 0.0
                for (channel in 0 until reader.channels) {
                    sum += interpolate(first[channel], second[channel], blend)
                }
                output[offset] = (sum / reader.channels).roundToInt().coerceIn(-32768, 32767).toShort()
                return
            }

            for (channel in 0 until targetChannels) {
                val value = when {
                    reader.channels == 1 -> interpolate(first[0], second[0], blend)
                    channel < reader.channels -> interpolate(first[channel], second[channel], blend)
                    else -> {
                        var sum = 0.0
                        for (sourceChannel in 0 until reader.channels) {
                            sum += interpolate(first[sourceChannel], second[sourceChannel], blend)
                        }
                        sum / reader.channels
                    }
                }
                output[offset + channel] = value.roundToInt().coerceIn(-32768, 32767).toShort()
            }
        }

        private fun interpolate(first: Short, second: Short, blend: Double): Double {
            return first + (second - first) * blend
        }
    }
}
