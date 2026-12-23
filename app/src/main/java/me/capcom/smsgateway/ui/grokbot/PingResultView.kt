package me.capcom.smsgateway.ui.grokbot

import android.graphics.Rect
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.ViewPingResultBinding
import me.capcom.smsgateway.modules.setup.PingReport
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryResult
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode

fun ViewPingResultBinding.showSending() {
    root.isVisible = true
    textStatus.setText(R.string.ping_sending)
    textStatus.setTextColor(textAdvice.textColors)
    textError.isVisible = false
    textAdvice.isVisible = false
    scrollIntoView()
}

fun ViewPingResultBinding.show(result: DeliveryResult, mode: WebhookAuthMode) {
    val context = root.context
    root.isVisible = true
    textStatus.text = result.summary(context)
    textStatus.setTextColor(
        ContextCompat.getColor(context, if (result.isSuccess) R.color.green_700 else R.color.red_800)
    )
    textError.isVisible = !result.isSuccess
    textError.text = result.error

    val advice = PingReport.advice(result, mode)
    textAdvice.isVisible = advice != null
    advice?.let(textAdvice::setText)
    scrollIntoView()
}

private fun ViewPingResultBinding.scrollIntoView() {
    // Posted, because the new texts change the height in the next layout pass.
    root.post { root.requestRectangleOnScreen(Rect(0, 0, root.width, root.height)) }
}
