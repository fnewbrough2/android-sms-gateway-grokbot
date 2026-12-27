package me.capcom.smsgateway.modules.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RowCursorTest {
    private var now = 0L
    private var position = 0L
    private val cursor = RowCursor({ position = it }) { now }

    @Test
    fun `it moves only past rows that are done`() {
        cursor.done(1)
        cursor.failed(2)
        assertEquals(1, position)

        cursor.done(2)
        assertEquals(2, position)
        assertFalse(cursor.isWaiting)
    }

    @Test
    fun `it waits before a failed row is tried again`() {
        val delay = cursor.failed(1)!!

        now += delay - 1
        assertTrue(cursor.isWaiting)
        now += 1
        assertFalse(cursor.isWaiting)
    }

    @Test
    fun `a row that keeps failing is skipped in the end`() {
        repeat(RowCursor.MAX_ATTEMPTS - 1) { now += cursor.failed(7)!! }
        assertEquals(0, position)

        assertNull(cursor.failed(7))
        assertEquals(7, position)
        assertFalse(cursor.isWaiting)
    }

    @Test
    fun `every row gets all attempts`() {
        repeat(RowCursor.MAX_ATTEMPTS - 1) { cursor.failed(1) }
        cursor.done(1)

        assertEquals(2_000L, cursor.failed(2))
    }
}
