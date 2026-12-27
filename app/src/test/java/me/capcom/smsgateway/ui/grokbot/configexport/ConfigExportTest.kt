package me.capcom.smsgateway.ui.grokbot.configexport

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.textfield.TextInputLayout
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.gbconfig.ConfigPayload
import me.capcom.smsgateway.modules.gbconfig.GbConfigReader
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.ui.grokbot.BotDirectoryFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/** From the button to the file, with a place picker that answers what the test says. */
@RunWith(RobolectricTestRunner::class)
class ConfigExportTest {
    @get:Rule
    val gateway = GatewayRule()

    private val place = Uri.parse("content://com.example.files/1")
    private lateinit var activity: AppCompatActivity
    private lateinit var screen: View

    @Before
    fun open() {
        gateway.addTarget()
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).run {
            get().setTheme(R.style.Theme_SmsGateway)
            setup()
            get()
        }
        val fragment = BotDirectoryFragment()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        screen = fragment.requireView()
    }

    private fun <T : Any> await(value: () -> T?): T {
        val end = System.nanoTime() + 20_000_000_000
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            value()?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("Nothing happened")
    }

    private fun openDialog(): AlertDialog {
        screen.findViewById<View>(R.id.buttonExport).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    private fun AlertDialog.confirm() {
        getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun AlertDialog.type(id: Int, text: String) = findViewById<EditText>(id)!!.setText(text)
    private fun AlertDialog.error(id: Int) = findViewById<TextInputLayout>(id)!!.error?.toString()

    private fun picker(): ShadowActivity.IntentForResult =
        await { shadowOf(activity).nextStartedActivityForResult }

    private fun pick(request: ShadowActivity.IntentForResult, uri: Uri?) = shadowOf(activity).receiveResult(
        request.intent, if (uri == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, Intent().setData(uri)
    )

    private fun message(text: Int) = await {
        activity.window.decorView.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
            ?.text?.toString()?.takeIf { it == activity.getString(text) }
    }

    @Test
    fun `a file without keys goes where the user says`() {
        openDialog().confirm()
        val request = picker()
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
        assertEquals("grok-bots.gbconfig", request.intent.getStringExtra(Intent.EXTRA_TITLE))

        val file = ByteArrayOutputStream()
        shadowOf(gateway.context.contentResolver).registerOutputStream(place, file)
        pick(request, place)

        message(R.string.export_saved)
        assertFalse(GatewayRule.SECRET in file.toString())
        assertEquals(1, (GbConfigReader.read(file.toByteArray()) as ConfigPayload.Plain).config.bots.size)
    }

    @Test
    fun `an encrypted file needs the same long passphrase twice`() {
        val dialog = openDialog()
        val group = dialog.findViewById<View>(R.id.groupPassphrase)!!
        assertEquals(View.GONE, group.visibility)
        dialog.findViewById<View>(R.id.radioEncrypted)!!.performClick()
        assertEquals(View.VISIBLE, group.visibility)

        dialog.type(R.id.editPassphrase, "too short")
        dialog.confirm()
        assertEquals("Use at least 12 characters", dialog.error(R.id.layoutPassphrase))

        dialog.type(R.id.editPassphrase, "correct horse battery")
        dialog.type(R.id.editRepeat, "correct horse batter")
        dialog.confirm()
        assertNull(dialog.error(R.id.layoutPassphrase))
        assertEquals("The passphrases are different", dialog.error(R.id.layoutRepeat))
        assertTrue(dialog.isShowing)

        dialog.type(R.id.editRepeat, "correct horse battery")
        dialog.confirm()
        assertFalse(dialog.isShowing)
        val request = picker()
        assertEquals("grok-bots.gbconfig.enc", request.intent.getStringExtra(Intent.EXTRA_TITLE))

        val file = ByteArrayOutputStream()
        shadowOf(gateway.context.contentResolver).registerOutputStream(place, file)
        pick(request, place)

        message(R.string.export_saved_encrypted)
        val envelope = (GbConfigReader.read(file.toByteArray()) as ConfigPayload.Encrypted).envelope
        val bot = GbConfigReader.readPlain(envelope.decrypt("correct horse battery".toCharArray())).bots.single()
        assertEquals(GatewayRule.SECRET, String(bot.secret!!.toByteArray()))
    }

    @Test
    fun `a place that can't be written is reported`() {
        openDialog().confirm()
        val request = picker()
        shadowOf(gateway.context.contentResolver).registerOutputStream(place, object : OutputStream() {
            override fun write(b: Int) = throw IOException("full")
        })
        pick(request, place)
        message(R.string.export_failed)
    }

    @Test
    fun `going back saves nothing`() {
        openDialog().confirm()
        pick(picker(), null)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(screen.findViewById<View>(R.id.buttonExport).isEnabled)
        assertNull(activity.window.decorView.findViewById<View>(com.google.android.material.R.id.snackbar_text))
    }
}
