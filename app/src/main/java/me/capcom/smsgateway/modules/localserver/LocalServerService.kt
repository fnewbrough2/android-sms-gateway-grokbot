package me.capcom.smsgateway.modules.localserver

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.providers.LocalIPProvider
import me.capcom.smsgateway.providers.PublicIPProvider

class LocalServerService(
    private val settings: LocalServerSettings,
) {

    private fun getDeviceId(context: Context): String {
        val firstInstallTime = context.packageManager.getPackageInfo(
            context.packageName,
            0
        ).firstInstallTime
        val deviceName = "${Build.MANUFACTURER}/${Build.PRODUCT}"

        val modelHash = deviceName.hashCode().toULong()
            .toString(16).padStart(MODEL_HASH_LENGTH, '0').take(MODEL_HASH_LENGTH)
        val installHash = firstInstallTime.toULong()
            .toString(16).padStart(INSTALL_HASH_LENGTH, '0').take(INSTALL_HASH_LENGTH)

        return modelHash + installHash
    }

    fun start(context: Context) {
        if (!settings.enabled) return
        settings.deviceId = settings.deviceId ?: getDeviceId(context)

        WebService.start()
    }

    /** Asks a server for the public address, so it can take a while. */
    suspend fun getAddresses(context: Context): Addresses = withContext(Dispatchers.IO) {
        Addresses(LocalIPProvider(context).getIP(), PublicIPProvider().getIP())
    }

    data class Addresses(val local: String?, val public: String?)

    fun stop(context: Context) {
        WebService.stop()
    }

    fun isActiveLiveData(context: Context) = WebService.STATUS

    companion object {
        const val DEVICE_ID_LENGTH = 21

        private const val MODEL_HASH_LENGTH = 5
        private const val INSTALL_HASH_LENGTH = DEVICE_ID_LENGTH - MODEL_HASH_LENGTH
    }
}