package com.dskapp.data.audio

import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

object TimeStretch {
    fun speed(input: File, output: File, factor: Double, progress: Progress = Progress()) {
        requireDifferentForStretch(input, output)
        require(factor in 0.5..3.0) { "재생 속도는 0.5배에서 3배 사이여야 합니다." }

        try {
            WavReader(input).use { reader ->
                WavWriter(output, reader.sampleRate, reader.channels).use { writer ->
                    val channels = reader.channels
                    val targetFrames = (reader.frames / factor).roundToLong().coerceAtLeast(0L)
                    if (targetFrames == 0L) {
                        progress.onProgress(1f)
                        return
                    }

                    var windowSize = (reader.sampleRate * 0.046).roundToInt().coerceIn(256, 2048)
                    if (windowSize % 2 != 0) windowSize++
                    val hop = (windowSize / 4).coerceAtLeast(1)
                    val overlap = windowSize - hop
                    val searchRadius = (windowSize / 8).coerceAtLeast(4)
                    val window = DoubleArray(windowSize) { i ->
                        0.5 - 0.5 * cos(2.0 * PI * i / windowSize)
                    }

                    val accumulator = Array(channels) { DoubleArray(windowSize) }
                    val weights = DoubleArray(windowSize)
                    val reference = DoubleArray(overlap)
                    var written = 0L
                    progress.onProgress(0f)

                    while (written < targetFrames) {
                        checkStretchActive(progress)
                        val expected = (written * factor).roundToLong()
                        val raw = readPaddedForStretch(
                            reader,
                            expected - searchRadius,
                            windowSize + 2 * searchRadius
                        )

                        for (i in 0 until overlap) {
                            if (weights[i] > 1.0e-12) {
                                var mixed = 0.0
                                for (channel in 0 until channels) {
                                    mixed += accumulator[channel][i] / weights[i]
                                }
                                reference[i] = mixed / channels
                            } else {
                                reference[i] = 0.0
                            }
                        }

                        // One lag is shared by all channels so their phase stays aligned.
                        val lag = bestStretchLag(
                            raw,
                            channels,
                            searchRadius,
                            reference,
                            overlap
                        )
                        val candidate = searchRadius + lag

                        for (i in 0 until windowSize) {
                            val sourceIndex = (candidate + i) * channels
                            for (channel in 0 until channels) {
                                accumulator[channel][i] +=
                                    raw[sourceIndex + channel] / 32768.0 * window[i]
                            }
                            weights[i] += window[i] * window[i]
                        }

                        val emit = minOf(hop.toLong(), targetFrames - written).toInt()
                        val outputSamples = ShortArray(emit * channels)
                        for (i in 0 until emit) {
                            val divisor = weights[i]
                            for (channel in 0 until channels) {
                                val value = if (divisor > 1.0e-12) {
                                    accumulator[channel][i] / divisor
                                } else {
                                    0.0
                                }
                                outputSamples[i * channels + channel] = value.toPcmShort()
                            }
                        }
                        writer.write(outputSamples, outputSamples.size)
                        written += emit

                        for (channel in 0 until channels) {
                            val values = accumulator[channel]
                            System.arraycopy(values, hop, values, 0, overlap)
                            values.fill(0.0, overlap, windowSize)
                        }
                        System.arraycopy(weights, hop, weights, 0, overlap)
                        weights.fill(0.0, overlap, windowSize)
                        progress.onProgress((written.toDouble() / targetFrames).toFloat().coerceIn(0f, 1f))
                    }
                }
            }
            progress.onProgress(1f)
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        }
    }

    fun pitch(input: File, output: File, semitones: Double, progress: Progress = Progress()) {
        requireDifferentForStretch(input, output)
        require(semitones.isFinite() && semitones in -12.0..12.0) {
            "음높이는 -12에서 12 사이여야 합니다."
        }

        val ratio = 2.0.pow(semitones / 12.0)
        var temporary: File? = null
        try {
            val originalFrames = WavReader(input).use { it.frames }
            temporary = File.createTempFile(
                "dsk-pitch-",
                ".wav",
                output.absoluteFile.parentFile
            )
            speed(
                input,
                temporary,
                1.0 / ratio,
                Progress(
                    isActive = progress.isActive,
                    onProgress = { progress.onProgress(it * 0.75f) }
                )
            )
            resampleForStretch(
                temporary,
                output,
                ratio,
                originalFrames,
                Progress(
                    isActive = progress.isActive,
                    onProgress = { progress.onProgress(0.75f + it * 0.25f) }
                )
            )
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        } finally {
            temporary?.delete()
        }
    }

