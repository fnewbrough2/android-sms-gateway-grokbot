package me.capcom.smsgateway.modules.setup

import androidx.annotation.StringRes
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.webhooks.delivery.DeliveryResult
import me.capcom.smsgateway.modules.webhooks.delivery.WebhookAuthMode

object PingReport {
    /** What the user can do about a failed test, or null when the answer speaks for itself. */
    @StringRes
    fun advice(result: DeliveryResult, mode: WebhookAuthMode): Int? = when (result.httpCode) {
        null -> R.string.ping_advice_no_response.takeIf { !result.isSuccess }
        in 200..299 -> R.string.ping_advice_success
        401, 403 ->
            if (mode == WebhookAuthMode.BEARER) R.string.ping_advice_wrong_key
            else R.string.ping_advice_try_bearer

        404, 410 -> R.string.ping_advice_wrong_url
        429 -> R.string.ping_advice_rate_limit
        in 300..399 -> R.string.ping_advice_redirect
        else -> null
    }
}
