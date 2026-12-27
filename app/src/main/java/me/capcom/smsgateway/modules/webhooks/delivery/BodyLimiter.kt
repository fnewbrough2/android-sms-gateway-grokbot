package me.capcom.smsgateway.modules.webhooks.delivery

import me.capcom.smsgateway.modules.webhooks.payload.MmsDownloadedPayload
import me.capcom.smsgateway.modules.webhooks.payload.SmsEventPayload

object BodyLimiter {
    /**
     * Receivers reject requests over their size limit as a whole, which would lose the text of an
     * MMS because of its photo. Attachment data is dropped, biggest first, until the body fits.
     * The attachment entries stay, so the receiver can still see what was sent. Of a text message
     * the earlier messages are dropped, oldest first.
     */
    fun fit(payload: Any, maxBytes: Int, toJson: (Any) -> String): String {
        val json = toJson(payload)
        var excess = utf8Size(json) - maxBytes
        if (excess <= 0) return json
        if (payload is SmsEventPayload.SmsReceived && payload.recent != null) {
            return fit(payload.withoutOldestRecent(), maxBytes, toJson)
        }
        if (payload !is MmsDownloadedPayload) return json

        val kept = payload.attachments.toMutableList()
        val bySize = kept.indices
            .filter { !kept[it].data.isNullOrEmpty() }
            .sortedByDescending { kept[it].data!!.length }

        for (index in bySize) {
            if (excess <= 0) break
            val attachment = kept[index]
            kept[index] = MmsDownloadedPayload.Attachment(
                partId = attachment.partId,
                contentType = attachment.contentType,
                name = attachment.name,
                size = attachment.size,
                data = null,
                dataOmitted = true,
            )
            // `"dataOmitted":true` replaces `"data":"…"`, which is less than 16 bytes shorter.
            excess -= attachment.data!!.length - 16
        }

        return toJson(payload.withAttachments(kept))
    }

    internal fun utf8Size(value: String): Int = value.toByteArray(Charsets.UTF_8).size
}
