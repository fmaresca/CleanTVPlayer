package com.frank.cleantvplayer.subtitles

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object OpenSubtitlesHasher {
    private const val HASH_CHUNK_SIZE = 65536

    fun computeMovieHash(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val size = file.length()
        if (size < HASH_CHUNK_SIZE) return null

        return try {
            val chunkSize = minOf(size, HASH_CHUNK_SIZE.toLong()).toInt()
            var hash = size
            RandomAccessFile(file, "r").use { raf ->
                val headBuffer = ByteArray(chunkSize)
                raf.seek(0L)
                raf.readFully(headBuffer)
                hash += sumLittleEndian64(headBuffer)

                val tailStart = (size - chunkSize).coerceAtLeast(0L)
                val tailBuffer = ByteArray(chunkSize)
                raf.seek(tailStart)
                raf.readFully(tailBuffer)
                hash += sumLittleEndian64(tailBuffer)
            }
            String.format("%016x", hash)
        } catch (_: Exception) {
            null
        }
    }

    private fun sumLittleEndian64(bytes: ByteArray): Long {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0L
        val count = bytes.size / 8
        for (i in 0 until count) {
            sum += buf.getLong(i * 8)
        }
        return sum
    }
}
