package me.capcom.smsgateway.ui.grokbot

import android.view.View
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
    private fun View.save() = findViewById<View>(R.id.buttonSave).performClick()
    private fun saved(target: WebhookTarget) = gateway.get<WebhookTargetsService>().get(target.id)!!

    @Test
    fun `opening and saving a bot changes nothing`() {
        val target = gateway.addTarget { copy(autoReplyEnabled = true, prefixes = listOf("Atlas:")) }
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
}
