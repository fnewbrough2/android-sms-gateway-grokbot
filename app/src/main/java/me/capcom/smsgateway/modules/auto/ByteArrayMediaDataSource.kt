package me.capcom.smsgateway.modules.auto

import android.media.MediaDataSource

/** Plays a clip that is already in memory, so nothing is written to disk. */
internal class ByteArrayMediaDataSource(private val data: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= data.size) return -1
        val start = position.toInt()
        val count = minOf(size, data.size - start)
        data.copyInto(buffer, offset, start, start + count)
        return count
    }

    override fun getSize(): Long = data.size.toLong()

    override fun close() = Unit
}
