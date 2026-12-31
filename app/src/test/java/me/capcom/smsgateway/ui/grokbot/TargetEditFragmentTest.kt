package me.capcom.smsgateway.ui.grokbot

import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.checkbox.MaterialCheckBox
import androidx.core.view.isVisible
import com.google.android.material.switchmaterial.SwitchMaterial
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.avatars.InitialsDrawable
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import me.capcom.smsgateway.testing.Pictures.encode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class TargetEditFragmentTest {
    @get:Rule
    val gateway = GatewayRule()

    class Screen : AppCompatActivity() {
        val editor get() = supportFragmentManager.fragments.single() as TargetEditFragment

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_SmsGateway)
            super.onCreate(savedInstanceState)
        }
    }

    private lateinit var controller: ActivityController<Screen>
    private val editor get() = controller.get().editor

    private fun open(target: WebhookTarget): View {
        controller = Robolectric.buildActivity(Screen::class.java).setup()
        controller.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, TargetEditFragment.newInstance(target.id)).commitNow()
        return editor.requireView()
    }

    private fun View.switch(id: Int) = findViewById<SwitchMaterial>(id)
    private fun View.type(id: Int, text: String) = findViewById<EditText>(id).setText(text)
    private fun View.save() = findViewById<View>(R.id.buttonSave).performClick()
    private fun saved(target: WebhookTarget) = gateway.get<WebhookTargetsService>().get(target.id)!!

    @Test
    fun `opening and saving a bot changes nothing`() {
        val target = gateway.addTarget {
            copy(
                autoReplyEnabled = true, prefixes = listOf("Atlas:"),
                maxDeliveriesPerHour = 180, coalesceWindowSeconds = 10, includeRecent = true,
            )
        }
        open(target).save()
        assertEquals(target, saved(target))
    }

    @Test
    fun `both event families ask before the editor closes`() {
        val target = gateway.addTarget()
        val screen = open(target)
        assertEquals(
            gateway.context.getString(R.string.event_family_hint),
            screen.findViewById<TextView>(R.id.textEventsHint).text.toString()
        )

        val events = screen.findViewById<ViewGroup>(R.id.layoutEvents)
        val boxes = (0 until events.childCount).map { events.getChildAt(it) as MaterialCheckBox }
        boxes.single { it.text == "Message sent" }.isChecked = true
        boxes.single { it.text == "SMS sent (older name)" }.isChecked = true

        val warning = screen.findViewById<TextView>(R.id.textEventWarning)
        assertTrue(warning.isVisible)
        assertTrue(warning.text.toString(), warning.text.contains("Message sent and SMS sent (older name)"))
        assertTrue(warning.text.toString(), warning.text.contains("not notified twice"))
        assertFalse(warning.text.contains("sms:sent"))

        screen.save()
        assertFalse(controller.get().isFinishing)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertTrue(dialog.findViewById<TextView>(android.R.id.message)!!.text.contains("Message sent"))
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(target.events, saved(target).events)

        screen.save()
        val again = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(again.isShowing)
        again.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(controller.get().isFinishing)
        assertTrue(saved(target).events.toString(), saved(target).events.containsAll(listOf("message:sent", "sms:sent")))
    }

    @Test
    fun `a bot may only reply after the switch was turned on`() {
        val target = gateway.addTarget()
        val screen = open(target)
        assertFalse(screen.switch(R.id.switchAutoReply).isChecked)

        screen.switch(R.id.switchAutoReply).isChecked = true
        screen.save()

        assertTrue(saved(target).autoReplyEnabled)
    }

    @Test
    fun `earlier messages are only sent after the switch was turned on`() {
        val target = gateway.addTarget()
        val screen = open(target)
        assertFalse(screen.switch(R.id.switchIncludeRecent).isChecked)
        screen.switch(R.id.switchIncludeRecent).isChecked = true
        screen.save()
        assertTrue(saved(target).includeRecent)
    }

    @Test
    fun `limits have to be in range, and an empty one is off`() {
        val target = gateway.addTarget { copy(maxDeliveriesPerHour = 180) }
        val screen = open(target)
        screen.type(R.id.editMaxPerHour, "3601")
        screen.save()
        screen.type(R.id.editMaxPerHour, "")
        screen.type(R.id.editCoalesceWindow, "61")
        screen.save()
        assertEquals(target, saved(target))

        screen.type(R.id.editCoalesceWindow, "60")
        screen.save()
        assertEquals(target.copy(maxDeliveriesPerHour = 0, coalesceWindowSeconds = 60), saved(target))
    }

    private val avatars by lazy { gateway.get<BotAvatars>() }
    private val photo = Uri.parse("content://com.example.photos/1")

    private fun View.picture() = findViewById<ImageView>(R.id.imageBot).drawable
    private fun View.pixel() = (picture() as BitmapDrawable).bitmap.getPixel(64, 64)
    private fun View.isEnabled(id: Int) = findViewById<View>(id).isEnabled

    private fun choose(image: ByteArray) {
        val opened = CountDownLatch(1)
        val release = CountDownLatch(1)
        // The read blocks here, so saving stays disabled no matter how fast the bytes come back.
        shadowOf(gateway.context.contentResolver).registerInputStreamSupplier(photo) {
            opened.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            image.inputStream()
        }
        editor.usePhoto(photo)
        val looper = shadowOf(Looper.getMainLooper())
        val screen = editor.requireView()
        val end = System.nanoTime() + 5_000_000_000
        while (opened.count > 0) {
            assertTrue("the photo was not opened", System.nanoTime() < end)
            looper.idle()
            Thread.sleep(5)
        }
        assertFalse("saving now would lose the photo", screen.isEnabled(R.id.buttonSave))
        release.countDown()
        while (!screen.isEnabled(R.id.buttonSave)) {
            assertTrue("Timeout", System.nanoTime() < end)
            looper.idle()
            Thread.sleep(5)
        }
    }

    @Test
    fun `a photo is shown at once, survives a rotation and is stored with the bot`() {
        val target = gateway.addTarget { copy(name = "Atlas") }
        val screen = open(target)
        assertEquals("A", (screen.picture() as InitialsDrawable).initials)
        assertFalse(screen.findViewById<View>(R.id.buttonRemovePhoto).isVisible)

        choose(Pictures.draw(900, 600) { drawColor(Color.RED) }.encode())
        assertTrue(Pictures.isLike(Color.RED, screen.pixel()))
        assertNull("not before it is saved", avatars.getImage(target.id))

        controller.recreate()
        val rotated = editor.requireView()
        assertTrue(Pictures.isLike(Color.RED, rotated.pixel()))
        assertTrue(rotated.findViewById<View>(R.id.buttonRemovePhoto).isVisible)

        rotated.save()
        assertTrue(Pictures.isLike(Color.RED, avatars.getAll().getValue(target.id).getPixel(64, 64)))
        assertTrue(avatars.getImage(target.id)!!.size < 12 * 1024)
        assertEquals(target, saved(target))
    }

    @Test
    fun `a picture is removed when the bot is saved`() {
        val target = gateway.addTarget { copy(name = "Atlas") }
        val image = Pictures.avatar(Color.RED)
        avatars.set(target.id, image)

        val screen = open(target)
        assertTrue(Pictures.isLike(Color.RED, screen.pixel()))
        screen.save()
        assertArrayEquals("saving alone keeps it", image, avatars.getImage(target.id))

        val again = open(target)
        again.findViewById<View>(R.id.buttonRemovePhoto).performClick()
        again.type(R.id.editName, "Grok Bot")
        assertEquals("GB", (again.picture() as InitialsDrawable).initials)
        assertNotNull(avatars.getImage(target.id))
        again.save()
        assertNull(avatars.getImage(target.id))
    }

    @Test
    fun `a photo that can't be read changes nothing`() {
        val target = gateway.addTarget()
        val image = Pictures.avatar(Color.RED)
        avatars.set(target.id, image)
        open(target)

        choose("not a photo".toByteArray())

        assertEquals("This photo can't be read. Choose another one.", ShadowToast.getTextOfLatestToast())
        editor.requireView().save()
        assertArrayEquals(image, avatars.getImage(target.id))
    }
}
