package com.dskapp.data.audio

import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpectralToolsTest {
    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun untouchedSignalIsUnchangedAtZeroStrength() {
        val input = folder.newFile("identity-input.wav")
        val output = folder.newFile("identity-output.wav")
        val before = ShortArray(8000) {
            (0.4 * sin(2.0 * PI * 250.0 * it / 8000.0) * 32767.0).roundToInt().toShort()
        }
        writeSamples(input, 8000, 1, before)

        SpectralTools.reduceNoise(input, output, strength = 0.0)

        val after = readSamples(output)
        assertEquals(before.size, after.size)
        for (i in before.indices) {
            assertTrue(kotlin.math.abs(before[i].toInt() - after[i].toInt()) <= 2)
        }
    }

    @Test
    fun noiseReductionImprovesSignalToNoiseRatio() {
        val input = folder.newFile("noise-input.wav")
        val output = folder.newFile("noise-output.wav")
        val random = Random(17L)
        // A real recording has pauses; the noise is learned from them.
        val samples = ShortArray(16000) { i ->
            val voice = if (i < 5600) 0.0 else 0.35 * sin(2.0 * PI * 250.0 * i / 8000.0)
            val noise = (random.nextDouble() - 0.5) * 0.24
            ((voice + noise) * 32767.0).roundToInt().toShort()
        }
        writeSamples(input, 8000, 1, samples)
        val spoken = 7200 until 15200
        val beforeRatio = sineSignalToNoise(samples.sliceArray(spoken), 8000, 250.0)

        SpectralTools.reduceNoise(input, output, strength = 0.9)

        val cleaned = readSamples(output)
        val afterRatio = sineSignalToNoise(cleaned.sliceArray(spoken), 8000, 250.0)
        assertTrue("개선 전 $beforeRatio, 개선 후 $afterRatio", afterRatio > beforeRatio + 6.0)
        assertEquals("the voice itself stays", 0.35, sineAmplitude(cleaned.sliceArray(spoken).map { it / 32768.0 }.toDoubleArray(), 8000, 250.0), 0.03)
        val pauseBefore = samples.take(4000).sumOf { (it / 32768.0) * (it / 32768.0) }
        val pauseAfter = cleaned.take(4000).sumOf { (it / 32768.0) * (it / 32768.0) }
        assertTrue("쉬는 곳의 잡음 $pauseBefore → $pauseAfter", pauseAfter < pauseBefore / 10)
    }

    @Test
    fun separationKeepsCentreVocalsAndSendsBassToMusic() {
        val input = folder.newFile("stereo-input.wav")
        val vocals = folder.newFile("vocals.wav")
        val music = folder.newFile("music.wav")
        val samples = ShortArray(8000 * 2)
        for (i in 0 until 8000) {
            val centre = 0.28 * sin(2.0 * PI * 440.0 * i / 8000.0) +
                0.18 * sin(2.0 * PI * 80.0 * i / 8000.0)
            val side = 0.16 * sin(2.0 * PI * 730.0 * i / 8000.0)
            samples[i * 2] = ((centre + side) * 32767.0).roundToInt().toShort()
            samples[i * 2 + 1] = ((centre - side) * 32767.0).roundToInt().toShort()
        }
        writeSamples(input, 8000, 2, samples)

        SpectralTools.separate(input, vocals, SpectralTools.Part.VOCALS)
        SpectralTools.separate(input, music, SpectralTools.Part.MUSIC)

        val voiceCentre = centreChannel(readSamples(vocals))
        val musicSamples = readSamples(music)
        val musicCentre = centreChannel(musicSamples)
        val musicSide = sideChannel(musicSamples)
        assertTrue(sineAmplitude(voiceCentre, 8000, 440.0) > 0.15)
        assertTrue(sineAmplitude(voiceCentre, 8000, 80.0) < 0.05)
        assertTrue(sineAmplitude(musicCentre, 8000, 80.0) > 0.12)
        assertTrue(sineAmplitude(musicCentre, 8000, 440.0) < 0.05)
        assertTrue(sineAmplitude(musicSide, 8000, 730.0) > 0.10)
    }

    @Test
    fun separationRejectsMono() {
        val input = folder.newFile("mono.wav")
        val output = folder.newFile("mono-output.wav")
        writeSamples(input, 8000, 1, ShortArray(8000) { (it % 100).toShort() })

        try {
            SpectralTools.separate(input, output, SpectralTools.Part.VOCALS)
            fail("스테레오인지 확인해야 합니다.")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("스테레오"))
        }
        assertTrue(!output.exists())
    }

    private fun writeSamples(file: File, sampleRate: Int, channels: Int, samples: ShortArray) {
        WavWriter(file, sampleRate, channels).use { it.write(samples, samples.size) }
    }

    private fun readSamples(file: File): ShortArray {
        WavReader(file).use { reader ->
            val samples = ShortArray((reader.frames * reader.channels).toInt())
            var position = 0
            while (position < samples.size) {
                val piece = ShortArray(minOf(4096, samples.size - position))
                val count = reader.read(piece)
                if (count < 0) break
                System.arraycopy(piece, 0, samples, position, count)
                position += count
            }
            return samples.copyOf(position)
        }
    }

    private fun sineSignalToNoise(samples: ShortArray, sampleRate: Int, frequency: Double): Double {
        var cosine = 0.0
        var sine = 0.0
        var total = 0.0
        for (i in samples.indices) {
            val value = samples[i] / 32768.0
            val phase = 2.0 * PI * frequency * i / sampleRate
            cosine += value * cos(phase)
            sine += value * sin(phase)
            total += value * value
        }
        val a = 2.0 * cosine / samples.size
        val b = 2.0 * sine / samples.size
        val signal = (a * a + b * b) / 2.0
        val noise = (total / samples.size - signal).coerceAtLeast(1.0e-12)
        return 10.0 * kotlin.math.log10(signal / noise)
    }

    private fun sineAmplitude(samples: DoubleArray, sampleRate: Int, frequency: Double): Double {
        var cosine = 0.0
        var sine = 0.0
        for (i in samples.indices) {
            val phase = 2.0 * PI * frequency * i / sampleRate
            cosine += samples[i] * cos(phase)
            sine += samples[i] * sin(phase)
        }
        val a = 2.0 * cosine / samples.size
        val b = 2.0 * sine / samples.size
        return sqrt(a * a + b * b)
    }

    private fun centreChannel(samples: ShortArray): DoubleArray = DoubleArray(samples.size / 2) {
        (samples[it * 2] + samples[it * 2 + 1]) / 65536.0
    }

    private fun sideChannel(samples: ShortArray): DoubleArray = DoubleArray(samples.size / 2) {
        (samples[it * 2] - samples[it * 2 + 1]) / 65536.0
    }
}
