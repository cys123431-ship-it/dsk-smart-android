package com.dskapp.data.audio

import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val SPECTRAL_SIZE = 2048
private const val SPECTRAL_HOP = 512
private const val SPECTRAL_BINS = SPECTRAL_SIZE / 2 + 1

/** Noise goes up and down around its average; this much above it still counts as noise. */
private const val OVER_SUBTRACTION = 4.0

object SpectralTools {
    fun reduceNoise(
        input: File,
        output: File,
        strength: Double = 0.7,
        progress: Progress = Progress()
    ) {
        requireDifferentForSpectral(input, output)
        require(strength.isFinite() && strength in 0.0..1.0) {
            "잡음 줄이기 세기는 0에서 1 사이여야 합니다."
        }

        try {
            val noise = buildNoiseProfile(input, progress)
            val floor = 0.05 + (1.0 - strength) * 0.15
            val wanted = DoubleArray(SPECTRAL_BINS)
            // How much of each frequency passes, per channel; follows the sound from frame to frame.
            var gains = emptyArray<DoubleArray>()

            spectralProcess(
                input = input,
                output = output,
                progress = progress,
                progressFrom = 0.45f,
                progressTo = 1f,
                outputChannels = 0,
                load = { samples, real, window, channels ->
                    for (i in 0 until SPECTRAL_SIZE) {
                        for (channel in 0 until channels) {
                            real[channel][i] = samples[i * channels + channel] / 32768.0 * window[i]
                        }
                    }
                },
                transform = { real, imaginary ->
                    if (gains.size != real.size) gains = Array(real.size) { DoubleArray(SPECTRAL_BINS) { 1.0 } }
                    for (channel in real.indices) {
                        val re = real[channel]
                        val im = imaginary[channel]
                        for (bin in 0 until SPECTRAL_BINS) {
                            val power = re[bin] * re[bin] + im[bin] * im[bin]
                            val noisePower = OVER_SUBTRACTION * noise[bin] * noise[bin]
                            wanted[bin] = if (power <= noisePower) 0.0 else sqrt(1.0 - noisePower / power)
                        }
                        val gain = gains[channel]
                        for (bin in 0 until SPECTRAL_BINS) {
                            // Single frequencies that flicker on and off would be heard as chirping.
                            val from = maxOf(0, bin - 1)
                            val to = minOf(SPECTRAL_BINS - 1, bin + 1)
                            var around = 0.0
                            for (near in from..to) around += wanted[near]
                            around /= to - from + 1
                            // Far above the noise this is surely sound: its quiet neighbours must not pull it down.
                            if (wanted[bin] > 0.9) around = wanted[bin]
                            // Opens quickly so that the start of a word is kept, closes slowly.
                            gain[bin] += (around - gain[bin]) * if (around > gain[bin]) 0.8 else 0.4
                            val kept = 1.0 - strength * (1.0 - maxOf(floor, gain[bin]))
                            re[bin] *= kept
                            im[bin] *= kept
                        }
                    }
                    for (bin in 0 until SPECTRAL_BINS) mirrorSpectrum(real, imaginary, bin)
                }
            )
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        }
    }

    enum class Part { VOCALS, MUSIC }

    fun separate(input: File, output: File, part: Part, progress: Progress = Progress()) {
        requireDifferentForSpectral(input, output)
        try {
            val rate = WavReader(input).use { reader ->
                require(reader.channels == 2) { "좌우가 다른 스테레오 파일만 나눌 수 있습니다." }
                ensureStereoDifference(reader, progress)
                reader.sampleRate
            }

            spectralProcess(
                input = input,
                output = output,
                progress = progress,
                progressFrom = 0f,
                progressTo = 1f,
                outputChannels = 2,
                load = { samples, real, window, _ ->
                    for (i in 0 until SPECTRAL_SIZE) {
                        val left = samples[i * 2].toInt()
                        val right = samples[i * 2 + 1].toInt()
                        real[0][i] = (left + right) * 0.5 / 32768.0 * window[i]
                        real[1][i] = (left - right) * 0.5 / 32768.0 * window[i]
                    }
                },
                transform = { real, imaginary ->
                    for (bin in 0 until SPECTRAL_BINS) {
                        val bass = bin * rate.toDouble() / SPECTRAL_SIZE < 120.0
                        val middleReal = real[0][bin]
                        val middleImaginary = imaginary[0][bin]
                        val sideReal = real[1][bin]
                        val sideImaginary = imaginary[1][bin]

                        val firstReal: Double
                        val firstImaginary: Double
                        val secondReal: Double
                        val secondImaginary: Double
                        when (part) {
                            Part.VOCALS -> {
                                val keep = if (bass) 0.0 else 1.0
                                firstReal = middleReal * keep
                                firstImaginary = middleImaginary * keep
                                secondReal = firstReal
                                secondImaginary = firstImaginary
                            }
                            Part.MUSIC -> {
                                val centreReal = if (bass) middleReal else 0.0
                                val centreImaginary = if (bass) middleImaginary else 0.0
                                firstReal = centreReal + sideReal
                                firstImaginary = centreImaginary + sideImaginary
                                secondReal = centreReal - sideReal
                                secondImaginary = centreImaginary - sideImaginary
                            }
                        }
                        real[0][bin] = firstReal
                        imaginary[0][bin] = firstImaginary
                        real[1][bin] = secondReal
                        imaginary[1][bin] = secondImaginary
                        mirrorSpectrum(real, imaginary, bin)
                    }
                }
            )
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        }
    }

