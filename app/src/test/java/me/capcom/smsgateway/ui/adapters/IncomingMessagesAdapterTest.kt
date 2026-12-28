package me.capcom.smsgateway.ui.adapters

import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.isVisible
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.avatars.InitialsDrawable
import me.capcom.smsgateway.modules.filter.DropReason
import me.capcom.smsgateway.modules.incoming.db.IncomingMessage
import me.capcom.smsgateway.modules.incoming.db.IncomingMessageType
import me.capcom.smsgateway.modules.incoming.db.MessageRoute
import me.capcom.smsgateway.modules.incoming.vm.IncomingMessagesListViewModel
import me.capcom.smsgateway.modules.targets.RoutedBy
import me.capcom.smsgateway.testing.GatewayRule
import me.capcom.smsgateway.testing.Pictures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class IncomingMessagesAdapterTest {
    @get:Rule
    val gateway = GatewayRule()

    private val looper = shadowOf(Looper.getMainLooper())

    private fun message(vararg bots: String?, dropReason: DropReason? = null) = IncomingMessage(
        id = "text:1", type = IncomingMessageType.SMS, sender = "+15555550100", recipient = null, simNumber = null,
        subscriptionId = null, contentPreview = "hi", dropReason = dropReason,
        forwardedTo = bots.map { MessageRoute(it, RoutedBy.Prefix.takeIf { _ -> it != null }).encode() },
    )

    @Test
    fun `a forwarded message shows its first bot`() {
        val atlas = gateway.addTarget("/atlas") { copy(name = "Atlas") }
        repeat(2) { gateway.addTarget("/twin$it") { copy(name = "Twin") } }
        gateway.get<BotAvatars>().set(atlas.id, Pictures.avatar(Color.RED))
        val viewModel = gateway.get<IncomingMessagesListViewModel>().apply { bots.observeForever {} }
        val end = System.nanoTime() + 5_000_000_000
        while (viewModel.bots.value == null && System.nanoTime() < end) {
            looper.idle()
            Thread.sleep(5)
        }
        assertEquals("two bots with one name can't be told apart", setOf("Atlas"), viewModel.bots.value!!.keys)

        val adapter = IncomingMessagesAdapter().apply { bots = viewModel.bots.value!! }
        val holder = adapter.createViewHolder(
            FrameLayout(ContextThemeWrapper(gateway.context, R.style.Theme_SmsGateway)), 0
        )
        val image = holder.itemView.findViewById<ImageView>(R.id.imageBot)
        fun show(message: IncomingMessage) = holder.bind(message, adapter.bots)

        show(message(null, "Atlas", "Twin"))
        assertTrue(image.isVisible)
        assertTrue(Pictures.isLike(Color.RED, (image.drawable as BitmapDrawable).bitmap.getPixel(64, 64)))

        show(message("Twin"))
        assertEquals("T", (image.drawable as InitialsDrawable).initials)

        listOf(message(), message(null), message(dropReason = DropReason.Unmatched)).forEach {
            show(it)
            assertFalse(image.isVisible)
        }
    }
}
