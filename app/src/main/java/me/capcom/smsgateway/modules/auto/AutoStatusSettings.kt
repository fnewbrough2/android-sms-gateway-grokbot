package me.capcom.smsgateway.modules.auto

import me.capcom.smsgateway.modules.settings.KeyValueStorage
import me.capcom.smsgateway.modules.settings.get

class AutoStatusSettings(private val storage: KeyValueStorage) {
    /** On until the user turns it off. */
    var enabled: Boolean
        get() = storage.get<Boolean>(ENABLED) ?: true
        set(value) = storage.set(ENABLED, value)

    companion object {
        const val PREFIX = "android_auto"
        private const val ENABLED = "enabled"

        /** As the settings screen knows it. */
        const val KEY = "$PREFIX.$ENABLED"
    }
}
