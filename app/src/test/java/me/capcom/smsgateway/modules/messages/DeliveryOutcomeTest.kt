package me.capcom.smsgateway.modules.messages

import me.capcom.smsgateway.domain.ProcessingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeliveryOutcomeTest {
    @Test
    fun `a report with no PDU is delivered`() {
        val outcome = deliveryOutcome(
            pdu = null,
            format = null,
            rawStatus = null,
            serviceCenterAddress = null,
            isStatusReport = true,
        )
        val resolved = outcome as DeliveryOutcome.Resolved
        assertEquals(ProcessingState.Delivered, resolved.state)
        assertNull(resolved.error)
    }

    @Test
    fun `a parsed message that is not a status report leaves the state unchanged`() {
        assertEquals(
            DeliveryOutcome.Unparsable,
            deliveryOutcome(pdu, "3gpp", 0, SC, isStatusReport = false),
        )
    }

    @Test
    fun `a PDU that cannot be parsed leaves the state unchanged`() {
        assertEquals(
            DeliveryOutcome.Unparsable,
            deliveryOutcome(byteArrayOf(1, 2), "3gpp", null, null, isStatusReport = true),
        )
    }

    @Test
    fun `3gpp success, temporary failure and permanent failure`() {
        assertEquals(ProcessingState.Delivered, resolved(0).state)
        assertNull(resolved(0).error)
        assertEquals("Delivery result from SC +15555550100: 5", resolved(5).error)

        assertEquals(
            DeliveryOutcome.RetryLater,
            deliveryOutcome(pdu, "3gpp", 0b0100000, SC, isStatusReport = true),
        )
        assertEquals(ProcessingState.Failed, resolved(0b1000000).state)
    }

    @Test
    fun `3gpp2 uses the status class in the high bits`() {
        val delivered = deliveryOutcome(pdu, "3gpp2", 0, SC, isStatusReport = true) as DeliveryOutcome.Resolved
        assertEquals(ProcessingState.Delivered, delivered.state)

        val retry = deliveryOutcome(pdu, "3gpp2", 1 shl 24, SC, isStatusReport = true)
        assertEquals(DeliveryOutcome.RetryLater, retry)

        val failed = deliveryOutcome(
            pdu, "3gpp2", (2 shl 24) or (7 shl 16), SC, isStatusReport = true,
        ) as DeliveryOutcome.Resolved
        assertEquals(ProcessingState.Failed, failed.state)
        assertEquals("Delivery result from SC +15555550100: 7", failed.error)
    }

    private fun resolved(status: Int) =
        deliveryOutcome(pdu, "3gpp", status, SC, isStatusReport = true) as DeliveryOutcome.Resolved

    private companion object {
        val pdu = byteArrayOf(0)
        const val SC = "+15555550100"
    }
}
