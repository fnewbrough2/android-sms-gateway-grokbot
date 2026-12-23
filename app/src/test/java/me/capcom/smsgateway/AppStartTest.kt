package me.capcom.smsgateway

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Runs the real [App.onCreate], because the order of its steps decides what a new install gets. */
@RunWith(RobolectricTestRunner::class)
class AppStartTest {
    private val cloud get() = GlobalContext.get().get<GatewaySettings>()
    private val local get() = GlobalContext.get().get<LocalServerSettings>()

    @After
    fun tearDown() {
        stopKoin()
        Thread.setDefaultUncaughtExceptionHandler(null)
    }

    @Test
    @Config(application = NewApp::class)
    fun `the first start turns the cloud on and leaves the local server off`() {
        assertTrue(GlobalContext.get().get<SharedPreferences>().contains("gateway.ENABLED"))
        assertTrue(cloud.enabled)
        assertFalse(local.enabled)
    }

    @Test
    @Config(application = UsedApp::class)
    fun `the first start after an update leaves the cloud off`() {
        assertFalse(cloud.enabled)
        assertFalse(local.enabled)
    }

    open class NewApp : App() {
        override fun attachBaseContext(base: Context?) {
            super.attachBaseContext(base)
            // Android always has one, the JVM doesn't
            Thread.setDefaultUncaughtExceptionHandler { _, e -> e.printStackTrace() }
        }
    }

    /** Has settings from an older version, which didn't store a choice for the cloud. */
    class UsedApp : NewApp() {
        override fun attachBaseContext(base: Context?) {
            super.attachBaseContext(base)
            PreferenceManager.getDefaultSharedPreferences(this).edit().putInt("messages.version", 1).commit()
        }
    }
}