    /** The average spectrum of the quietest tenth of the recording, where only the noise is heard. */
    private fun buildNoiseProfile(input: File, progress: Progress): DoubleArray {
        val total = WavReader(input).use { it.frames }
        // Frames that reach over the ends are partly empty, and digital silence has no noise to learn.
        fun counts(start: Long, samples: ShortArray): Boolean =
            (total < SPECTRAL_SIZE || (start >= 0 && start + SPECTRAL_SIZE <= total)) && samples.any { it.toInt() != 0 }
        val histogramSize = 480
        val histogram = IntArray(histogramSize)
        var frameCount = 0L

        forEachSpectralFrame(input, progress, 0f, 0.25f) { start, samples ->
            if (counts(start, samples)) {
                histogram[decibelBin(frameDecibels(samples), histogramSize)]++
                frameCount++
            }
        }
        if (frameCount == 0L) return DoubleArray(SPECTRAL_BINS)

        val wanted = ((frameCount + 9L) / 10L).coerceAtLeast(1L)
        var cumulative = 0L
        var thresholdBin = histogramSize - 1
        for (bin in 0 until histogramSize) {
            cumulative += histogram[bin]
            if (cumulative >= wanted) {
                thresholdBin = bin
                break
            }
        }
        val threshold = -120.0 + (thresholdBin + 1) * 120.0 / histogramSize
        val profile = DoubleArray(SPECTRAL_BINS)
        val window = spectralWindow()
        val fft = IterativeFft()
        val real = DoubleArray(SPECTRAL_SIZE)
        val imaginary = DoubleArray(SPECTRAL_SIZE)
        var selected = 0L

        forEachSpectralFrame(input, progress, 0.25f, 0.45f) { start, samples ->
            if (counts(start, samples) && frameDecibels(samples) <= threshold + 1.0e-9) {
                val channels = samples.size / SPECTRAL_SIZE
                for (i in 0 until SPECTRAL_SIZE) {
                    var mixed = 0.0
                    for (channel in 0 until channels) {
                        mixed += samples[i * channels + channel].toDouble()
                    }
                    real[i] = mixed / channels / 32768.0 * window[i]
                }
                imaginary.fill(0.0)
                fft.forward(real, imaginary)
                for (bin in 0 until SPECTRAL_BINS) {
                    profile[bin] += sqrt(
                        real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
                    )
                }
                selected++
            }
        }
        if (selected > 0) {
            for (bin in profile.indices) profile[bin] /= selected
        }
        return profile
    }

