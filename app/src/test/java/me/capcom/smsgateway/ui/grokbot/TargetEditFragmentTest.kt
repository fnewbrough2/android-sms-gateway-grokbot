package me.capcom.smsgateway.ui.grokbot

import android.view.View
import android.widget.EditText
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.switchmaterial.SwitchMaterial
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.testing.GatewayRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TargetEditFragmentTest {
    @get:Rule
    val gateway = GatewayRule()

    private fun open(target: WebhookTarget): View {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).run {
            get().setTheme(R.style.Theme_SmsGateway)
            setup()
            get()
        }
        val fragment = TargetEditFragment.newInstance(target.id)
        activity.supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment).commitNow()
        return fragment.requireView()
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
}
