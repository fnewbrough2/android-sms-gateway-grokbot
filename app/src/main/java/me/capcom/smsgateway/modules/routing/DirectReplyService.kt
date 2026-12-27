package me.capcom.smsgateway.modules.routing

import me.capcom.smsgateway.modules.filter.OutboundEchoGuard
import me.capcom.smsgateway.modules.routing.ConversationReplyRegistry.Match

/**
 * Replies into the conversation that is still on screen, or sends an SMS when the caller gives a
 * phone number and the notification reply is gone.
 */
class DirectReplyService(
    private val replies: ConversationReplyRegistry,
    private val echoGuard: OutboundEchoGuard,
    private val threads: MmsThreadLinks? = null,
    private val sendSms: (phone: String, text: String) -> Unit,
) {
    data class Result(
        val httpStatus: Int,
        val status: String,
        val via: String?,
        val message: String,
        val conversationKey: String?,
    )

    fun reply(
        text: String?,
        conversationKey: String?,
        conversationTitle: String?,
        phoneNumber: String?,
    ): Result {
        val body = text?.trim().orEmpty()
        if (body.isEmpty()) return invalid("Enter the text to send")
        if (body.length > MAX_TEXT) return invalid("The text is longer than $MAX_TEXT characters")

        val key = conversationKey?.trim()?.ifEmpty { null }
        val title = conversationTitle?.trim()?.ifEmpty { null }
        val phone = phoneNumber?.trim()?.ifEmpty { null }
        if (key == null && title == null && phone == null) {
            return invalid("Provide a conversationKey, a conversationTitle, or a phoneNumber")
        }

        val match = replies.find(threads?.find(key)?.key ?: key, title)
        if (match is Match.Ambiguous) {
            return Result(
                httpStatus = 409,
                status = STATUS_AMBIGUOUS,
                via = null,
                message = "Several open conversations have this title. Use the conversationKey.",
                conversationKey = null,
            )
        }

        val handle = (match as? Match.Found)?.handle
        if (handle != null && handle.send(body)) {
            echoGuard.recordReply(handle.conversationKey, handle.conversationTitle, body)
            return Result(
                httpStatus = 200,
                status = STATUS_SENT,
                via = VIA_REMOTE_INPUT,
                message = "Sent into the open conversation.",
                conversationKey = key ?: handle.conversationKey,
            )
        }

        // It was used up or dismissed, and would fail again.
        handle?.let(replies::remove)

        if (phone != null && PhoneNumbers.isDialable(phone)) {
            return try {
                sendSms(phone, body)
                Result(
                    httpStatus = 200,
                    status = STATUS_SENT,
                    via = VIA_SMS,
                    message = if (handle == null) {
                        "No open conversation reply was cached, so the text was sent as an SMS."
                    } else {
                        "The conversation reply had expired, so the text was sent as an SMS."
                    },
                    conversationKey = key,
                )
            } catch (_: Exception) {
                Result(
                    httpStatus = 500,
                    status = STATUS_FAILED,
                    via = null,
                    message = "The SMS could not be queued.",
                    conversationKey = key,
                )
            }
        }

        val expired = handle != null || key != null || title != null
        return Result(
            httpStatus = 410,
            status = STATUS_EXPIRED,
            via = null,
            message = if (expired) {
                "The reply handle for this conversation has expired or the notification was dismissed."
            } else {
                "That number cannot be used as a direct reply."
            },
            conversationKey = key,
        )
    }

    private fun invalid(message: String) = Result(
        httpStatus = 400,
        status = STATUS_INVALID,
        via = null,
        message = message,
        conversationKey = null,
    )

    companion object {
        const val STATUS_SENT = "sent"
        const val STATUS_EXPIRED = "expired"
        const val STATUS_AMBIGUOUS = "ambiguous"
        const val STATUS_INVALID = "invalid"
        const val STATUS_FAILED = "failed"
        const val VIA_REMOTE_INPUT = "remote_input"
        const val VIA_SMS = "sms"
        const val MAX_TEXT = 4000
    }
}