    private fun spectralProcess(
        input: File,
        output: File,
        progress: Progress,
        progressFrom: Float,
        progressTo: Float,
        outputChannels: Int,
        load: (ShortArray, Array<DoubleArray>, DoubleArray, Int) -> Unit,
        transform: (Array<DoubleArray>, Array<DoubleArray>) -> Unit
    ) {
        try {
            WavReader(input).use { reader ->
                val inputChannels = reader.channels
                val resultChannels = if (outputChannels == 0) inputChannels else outputChannels
                val window = spectralWindow()
                val fft = IterativeFft()
                val real = Array(resultChannels) { DoubleArray(SPECTRAL_SIZE) }
                val imaginary = Array(resultChannels) { DoubleArray(SPECTRAL_SIZE) }
                val accumulator = Array(resultChannels) { DoubleArray(SPECTRAL_SIZE) }
                val weights = DoubleArray(SPECTRAL_SIZE)
                val totalFrames = reader.frames
                var emitted = 0L

                WavWriter(output, reader.sampleRate, resultChannels).use { writer ->
                    progress.onProgress(progressFrom)
                    checkSpectralActive(progress)
                    var frameStart = (-SPECTRAL_SIZE + SPECTRAL_HOP).toLong()

                    // Leading frames give the first samples a non-zero window weight.
                    while (frameStart < totalFrames) {
                        checkSpectralActive(progress)
                        val samples = readSpectralFrame(reader, frameStart)
                        for (channel in 0 until resultChannels) {
                            imaginary[channel].fill(0.0)
                        }
                        load(samples, real, window, inputChannels)
                        for (channel in 0 until resultChannels) {
                            fft.forward(real[channel], imaginary[channel])
                        }
                        transform(real, imaginary)
                        for (channel in 0 until resultChannels) {
                            fft.inverse(real[channel], imaginary[channel])
                        }

                        for (i in 0 until SPECTRAL_SIZE) {
                            for (channel in 0 until resultChannels) {
                                accumulator[channel][i] += real[channel][i] * window[i]
                            }
                            weights[i] += window[i] * window[i]
                        }

                        val output = ShortArray(SPECTRAL_HOP * resultChannels)
                        var outputCount = 0
                        for (i in 0 until SPECTRAL_HOP) {
                            val position = frameStart + i
                            if (position in 0 until totalFrames) {
                                for (channel in 0 until resultChannels) {
                                    val value = if (weights[i] > 1.0e-12) {
                                        accumulator[channel][i] / weights[i]
                                    } else {
                                        0.0
                                    }
                                    output[outputCount++] = value.toSpectralShort()
                                }
                                emitted++
                            }
                        }
                        if (outputCount > 0) writer.write(output, outputCount)

                        val remaining = SPECTRAL_SIZE - SPECTRAL_HOP
                        for (channel in 0 until resultChannels) {
                            System.arraycopy(
                                accumulator[channel],
                                SPECTRAL_HOP,
                                accumulator[channel],
                                0,
                                remaining
                            )
                            accumulator[channel].fill(0.0, remaining, SPECTRAL_SIZE)
                        }
                        System.arraycopy(weights, SPECTRAL_HOP, weights, 0, remaining)
                        weights.fill(0.0, remaining, SPECTRAL_SIZE)

                        val fraction = if (totalFrames == 0L) 1.0 else emitted.toDouble() / totalFrames
                        progress.onProgress(
                            (progressFrom + (progressTo - progressFrom) * fraction.toFloat())
                                .coerceIn(progressFrom, progressTo)
                        )
                        frameStart += SPECTRAL_HOP
                    }
                }
            }
            progress.onProgress(progressTo)
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        }
    }

    private fun forEachSpectralFrame(
        input: File,
        progress: Progress,
        progressFrom: Float,
        progressTo: Float,
        block: (Long, ShortArray) -> Unit
    ) {
        WavReader(input).use { reader ->
            val total = if (reader.frames == 0L) {
                1.0
            } else {
                ((reader.frames - 1) / SPECTRAL_HOP + 4).toDouble()
            }
            var completed = 0.0
            var start = (-SPECTRAL_SIZE + SPECTRAL_HOP).toLong()
            while (start < reader.frames) {
                checkSpectralActive(progress)
                block(start, readSpectralFrame(reader, start))
                completed++
                progress.onProgress(
                    (progressFrom + (progressTo - progressFrom) * (completed / total).toFloat())
                        .coerceIn(progressFrom, progressTo)
                )
                start += SPECTRAL_HOP
            }
            checkSpectralActive(progress)
        }
        progress.onProgress(progressTo)
    }

    private fun readSpectralFrame(reader: WavReader, start: Long): ShortArray {
        val channels = reader.channels
        val result = ShortArray(SPECTRAL_SIZE * channels)
        val leading = if (start < 0) {
            (-start).toInt().coerceIn(0, SPECTRAL_SIZE)
        } else {
            0
        }
        var position = leading * channels
        if (position >= result.size || start >= reader.frames) return result

        reader.seek(start.coerceAtLeast(0L))
        while (position < result.size) {
            val piece = ShortArray(minOf(result.size - position, 8192 * channels))
            val count = reader.read(piece)
            if (count <= 0) break
            System.arraycopy(piece, 0, result, position, count)
            position += count
        }
        return result
    }

