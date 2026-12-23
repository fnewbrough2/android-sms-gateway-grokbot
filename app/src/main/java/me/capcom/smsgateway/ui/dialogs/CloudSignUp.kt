package me.capcom.smsgateway.ui.dialogs

import android.util.Log
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.capcom.smsgateway.R
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.gateway.GatewaySettings

/**
 * The cloud server needs an account before the first start. Create it in [Fragment.onCreate].
 *
 * @param onBusy a registration started or ended. The fragment may have no view at that time.
 */
class CloudSignUp(
    private val fragment: Fragment,
    private val settings: GatewaySettings,
    private val gateway: GatewayService,
    private val onBusy: (Boolean) -> Unit,
    private val onRegistered: () -> Unit,
) {
    private var isInFlight = false

    init {
        fragment.setFragmentResultListener(FirstStartDialogFragment.REQUEST_KEY) { _, data ->
            when (FirstStartDialogFragment.getResult(data)) {
                FirstStartDialogFragment.Result.Canceled ->
                    toast(fragment.getString(R.string.cloud_sign_up_cancelled))

                FirstStartDialogFragment.Result.SignUp ->
                    register(GatewayService.RegistrationMode.Anonymous)

                FirstStartDialogFragment.Result.SignIn -> register(
                    GatewayService.RegistrationMode.WithCredentials(
                        FirstStartDialogFragment.getUsername(data),
                        FirstStartDialogFragment.getPassword(data),
                    )
                )

                FirstStartDialogFragment.Result.SignInByCode -> register(
                    GatewayService.RegistrationMode.WithCode(FirstStartDialogFragment.getCode(data))
                )
            }
        }
    }

    /** @return false when the gateway has to wait for [onRegistered] */
    fun isDone(): Boolean {
        if (isInFlight) return false
        if (!settings.enabled || settings.registrationInfo != null) return true

        FirstStartDialogFragment.newInstance().show(fragment.parentFragmentManager, "signin")
        return false
    }

    private fun register(mode: GatewayService.RegistrationMode) {
        // Each registration creates a separate account and device, and the last response
        // wins, so a second request must not start while one is still in flight.
        if (isInFlight) {
            Log.d(javaClass.name, "Device registration already in progress")
            return
        }
        isInFlight = true
        onBusy(true)

        // The fragment may be detached by the time the network call returns.
        val context = fragment.requireContext().applicationContext
        fragment.lifecycleScope.launch {
            try {
                gateway.registerDevice(context, null, mode)
                onRegistered()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (fragment.context != null) {
                    toast(fragment.getString(R.string.failed_to_register_device, e.message))
                }
            } finally {
                isInFlight = false
                onBusy(false)
            }
        }
    }

    private fun toast(text: String) =
        Toast.makeText(fragment.requireContext(), text, Toast.LENGTH_LONG).show()
}
