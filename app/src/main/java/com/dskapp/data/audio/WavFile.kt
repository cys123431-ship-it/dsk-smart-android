package com.dskapp.data.audio

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class WavReader(file: File) : Closeable {
    private val source = RandomAccessFile(file, "r")
    private val dataOffset: Long
    private var currentFrame = 0L
    private var closed = false

    val sampleRate: Int
    val channels: Int
    val frames: Long
    val seconds: Double

    init {
        if (source.length() < 12L || source.readTag() != "RIFF") {
            throw IOException("wav 파일 형식이 아닙니다.")
        }
        source.readIntLe()
        if (source.readTag() != "WAVE") {
            throw IOException("wav 파일 형식이 아닙니다.")
        }

        var formatFound = false
        var formatChannels = 0
        var formatRate = 0
        var foundDataOffset = -1L
        var foundDataSize = 0L
        val fileLength = source.length()

        while (source.filePointer + 8L <= fileLength) {
            val tag = source.readTag()
            val size = source.readIntLe()
            val payload = source.filePointer
            if (size > fileLength - payload) {
                throw IOException("wav 파일이 끝까지 저장되지 않았습니다.")
            }

            if (tag == "fmt " && !formatFound) {
                if (size < 16L) {
                    throw IOException("wav 형식 정보가 올바르지 않습니다.")
                }
                val audioFormat = source.readShortLe()
                formatChannels = source.readShortLe()
                formatRate = source.readRateLe()
                source.readIntLe()
                source.readShortLe()
                val bits = source.readShortLe()
                if (audioFormat != 1 || formatChannels <= 0 || formatRate <= 0 || bits != 16) {
                    throw IOException("16비트 PCM wav 파일만 지원합니다.")
                }
                formatFound = true
            } else if (tag == "data" && foundDataOffset < 0L) {
                foundDataOffset = payload
                foundDataSize = size
            }

            source.seek(payload + size + (size and 1L))
        }

        if (!formatFound || foundDataOffset < 0L) {
            throw IOException("wav 파일에서 소리 데이터를 찾지 못했습니다.")
        }

        sampleRate = formatRate
        channels = formatChannels
        val blockAlign = channels * 2
        frames = foundDataSize / blockAlign
        seconds = frames.toDouble() / sampleRate
        dataOffset = foundDataOffset
        source.seek(dataOffset)
    }

    fun seek(frame: Long) {
        check(!closed) { "파일이 이미 닫혔습니다." }
        require(frame in 0..frames) { "이동할 위치가 녹음 범위를 벗어났습니다." }
        source.seek(dataOffset + frame * channels * 2L)
        currentFrame = frame
    }

    fun read(buffer: ShortArray): Int {
        check(!closed) { "파일이 이미 닫혔습니다." }
        require(buffer.isNotEmpty() && buffer.size % channels == 0) {
            "읽기 배열 크기는 채널 수의 배수여야 합니다."
        }
        if (currentFrame >= frames) return -1

        val sampleCount = minOf(
            buffer.size.toLong(),
            (frames - currentFrame) * channels
        ).toInt()
        val byteCount = sampleCount * 2
        val bytes = ByteArray(byteCount)
        var received = 0
        while (received < byteCount) {
            val count = source.read(bytes, received, byteCount - received)
            if (count < 0) break
            received += count
        }

        val samples = received / 2
        for (i in 0 until samples) {
            val low = bytes[i * 2].toInt() and 0xff
            val high = bytes[i * 2 + 1].toInt()
            buffer[i] = ((high shl 8) or low).toShort()
        }
        currentFrame += samples / channels
        return if (samples == 0) -1 else samples
    }

    override fun close() {
        if (!closed) {
            closed = true
            source.close()
        }
    }

    private fun RandomAccessFile.readTag(): String {
        val bytes = ByteArray(4)
        readFully(bytes)
        return String(bytes, Charsets.US_ASCII)
    }

    // Not named readUnsignedShort: RandomAccessFile has a big-endian member of that name, and it would win.
    private fun RandomAccessFile.readShortLe(): Int {
        val low = readUnsignedByte()
        val high = readUnsignedByte()
        return low or (high shl 8)
    }

    private fun RandomAccessFile.readRateLe(): Int {
        return readIntLe().toInt()
    }

    private fun RandomAccessFile.readIntLe(): Long {
        val b0 = readUnsignedByte().toLong()
        val b1 = readUnsignedByte().toLong()
        val b2 = readUnsignedByte().toLong()
        val b3 = readUnsignedByte().toLong()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }
}

class WavWriter(file: File, val sampleRate: Int, val channels: Int) : Closeable {
    private val destination = RandomAccessFile(file, "rw")
    private var dataBytes = 0L
    private var closed = false

    var frames: Long = 0L
        private set

    init {
        require(sampleRate > 0) { "표본 추출 빈도는 0보다 커야 합니다." }
        require(channels > 0) { "채널 수는 0보다 커야 합니다." }
        destination.setLength(0L)
        destination.write(ByteArray(44))
    }

    fun write(buffer: ShortArray, count: Int) {
        check(!closed) { "파일이 이미 닫혔습니다." }
        require(count >= 0 && count <= buffer.size && count % channels == 0) {
            "저장할 표본 수가 올바르지 않습니다."
        }
        val newSize = dataBytes + count * 2L
        if (newSize > MAX_WAV_DATA_BYTES) {
            throw IllegalStateException("녹음이 너무 길어 wav 파일의 4GB 제한을 넘습니다.")
        }

        val bytes = ByteArray(count * 2)
        for (i in 0 until count) {
            val value = buffer[i].toInt()
            bytes[i * 2] = (value and 0xff).toByte()
            bytes[i * 2 + 1] = ((value ushr 8) and 0xff).toByte()
        }
        destination.write(bytes)
        dataBytes = newSize
        frames += count / channels
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            destination.seek(0L)
            destination.write("RIFF".toByteArray(Charsets.US_ASCII))
            destination.writeIntLe(36L + dataBytes)
            destination.write("WAVE".toByteArray(Charsets.US_ASCII))
            destination.write("fmt ".toByteArray(Charsets.US_ASCII))
            destination.writeIntLe(16L)
            destination.writeShortLe(1)
            destination.writeShortLe(channels)
            destination.writeIntLe(sampleRate.toLong())
            destination.writeIntLe(sampleRate.toLong() * channels * 2L)
            destination.writeShortLe(channels * 2)
            destination.writeShortLe(16)
            destination.write("data".toByteArray(Charsets.US_ASCII))
            destination.writeIntLe(dataBytes)
            destination.setLength(44L + dataBytes)
        } finally {
            destination.close()
        }
    }

    private fun RandomAccessFile.writeShortLe(value: Int) {
        writeByte(value and 0xff)
        writeByte((value ushr 8) and 0xff)
    }

    private fun RandomAccessFile.writeIntLe(value: Long) {
        writeByte((value and 0xff).toInt())
        writeByte(((value ushr 8) and 0xff).toInt())
        writeByte(((value ushr 16) and 0xff).toInt())
        writeByte(((value ushr 24) and 0xff).toInt())
    }

    private companion object {
        const val MAX_WAV_DATA_BYTES = 0xFFFFFFDBL
    }
}
