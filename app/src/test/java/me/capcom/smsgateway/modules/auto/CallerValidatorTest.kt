package me.capcom.smsgateway.modules.auto

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import me.capcom.smsgateway.modules.auto.CallerValidator.Companion.ANDROID_AUTO
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
class CallerValidatorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val packages = shadowOf(context.packageManager)
    private val google = Signature("0a0b0c")
    private val callers = CallerValidator(context, setOf(sha256(google)))

    private fun sha256(signature: Signature) = MessageDigest.getInstance("SHA-256")
        .digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun install(
        name: String,
        signature: Signature = Signature("0d0e0f"),
        isSystem: Boolean = false,
        permission: String? = null,
        uid: Int = UID,
    ) {
        packages.installPackage(PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().apply {
                packageName = name
                this.uid = uid
                flags = if (isSystem) ApplicationInfo.FLAG_SYSTEM else 0
            }
            signingInfo = Shadow.newInstanceOf(SigningInfo::class.java).also {
                shadowOf(it).setSignatures(arrayOf(signature))
            }
            if (permission != null) {
                requestedPermissions = arrayOf(permission)
                requestedPermissionsFlags = intArrayOf(PackageInfo.REQUESTED_PERMISSION_GRANTED)
            }
        })
        packages.setPackagesForUid(uid, name)
    }

    @Test
    fun `this app and Android itself are allowed`() {
        assertTrue(callers.isAllowed(context.packageName, Process.myUid()))
        assertTrue(callers.isAllowed("android", Process.SYSTEM_UID))
    }

    @Test
    fun `Android Auto is allowed when it is preinstalled or signed by Google`() {
        install(ANDROID_AUTO, isSystem = true)
        assertTrue(callers.isAllowed(ANDROID_AUTO, UID))

        install(ANDROID_AUTO, google)
        assertTrue(callers.isAllowed(ANDROID_AUTO, UID))
    }

    @Test
    fun `an app that only has the name of Android Auto is rejected`() {
        install(ANDROID_AUTO)
        assertFalse(callers.isAllowed(ANDROID_AUTO, UID))
    }

    @Test
    fun `an app that claims to be another one is rejected`() {
        install(ANDROID_AUTO, google)
        install("com.example.player", uid = UID + 1)

        assertFalse(callers.isAllowed(ANDROID_AUTO, UID + 1))
        assertFalse(callers.isAllowed(context.packageName, UID + 1))
        assertFalse(callers.isAllowed(ANDROID_AUTO, UID + 2))
    }

    @Test
    fun `parts of Android that control media are allowed and other apps are not`() {
        install("com.android.systemui", permission = Manifest.permission.MEDIA_CONTENT_CONTROL)
        assertTrue(callers.isAllowed("com.android.systemui", UID))

        install("com.example.player", google, permission = Manifest.permission.INTERNET)
        assertFalse(callers.isAllowed("com.example.player", UID))
    }

    private companion object {
        const val UID = 10_234
    }
}
