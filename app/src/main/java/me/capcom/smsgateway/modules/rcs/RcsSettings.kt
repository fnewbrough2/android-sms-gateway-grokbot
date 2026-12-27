package me.capcom.smsgateway.modules.rcs

import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

class RcsSettings(
    private val storage: KeyValueStorage,
) {
    var enabled: Boolean
        get() = storage.get<Boolean>(ENABLED) ?: false
        set(value) {
            // Notifications that are already on the screen are not new messages.
            if (value && !enabled) ignoreBefore = System.currentTimeMillis()
            storage.set(ENABLED, value)
        }

    /** Older messages are never forwarded. */
    var ignoreBefore: Long
        get() = storage.get<Long>(IGNORE_BEFORE) ?: 0
        set(value) = storage.set(IGNORE_BEFORE, value)

    /** 0 when there was none yet. */
    var lastNotificationAt: Long
        get() = storage.get<Long>(LAST_NOTIFICATION_AT) ?: 0
        set(value) = storage.set(LAST_NOTIFICATION_AT, value)

    /** Hashes of the latest forwarded messages, oldest first. They contain no message text. */
    var processed: List<String>
        get() = storage.get<Array<String>>(PROCESSED)?.toList().orEmpty()
        set(value) = storage.set(PROCESSED, value)

    companion object {
        const val ENABLED = "enabled"
        private const val IGNORE_BEFORE = "ignore_before"
        private const val LAST_NOTIFICATION_AT = "last_notification_at"
        private const val PROCESSED = "processed"
    }
}
