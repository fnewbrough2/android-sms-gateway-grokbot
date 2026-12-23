package me.capcom.smsgateway.modules.gateway

import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.SwitchPreferenceCompat
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.ui.SettingsFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ServerDefaultsTest {
    @get:Rule
    val gateway = GatewayRule()

    private val cloud get() = gateway.get<GatewaySettings>()
    private val local get() = gateway.get<LocalServerSettings>()
    private val preferences get() = gateway.get<SharedPreferences>()

    private fun startApp() = cloud.settleDefault(isNewInstall = preferences.all.isEmpty())

    @Test
    fun `a new install has the cloud on and the local server off`() {
        assertTrue(cloud.enabled)
        assertFalse(local.enabled)

        startApp()
        assertTrue(cloud.enabled)
        assertFalse(local.enabled)
    }

    @Test
    fun `the cloud stays on when the new install is used and updated`() {
        startApp()
        preferences.edit().putBoolean("autostart", true).commit()
        startApp()
        assertTrue(cloud.enabled)
    }

    @Test
    fun `an update does not turn on the cloud for somebody who never chose it`() {
        preferences.edit().putBoolean("autostart", true).commit()
        startApp()
        assertFalse(cloud.enabled)
    }

    @Test
    fun `an update keeps what the user chose`() {
        cloud.enabled = false
        local.enabled = true
        startApp()
        assertFalse(cloud.enabled)
        assertTrue(local.enabled)

        cloud.enabled = true
        startApp()
        assertTrue(cloud.enabled)
    }

    @Test
    fun `the advanced setting turns the local server on and off`() {
        val fragment = SettingsFragment()
        Robolectric.buildActivity(AppCompatActivity::class.java).apply {
            get().setTheme(R.style.Theme_SmsGateway)
            setup()
            get().supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        }
        val switch = fragment.findPreference<SwitchPreferenceCompat>("localserver.ENABLED")!!
        assertEquals("Advanced", switch.parent?.title)
        assertFalse(switch.isChecked)

        switch.performClick()
        assertTrue(local.enabled)
        switch.performClick()
        assertFalse(local.enabled)
    }
}
