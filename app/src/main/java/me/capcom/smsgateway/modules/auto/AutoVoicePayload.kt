package me.capcom.smsgateway.modules.auto

/** What a spoken reply sends as the `auto:voice` payload. The transcript is not written to logs. */
data class AutoVoicePayload(
    val conversationId: String,
    val botId: String,
    val botName: String,
    val transcript: String,
    val source: String = SOURCE,
    val sentAt: String,
) {
    companion object {
        const val SOURCE = "android_auto_notification"
    }
}