    private fun ensureStereoDifference(reader: WavReader, progress: Progress) {
        val samples = ShortArray(8192 * 2)
        var middleEnergy = 0.0
        var sideEnergy = 0.0
        while (true) {
            checkSpectralActive(progress)
            val count = reader.read(samples)
            if (count < 0) break
            val usable = count - count % 2
            for (i in 0 until usable step 2) {
                val left = samples[i].toDouble()
                val right = samples[i + 1].toDouble()
                val middle = (left + right) * 0.5
                val side = (left - right) * 0.5
                middleEnergy += middle * middle
                sideEnergy += side * side
            }
        }
        require(sideEnergy > middleEnergy * 0.0001 && sideEnergy > 1.0) {
            "좌우 차이가 거의 없어 소리를 나눌 수 없습니다."
        }
    }

    private fun frameDecibels(samples: ShortArray): Double {
        var energy = 0.0
        for (sample in samples) {
            val value = sample / 32768.0
            energy += value * value
        }
        val rms = sqrt(energy / samples.size.coerceAtLeast(1))
        return if (rms > 0.0) (20.0 * log10(rms)).coerceAtLeast(-120.0) else -120.0
    }

    private fun decibelBin(decibels: Double, bins: Int): Int =
        (((decibels + 120.0) / 120.0) * bins).toInt().coerceIn(0, bins - 1)

    private fun spectralWindow(): DoubleArray = DoubleArray(SPECTRAL_SIZE) { i ->
        val value = sin(PI * i / SPECTRAL_SIZE)
        value * value
    }

    private fun mirrorSpectrum(
        real: Array<DoubleArray>,
        imaginary: Array<DoubleArray>,
        bin: Int
    ) {
        if (bin == 0 || bin == SPECTRAL_SIZE / 2) return
        val reflected = SPECTRAL_SIZE - bin
        for (channel in real.indices) {
            real[channel][reflected] = real[channel][bin]
            imaginary[channel][reflected] = -imaginary[channel][bin]
        }
    }

    private fun Double.toSpectralShort(): Short =
        (this * 32768.0).roundToInt().coerceIn(-32768, 32767).toShort()

    private fun requireDifferentForSpectral(input: File, output: File) {
        require(input.canonicalFile != output.canonicalFile) {
            "입력 파일과 출력 파일은 달라야 합니다."
        }
    }

    private fun checkSpectralActive(progress: Progress) {
        if (!progress.isActive()) {
            throw CancellationException("작업을 취소했습니다.")
        }
    }
}

private class IterativeFft {
    private val cosines = DoubleArray(SPECTRAL_SIZE / 2) {
        cos(2.0 * PI * it / SPECTRAL_SIZE)
    }
    private val sines = DoubleArray(SPECTRAL_SIZE / 2) {
        sin(2.0 * PI * it / SPECTRAL_SIZE)
    }

    fun forward(real: DoubleArray, imaginary: DoubleArray) {
        transform(real, imaginary, false)
    }

    fun inverse(real: DoubleArray, imaginary: DoubleArray) {
        transform(real, imaginary, true)
        for (i in real.indices) {
            real[i] /= SPECTRAL_SIZE
            imaginary[i] /= SPECTRAL_SIZE
        }
    }

    private fun transform(real: DoubleArray, imaginary: DoubleArray, inverse: Boolean) {
        var reversed = 0
        for (i in 1 until SPECTRAL_SIZE) {
            var bit = SPECTRAL_SIZE / 2
            while (reversed and bit != 0) {
                reversed = reversed xor bit
                bit = bit shr 1
            }
            reversed = reversed or bit
            if (i < reversed) {
                val realValue = real[i]
                real[i] = real[reversed]
                real[reversed] = realValue
                val imaginaryValue = imaginary[i]
                imaginary[i] = imaginary[reversed]
                imaginary[reversed] = imaginaryValue
            }
        }

        var length = 2
        while (length <= SPECTRAL_SIZE) {
            val half = length / 2
            val tableStep = SPECTRAL_SIZE / length
            var start = 0
            while (start < SPECTRAL_SIZE) {
                for (offset in 0 until half) {
                    val table = offset * tableStep
                    val cosine = cosines[table]
                    val sine = if (inverse) sines[table] else -sines[table]
                    val even = start + offset
                    val odd = even + half
                    val oddReal = real[odd] * cosine - imaginary[odd] * sine
                    val oddImaginary = real[odd] * sine + imaginary[odd] * cosine
                    real[odd] = real[even] - oddReal
                    imaginary[odd] = imaginary[even] - oddImaginary
                    real[even] += oddReal
                    imaginary[even] += oddImaginary
                }
                start += length
            }
            length = length shl 1
        }
    }
}
