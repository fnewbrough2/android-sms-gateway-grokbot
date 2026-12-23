package me.capcom.smsgateway.modules.secrets

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import me.capcom.smsgateway.testing.TestCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SecretStoreTest {
    private val preferences = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val store = SecretStore(preferences, TestCipher())

    @Test
    fun `secrets are stored encrypted`() {
        store.set("target.1", "whk_plain")

        assertEquals("whk_plain", store.get("target.1"))
        assertFalse(preferences.all.toString().contains("whk_plain"))
    }

    @Test
    fun `equal secrets have different ciphertexts`() {
        store.set("target.1", "same")
        store.set("target.2", "same")

        assertNotEquals(
            preferences.getString("target.1", null),
            preferences.getString("target.2", null)
        )
    }

    @Test
    fun `a value moved to another entry can't be read`() {
        store.set("target.1", "secret")
        preferences.edit { putString("target.2", preferences.getString("target.1", null)) }

        assertNull(store.get("target.2"))
    }

    @Test
    fun `a lost key makes the secret unreadable instead of crashing`() {
        store.set("target.1", "secret")

        assertNull(SecretStore(preferences, TestCipher()).get("target.1"))
    }

    @Test
    fun `an empty value removes the secret`() {
        store.set("target.1", "secret")
        assertTrue(store.has("target.1"))

        store.set("target.1", "")

        assertFalse(store.has("target.1"))
        assertNull(store.get("target.1"))
    }
}
