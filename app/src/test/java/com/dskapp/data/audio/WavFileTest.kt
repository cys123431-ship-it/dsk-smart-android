package com.dskapp.data.audio

import java.io.File
import java.io.FileInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WavFileTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun roundTripSeekAndHeader() {
        val file = folder.newFile("roundtrip.wav")
        val samples = ShortArray(8000) { index ->
            if (index % 2 == 0) (index - 4000).toShort() else (4000 - index).toShort()
        }

        WavWriter(file, 8000, 2).use { writer ->
            writer.write(samples, 3000)
            writer.write(samples, 0)
            writer.write(samples.copyOfRange(3000, samples.size), samples.size - 3000)
            assertEquals(4000L, writer.frames)
        }

        val header = ByteArray(44)
        FileInputStream(file).use { it.read(header) }
        assertEquals(String(header.copyOfRange(0, 4), Charsets.US_ASCII), "RIFF")
        assertEquals(String(header.copyOfRange(8, 12), Charsets.US_ASCII), "WAVE")
        assertEquals(36L + samples.size * 2L, littleEndianInt(header, 4))
        assertEquals(samples.size * 2L, littleEndianInt(header, 40))

        WavReader(file).use { reader ->
            assertEquals(8000, reader.sampleRate)
            assertEquals(2, reader.channels)
            assertEquals(4000L, reader.frames)
            assertEquals(0.5, reader.seconds, 0.000001)

            val first = ShortArray(2000)
            assertEquals(2000, reader.read(first))
            assertTrue(first.contentEquals(samples.copyOfRange(0, 2000)))

            reader.seek(2000L)
            val remaining = ShortArray(4000)
            assertEquals(4000, reader.read(remaining))
            assertTrue(remaining.contentEquals(samples.copyOfRange(4000, 8000)))
            assertEquals(-1, reader.read(remaining))
            reader.seek(0L)
            assertEquals(2000, reader.read(first))
        }
    }

    @Test
    fun emptyFileHasValidLength() {
        val file = folder.newFile("empty.wav")
        WavWriter(file, 16000, 1).close()
        WavReader(file).use {
            assertEquals(0L, it.frames)
            assertEquals(0.0, it.seconds, 0.0)
            assertEquals(-1, it.read(ShortArray(128)))
        }
        assertEquals(44L, file.length())
    }

    @Test
    fun invalidSampleCountIsRejected() {
        val file = File(folder.root, "invalid.wav")
        try {
            WavWriter(file, 8000, 2).use {
                it.write(ShortArray(3), 3)
            }
            org.junit.Assert.fail("짝수 채널에 맞지 않는 표본 수를 허용하면 안 됩니다.")
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun littleEndianInt(bytes: ByteArray, offset: Int): Long {
        return (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)
    }
}
