package com.dskapp.data.audio

import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TimeStretchTest {
    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun speedKeepsPitchAndExpectedLength() {
        val input = folder.newFile("input.wav")
        val output = folder.newFile("fast.wav")
        writeSine(input, 8000, 1.0, 220.0)

        TimeStretch.speed(input, output, 2.0)

        WavReader(input).use { original ->
            WavReader(output).use { changed ->
                assertEquals(8000, changed.sampleRate)
                assertEquals(1, changed.channels)
                assertEquals(
                    original.frames / 2.0,
                    changed.frames.toDouble(),
                    original.frames * 0.02 + 1.0
                )
            }
        }
        val frequency = upwardZeroCrossingFrequency(readMono(output), 8000)
        assertEquals(220.0, frequency, 220.0 * 0.05)
    }

    @Test
    fun pitchChangesFrequencyWithoutChangingLength() {
        val input = folder.newFile("pitch-input.wav")
        val output = folder.newFile("pitch-output.wav")
        writeSine(input, 16000, 0.8, 220.0)

        TimeStretch.pitch(input, output, 4.0)

        WavReader(input).use { original ->
            WavReader(output).use { changed ->
                assertEquals(original.frames, changed.frames)
            }
        }
        val expected = 220.0 * 2.0.pow(4.0 / 12.0)
        val measured = upwardZeroCrossingFrequency(readMono(output), 16000)
        assertEquals(expected, measured, expected * 0.08)
    }

    @Test
    fun cancelledSpeedDeletesOutput() {
        val input = folder.newFile("cancel-input.wav")
        val output = folder.newFile("cancel-output.wav")
        writeSine(input, 8000, 0.2, 200.0)

        try {
            TimeStretch.speed(
                input,
                output,
                1.5,
                Progress(isActive = { false })
            )
            fail("취소가 호출되어야 합니다.")
        } catch (expected: CancellationException) {
            assertFalse(output.exists())
        }
    }

    @Test
    fun speedRejectsInvalidFactor() {
        val input = folder.newFile("invalid-input.wav")
        val output = folder.newFile("invalid-output.wav")
        writeSine(input, 8000, 0.1, 200.0)

        try {
            TimeStretch.speed(input, output, 4.0)
            fail("허용 범위를 확인해야 합니다.")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }

    private fun writeSine(file: File, sampleRate: Int, seconds: Double, frequency: Double) {
        val frames = (sampleRate * seconds).roundToInt()
        val samples = ShortArray(frames) { i ->
            (0.65 * sin(2.0 * PI * frequency * i / sampleRate) * 32767.0)
                .roundToInt()
                .toShort()
        }
        WavWriter(file, sampleRate, 1).use { it.write(samples, samples.size) }
    }

    private fun readMono(file: File): ShortArray {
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

    private fun upwardZeroCrossingFrequency(samples: ShortArray, sampleRate: Int): Double {
        if (samples.size < 2) return 0.0
        var crossings = 0
        for (i in 1 until samples.size) {
            if (samples[i - 1] < 0 && samples[i] >= 0) crossings++
        }
        return crossings * sampleRate.toDouble() / samples.size
    }
}
