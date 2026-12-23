package me.capcom.smsgateway.modules.setup

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.modules.rcs.MessagesNotificationListener

/** What the phone has to allow, and the system screens where the user allows it. */
class DeviceSetup(
    private val context: Context,
    private val localServerSettings: LocalServerSettings,
) {
    val smsPermissions: List<String> = listOfNotNull(
        Manifest.permission.RECEIVE_SMS,
        Manifest.permission.READ_SMS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.RECEIVE_MMS,
        Manifest.permission.RECEIVE_WAP_PUSH,
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_PHONE_NUMBERS.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
    )

    val notificationPermissions: List<String> = listOfNotNull(
        Manifest.permission.POST_NOTIFICATIONS.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
    )

    /** Android 17 blocks connections from the local network without it. */
    private val localNetworkPermissions: List<String>
        get() = listOfNotNull(
            Manifest.permission.ACCESS_LOCAL_NETWORK.takeIf {
                localServerSettings.enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN
            },
        )

    /** Everything the enabled features need and don't have. */
    fun missingPermissions(): List<String> =
        (smsPermissions + notificationPermissions + localNetworkPermissions).filterNot(::isGranted)

    fun hasSms(): Boolean = smsPermissions.all(::isGranted)

    fun hasNotifications(): Boolean = notificationPermissions.all(::isGranted)

    fun hasContacts(): Boolean = isGranted(Manifest.permission.READ_CONTACTS)

    fun hasNotificationAccess(): Boolean = MessagesNotificationListener.hasAccess(context)

    /** One UI and Android call this state "Unrestricted". */
    fun isBatteryUnrestricted(): Boolean {
        val power = context.getSystemService(PowerManager::class.java)
        val activities = context.getSystemService(ActivityManager::class.java)
        val isRestricted =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && activities.isBackgroundRestricted
        return power.isIgnoringBatteryOptimizations(context.packageName) && !isRestricted
    }

    val isSamsung: Boolean
        get() = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    @SuppressLint("BatteryLife")
    fun openBatterySettings(from: Context) = open(
        from,
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri())
            .takeUnless { isBatteryUnrestricted() },
        appInfo(),
    )

    /** Holds the lists of sleeping and never sleeping apps. */
    fun openSamsungBattery(from: Context) = open(
        from,
        Intent().setComponent(ComponentName(DEVICE_CARE, "com.samsung.android.sm.battery.ui.BatteryActivity")),
        from.packageManager.getLaunchIntentForPackage(DEVICE_CARE),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        appInfo(),
    )

    fun openNotificationAccess(from: Context) = open(
        from,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                MessagesNotificationListener.component(from).flattenToString()
            )
        } else null,
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
        appInfo(),
    )

    fun openNotificationSettings(from: Context) = open(
        from,
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
        appInfo(),
    )

    fun openAppInfo(from: Context) = open(from, appInfo())

    private fun appInfo() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri())

    private fun packageUri() = Uri.fromParts("package", context.packageName, null)

    /** Vendors remove or protect some of these screens, so this tries one after the other. */
    private fun open(from: Context, vararg intents: Intent?) {
        for (intent in intents.filterNotNull()) {
            try {
                from.startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                continue
            } catch (e: SecurityException) {
                continue
            }
        }
    }

    private fun isGranted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val DEVICE_CARE = "com.samsung.android.lool"
    }
}
