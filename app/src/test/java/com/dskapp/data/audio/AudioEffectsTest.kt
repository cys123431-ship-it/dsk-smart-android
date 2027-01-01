package com.dskapp.data.audio

import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AudioEffectsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun keepAndRemoveHaveExpectedLengths() {
        val input = signal("edit.wav", 8000, 3.0) { 0.2 * sin(2.0 * PI * 120.0 * it) }
        val kept = File(folder.root, "kept.wav")
        AudioEffects.keep(
            input,
            kept,
            listOf(TimeRange(1.0, 1.5), TimeRange(0.0, 0.5), TimeRange(0.0, 0.5))
        )
        assertLength(kept, 1.5, 0.02)

        val removed = File(folder.root, "removed.wav")
        AudioEffects.remove(
            input,
            removed,
            listOf(TimeRange(0.5, 1.0), TimeRange(0.8, 1.4))
        )
        assertLength(removed, 2.1, 0.02)
    }

    @Test
    fun splitReturnsAllPieces() {
        val input = signal("split.wav", 8000, 1.1) { 0.1 }
        val results = AudioEffects.split(input, listOf(0.3, 0.7), { index -> File(folder.root, "piece-$index.wav") })
        assertEquals(3, results.size)
        assertLength(results[0], 0.3, 0.02)
        assertLength(results[1], 0.4, 0.02)
        assertLength(results[2], 0.4, 0.02)
    }

    @Test
    fun mergeRaisesRateAndChannels() {
        val first = signal("merge-a.wav", 8000, 0.4) {
            0.2 * sin(2.0 * PI * 100.0 * it)
        }
        val second = signal("merge-b.wav", 16000, 0.3, channels = 2) {
            0.2 * sin(2.0 * PI * 100.0 * it)
        }
        val output = File(folder.root, "merged.wav")
        AudioEffects.merge(listOf(first, second), output, gapSeconds = 0.1)
        val data = readAll(output)
        assertEquals(16000, data.sampleRate)
        assertEquals(2, data.channels)
        assertLength(output, 0.8, 0.02)
        // Both parts keep their pitch, with silence between them.
        assertEquals(100.0, frequency(mono(data.samples.copyOfRange(0, 6400 * 2), 2), 16000), 3.0)
        assertEquals(0.0, rms(data.samples.copyOfRange(6420 * 2, 7980 * 2)), 0.001)
        assertEquals(100.0, frequency(mono(data.samples.copyOfRange(8000 * 2, data.samples.size), 2), 16000), 4.0)
    }

    @Test
    fun gainUsesSoftLimiter() {
        val input = signal("gain.wav", 8000, 1.0) {
            0.1 * sin(2.0 * PI * 100.0 * it)
        }
        val louder = File(folder.root, "louder.wav")
        AudioEffects.gain(input, louder, 6.0)
        assertEquals(rms(readAll(input).samples) * 1.995, rms(readAll(louder).samples), 0.002)

        val loudInput = signal("limit.wav", 8000, 0.2) { 0.4 * sin(2.0 * PI * 90.0 * it) }
        val limited = File(folder.root, "limited.wav")
        AudioEffects.gain(loudInput, limited, 20.0)
        assertTrue(peak(readAll(limited).samples) <= 1.0)
    }

    @Test
    fun normalizeAndLevelAdjustRms() {
        val input = signal("normalize.wav", 8000, 1.5) {
            1000.0 / 32768.0 * sin(2.0 * PI * 100.0 * it)
        }
        val normalized = File(folder.root, "normalized.wav")
        AudioEffects.normalize(input, normalized)
        val normalizedRms = rms(readAll(normalized).samples)
        assertEquals(10.0.pow(-16.0 / 20.0), normalizedRms, 0.003)

        val levelled = File(folder.root, "levelled.wav")
        AudioEffects.level(input, levelled, targetDb = -18.0, maxGainDb = 18.0)
        val levelledSamples = readAll(levelled).samples
        val tail = levelledSamples.copyOfRange(levelledSamples.size / 2, levelledSamples.size)
        assertTrue(rms(tail) > rms(readAll(input).samples) * 4.0)
    }

    @Test
    fun silenceAnalysisAndRemovalFindQuietPart() {
        val input = signal("silence.wav", 8000, 2.0) { time ->
            if (time in 0.5..1.5) 0.0 else 0.2 * sin(2.0 * PI * 100.0 * time)
        }
        val stats = AudioEffects.analyse(input, minSilence = 0.7)
        // Half of the time is silent, which halves the power.
        assertEquals(0.2 / sqrt(2.0), stats.rms * sqrt(2.0), 0.01)
        assertTrue(stats.silentRanges.any { abs(it.start - 0.5) < 0.05 && abs(it.end - 1.5) < 0.05 })

        val shortened = File(folder.root, "shortened.wav")
        AudioEffects.removeSilence(input, shortened, minSilence = 0.7, keepSeconds = 0.25)
        val length = readAll(shortened).samples.size / 8000.0
        assertTrue(length in 1.4..1.6)
    }

    @Test
    fun waveformFadeAndMonoPreserveSignal() {
        val input = signal("shape.wav", 16000, 0.5, channels = 2) {
            0.2 * sin(2.0 * PI * 200.0 * it)
        }
        val points = AudioEffects.waveform(input, 20)
        assertEquals(20, points.size)
        assertTrue(points.all { it in 0.19f..0.21f })

        val constant = signal("fade.wav", 8000, 0.2) { 0.2 }
        val faded = File(folder.root, "faded.wav")
        AudioEffects.fade(constant, faded, 0.05, 0.05)
        val fadedSamples = readAll(faded).samples
        assertEquals(0, fadedSamples.first().toInt())
        assertEquals(0, fadedSamples.last().toInt())
        assertTrue(abs(fadedSamples[fadedSamples.size / 2].toInt()) > 5000)

        val monoFile = File(folder.root, "mono.wav")
        AudioEffects.toMono(input, monoFile, sampleRate = 8000)
        val mono = readAll(monoFile)
        assertEquals(1, mono.channels)
        assertEquals(8000, mono.sampleRate)
        assertLength(monoFile, 0.5, 0.02)
        assertEquals(200.0, frequency(mono.samples, 8000), 4.0)
    }

    @Test
    fun mixMatchesVoiceLengthAndLoopsMusic() {
        val voice = signal("voice.wav", 8000, 0.55) {
            0.15 * sin(2.0 * PI * 120.0 * it)
        }
        val music = signal("music.wav", 16000, 0.1, channels = 2) {
            0.1 * sin(2.0 * PI * 60.0 * it)
        }
        val output = File(folder.root, "mixed.wav")
        AudioEffects.mix(voice, music, output, musicDb = -60.0, loopMusic = true)
        assertLength(output, 0.55, 0.02)
        assertEquals(120.0, frequency(readAll(output).samples, 8000), 4.0)
    }

    @Test
    fun cutPointsNeverCreateLongPiece() {
        val cuts = AudioEffects.cutPoints(
            37.0,
            listOf(TimeRange(8.8, 9.5), TimeRange(18.8, 19.4), TimeRange(28.5, 29.0)),
            10.0
        )
        val boundaries = listOf(0.0) + cuts + listOf(37.0)
        for (index in 1 until boundaries.size) {
            assertTrue(boundaries[index] > boundaries[index - 1])
            assertTrue(boundaries[index] - boundaries[index - 1] <= 10.0)
        }
        assertTrue(cuts.all { it > 8.0 })
    }

    @Test
    fun cancellationDeletesPartialOutput() {
        val input = signal("cancel.wav", 8000, 0.2) { 0.1 }
        val output = File(folder.root, "cancelled.wav")
        try {
            AudioEffects.gain(input, output, 3.0, Progress(isActive = { false }))
            fail("취소는 예외로 전달되어야 합니다.")
        } catch (_: CancellationException) {
        }
        assertFalse(output.exists())
    }

    @Test
    fun inputAndOutputMustDiffer() {
        val input = signal("same.wav", 8000, 0.1) { 0.1 }
        try {
            AudioEffects.fade(input, input, 0.01, 0.01)
            fail("같은 파일은 허용하면 안 됩니다.")
        } catch (_: IllegalArgumentException) {
        }
        assertTrue(input.exists())
    }

    private fun signal(
        name: String,
        sampleRate: Int,
        seconds: Double,
        channels: Int = 1,
        value: (Double) -> Double
    ): File {
        val file = folder.newFile(name)
        WavWriter(file, sampleRate, channels).use { writer ->
            val buffer = ShortArray(256 * channels)
            var frame = 0
            val total = (seconds * sampleRate).roundToInt()
            while (frame < total) {
                val count = minOf(256, total - frame)
                for (index in 0 until count) {
                    val sample = (value((frame + index).toDouble() / sampleRate) * 32767.0)
                        .roundToInt().coerceIn(-32768, 32767).toShort()
                    for (channel in 0 until channels) {
                        buffer[index * channels + channel] = sample
                    }
                }
                writer.write(buffer, count * channels)
                frame += count
            }
        }
        return file
    }

    private fun readAll(file: File): AudioData {
        WavReader(file).use { reader ->
            val result = ShortArray((reader.frames * reader.channels).toInt())
            val buffer = ShortArray(1024 * reader.channels)
            var offset = 0
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                buffer.copyInto(result, offset, 0, count)
                offset += count
            }
            return AudioData(reader.sampleRate, reader.channels, result)
        }
    }

    private fun assertLength(file: File, seconds: Double, tolerance: Double) {
        WavReader(file).use {
            assertEquals(seconds, it.frames.toDouble() / it.sampleRate, seconds * tolerance + 0.001)
        }
    }

    private fun rms(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        for (sample in samples) {
            val value = sample / 32768.0
            sum += value * value
        }
        return sqrt(sum / samples.size)
    }

    private fun peak(samples: ShortArray): Double {
        return samples.maxOfOrNull { abs(it.toInt()) / 32768.0 } ?: 0.0
    }

    private fun frequency(samples: ShortArray, sampleRate: Int): Double {
        if (samples.size < 2) return 0.0
        var crossings = 0
        for (index in 1 until samples.size) {
            if (samples[index - 1] < 0 && samples[index] >= 0) crossings++
        }
        return crossings.toDouble() * sampleRate / samples.size
    }

    private fun mono(samples: ShortArray, channels: Int): ShortArray {
        return ShortArray(samples.size / channels) { frame ->
            var sum = 0
            for (channel in 0 until channels) sum += samples[frame * channels + channel]
            (sum / channels).toShort()
        }
    }

    private data class AudioData(val sampleRate: Int, val channels: Int, val samples: ShortArray)
}
