package me.capcom.smsgateway.ui

import android.content.SharedPreferences
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.DialogFragment
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.encryption.EncryptionSettings
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.localserver.LocalServerSettings
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.ui.dialogs.PasswordPromptDialogFragment
import me.capcom.smsgateway.ui.grokbot.SetSecretDialogFragment
import me.capcom.smsgateway.ui.grokbot.configexport.ConfigExportDialogFragment
import me.capcom.smsgateway.ui.settings.CloudServerSettingsFragment
import me.capcom.smsgateway.ui.settings.LocalServerSettingsFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SecretScreensTest {
    @get:Rule
    val gateway = GatewayRule()

    private fun activity() = Robolectric.buildActivity(AppCompatActivity::class.java).run {
        get().setTheme(R.style.Theme_SmsGateway)
        setup()
        get()
    }

    private fun <T : PreferenceFragmentCompat> show(fragment: T): T {
        activity().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment).commitNow()
        return fragment
    }

    private fun PreferenceFragmentCompat.edit(key: String) = findPreference<EditTextPreference>(key)!!

    private fun assertHidden(dialog: DialogFragment) = assertNotEquals(
        dialog.javaClass.simpleName, 0,
        dialog.requireDialog().window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE
    )

    private fun assertNotInSettings(secret: String) =
        assertFalse(secret in gateway.get<SharedPreferences>().all.toString())

    @Test
    fun `the passphrase is edited in the encrypted store`() {
        gateway.get<EncryptionSettings>().passphrase = "first phrase"
        val preference = show(SettingsFragment()).edit("encryption.passphrase")
        assertEquals("first phrase", preference.text)

        preference.text = "second phrase"
        assertEquals("second phrase", gateway.get<EncryptionSettings>().passphrase)
        assertNotInSettings("phrase")

        preference.text = ""
        assertNull(gateway.get<EncryptionSettings>().passphrase)
    }

    @Test
    fun `the local password and the private token are edited in the encrypted store`() {
        val local = gateway.get<LocalServerSettings>()
        val password = show(LocalServerSettingsFragment()).edit("localserver.PASSWORD")
        assertEquals(local.password, password.text)
        password.text = "new_password"
        assertEquals("new_password", local.password)

        val token = show(CloudServerSettingsFragment()).edit("gateway.private_token")
        token.text = "new_token"
        assertEquals("new_token", gateway.get<GatewaySettings>().privateToken)
        assertNotInSettings("new_")
    }

    @Test
    fun `dialogs with secrets can't be captured`() {
        listOf(
            SettingsFragment() to "encryption.passphrase",
            LocalServerSettingsFragment() to "localserver.PASSWORD",
            CloudServerSettingsFragment() to "gateway.private_token",
            CloudServerSettingsFragment() to "gateway.password",
        ).forEach { (fragment, key) ->
            show(fragment)
            fragment.onDisplayPreferenceDialog(fragment.edit(key))
            fragment.parentFragmentManager.executePendingTransactions()
            assertHidden(fragment.parentFragmentManager.fragments.last() as DialogFragment)
        }

        listOf(
            PasswordPromptDialogFragment.newInstance(),
            SetSecretDialogFragment.newInstance("1", "/atlas"),
            ConfigExportDialogFragment(),
        ).forEach {
            it.showNow(activity().supportFragmentManager, null)
            assertHidden(it)
        }
    }
}
