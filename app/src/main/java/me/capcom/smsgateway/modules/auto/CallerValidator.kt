package me.capcom.smsgateway.modules.auto

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import androidx.core.content.pm.PackageInfoCompat
import java.security.MessageDigest

/**
 * Decides who may browse the status. The service has to be exported for Android Auto, so any app on
 * the phone can try to connect.
 */
class CallerValidator(
    context: Context,
    private val certificates: Set<String> = ANDROID_AUTO_CERTIFICATES,
) {
    private val packages = context.packageManager

    fun isAllowed(packageName: String, uid: Int): Boolean {
        if (uid == Process.myUid() || uid == Process.SYSTEM_UID) return true
        // The name comes from the caller, the uid from the system.
        if (packageName !in packages.getPackagesForUid(uid).orEmpty()) return false
        return isAndroidAuto(packageName) || controlsMedia(packageName)
    }

    /** Before Android 10 it is a normal app, and any other could take its name. */
    private fun isAndroidAuto(packageName: String): Boolean =
        packageName == ANDROID_AUTO && (isPreinstalled(packageName) || isSignedByGoogle(packageName))

    /** Android only grants these to its own parts, such as the System UI. */
    private fun controlsMedia(packageName: String) = SYSTEM_PERMISSIONS.any {
        packages.checkPermission(it, packageName) == PackageManager.PERMISSION_GRANTED
    }

    private fun isPreinstalled(packageName: String): Boolean = try {
        packages.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private fun isSignedByGoogle(packageName: String): Boolean = try {
        PackageInfoCompat.getSignatures(packages, packageName)
            .any { sha256(it.toByteArray()) in certificates }
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    companion object {
        const val ANDROID_AUTO = "com.google.android.projection.gearhead"

        /** The release certificates in the allowlist of Google's sample app UAMP. */
        private val ANDROID_AUTO_CERTIFICATES = setOf(
            "fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf",
            "1ca8dcc0bed3cbd872d2cb791200c0292ca9975768a82d676b8b424fb65b5295",
        )

        private val SYSTEM_PERMISSIONS = listOf(
            Manifest.permission.MEDIA_CONTENT_CONTROL,
            "android.permission.STATUS_BAR_SERVICE",
        )
    }
}
