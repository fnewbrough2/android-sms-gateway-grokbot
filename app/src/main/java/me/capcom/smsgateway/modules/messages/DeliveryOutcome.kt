package me.capcom.smsgateway.modules.messages

import me.capcom.smsgateway.domain.ProcessingState

/**
 * Outcome of interpreting an Android delivery-report intent.
 * [Resolved] carries the terminal recipient state; [RetryLater] and
 * [Unparsable] leave the recipient state unchanged.
 */
internal sealed interface DeliveryOutcome {
    data class Resolved(val state: ProcessingState, val error: String?) : DeliveryOutcome

    /** Service centre will make more delivery attempts. */
    data object RetryLater : DeliveryOutcome

    /** A PDU was supplied but could not be decoded. */
    data object Unparsable : DeliveryOutcome
}

/**
 * Maps a delivery-report intent to a recipient outcome.
 *
 * A missing PDU means the system replayed a bare RESULT_OK after the provider
 * row reached a complete status. There is nothing to parse, and the delivery
 * is confirmed. A present PDU that is not a status report, or that has no
 * decoded status, leaves the recipient state unchanged.
 */
internal fun deliveryOutcome(
    pdu: ByteArray?,
    format: String?,
    rawStatus: Int?,
    serviceCenterAddress: String?,
    isStatusReport: Boolean = true,
): DeliveryOutcome {
    if (pdu == null) {
        // The log already records why. The error field is what clients print as a failure.
        return DeliveryOutcome.Resolved(ProcessingState.Delivered, null)
    }
    if (rawStatus == null || !isStatusReport) return DeliveryOutcome.Unparsable

    val is3gpp2 = format == "3gpp2"
    val status = if (is3gpp2) rawStatus else rawStatus and 0x7F
    val scAddress = serviceCenterAddress
    return when {
        is3gpp2 -> when (rawStatus ushr 24 and 0x3) {
            0 -> DeliveryOutcome.Resolved(
                ProcessingState.Delivered,
                (rawStatus ushr 16 and 0xFF).takeIf { it > 0 }
                    ?.let { "Delivery result from SC $scAddress: $it" },
            )

            1 -> DeliveryOutcome.RetryLater
            else -> DeliveryOutcome.Resolved(
                ProcessingState.Failed,
                "Delivery result from SC $scAddress: ${rawStatus ushr 16 and 0xFF}",
            )
        }

        status < 0b0100000 -> DeliveryOutcome.Resolved(
            ProcessingState.Delivered,
            status.takeIf { it > 0 }?.let { "Delivery result from SC $scAddress: $it" },
        )

        status < 0b1000000 -> DeliveryOutcome.RetryLater
        else -> DeliveryOutcome.Resolved(
            ProcessingState.Failed,
            "Delivery result from SC $scAddress: $status",
        )
    }
}