    private fun resampleForStretch(
        input: File,
        output: File,
        ratio: Double,
        targetFrames: Long,
        progress: Progress
    ) {
        WavReader(input).use { reader ->
            WavWriter(output, reader.sampleRate, reader.channels).use { writer ->
                if (targetFrames == 0L) {
                    progress.onProgress(1f)
                    return
                }
                val channels = reader.channels
                val blockFrames = 8192
                var outputPosition = 0L
                progress.onProgress(0f)

                while (outputPosition < targetFrames) {
                    checkStretchActive(progress)
                    val end = minOf(targetFrames, outputPosition + blockFrames)
                    val firstSource = floor(outputPosition * ratio).toLong()
                    val lastSource = floor((end - 1) * ratio).toLong() + 1
                    val sourceFrames = (lastSource - firstSource + 1)
                        .coerceAtLeast(2L)
                        .toInt()
                    val source = readPaddedForStretch(reader, firstSource, sourceFrames)
                    val available = source.size / channels
                    val result = ShortArray((end - outputPosition).toInt() * channels)

                    for (frame in outputPosition until end) {
                        val sourcePosition = frame * ratio
                        val whole = floor(sourcePosition).toLong()
                        val fraction = sourcePosition - whole
                        val left = (whole - firstSource).toInt().coerceIn(0, available - 1)
                        val right = (left + 1).coerceAtMost(available - 1)
                        for (channel in 0 until channels) {
                            val a = source[left * channels + channel].toDouble()
                            val b = source[right * channels + channel].toDouble()
                            val value = (a + (b - a) * fraction) / 32768.0
                            result[((frame - outputPosition).toInt()) * channels + channel] =
                                value.toPcmShort()
                        }
                    }
                    writer.write(result, result.size)
                    outputPosition = end
                    progress.onProgress(
                        (outputPosition.toDouble() / targetFrames).toFloat().coerceIn(0f, 1f)
                    )
                }
            }
        }
        progress.onProgress(1f)
    }

    private fun bestStretchLag(
        samples: ShortArray,
        channels: Int,
        radius: Int,
        reference: DoubleArray,
        overlap: Int
    ): Int {
        val stride = (overlap / 128).coerceAtLeast(1)
        var bestLag = 0
        var bestScore = Double.NEGATIVE_INFINITY

        for (lag in -radius..radius) {
            val start = radius + lag
            var cross = 0.0
            var referenceEnergy = 0.0
            var candidateEnergy = 0.0
            var i = 0
            while (i < overlap) {
                val expected = reference[i]
                var candidate = 0.0
                val index = (start + i) * channels
                for (channel in 0 until channels) {
                    candidate += samples[index + channel].toDouble()
                }
                candidate /= channels
                cross += expected * candidate
                referenceEnergy += expected * expected
                candidateEnergy += candidate * candidate
                i += stride
            }
            val score = if (referenceEnergy < 1.0e-16 || candidateEnergy < 1.0e-12) {
                0.0
            } else {
                cross / sqrt(referenceEnergy * candidateEnergy)
            }
            if (score > bestScore + 1.0e-10 ||
                (abs(score - bestScore) <= 1.0e-10 && abs(lag) < abs(bestLag))
            ) {
                bestScore = score
                bestLag = lag
            }
        }
        return bestLag
    }

    private fun readPaddedForStretch(reader: WavReader, start: Long, frames: Int): ShortArray {
        val channels = reader.channels
        val result = ShortArray(frames * channels)
        if (frames == 0) return result
        val leading = if (start < 0) {
            (-start).toInt().coerceIn(0, frames)
        } else {
            0
        }
        var position = leading * channels
        if (position >= result.size || start >= reader.frames) return result

        reader.seek(start.coerceAtLeast(0L))
        while (position < result.size) {
            val remaining = result.size - position
            val piece = ShortArray(minOf(remaining, 8192 * channels))
            val count = reader.read(piece)
            if (count <= 0) break
            System.arraycopy(piece, 0, result, position, count)
            position += count
        }
        return result
    }

    private fun Double.toPcmShort(): Short =
        (this * 32768.0).roundToInt().coerceIn(-32768, 32767).toShort()

    private fun requireDifferentForStretch(input: File, output: File) {
        require(input.canonicalFile != output.canonicalFile) {
            "입력 파일과 출력 파일은 달라야 합니다."
        }
    }

    private fun checkStretchActive(progress: Progress) {
        if (!progress.isActive()) {
            throw CancellationException("작업을 취소했습니다.")
        }
    }
}
