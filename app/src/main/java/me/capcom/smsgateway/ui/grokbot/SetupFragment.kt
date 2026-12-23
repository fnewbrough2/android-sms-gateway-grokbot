package me.capcom.smsgateway.ui.grokbot

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import me.capcom.smsgateway.MainActivity
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentSetupBinding
import me.capcom.smsgateway.databinding.ViewSetupCheckBinding
import me.capcom.smsgateway.helpers.SettingsHelper
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.rcs.MessagesNotificationListener
import me.capcom.smsgateway.modules.rcs.RcsSettings
import me.capcom.smsgateway.modules.setup.DeviceSetup
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.ui.dialogs.CloudSignUp
import org.koin.android.ext.android.inject

/** Everything a new phone needs, in order: webhook, permissions, test ping, start. */
class SetupFragment : Fragment() {
    private var _binding: FragmentSetupBinding? = null
    private val binding get() = _binding!!

    private val targets: WebhookTargetsService by inject()
    private val device: DeviceSetup by inject()
    private val rcsSettings: RcsSettings by inject()
    private val settings: SettingsHelper by inject()
    private val orchestrator: OrchestratorService by inject()

    private val gatewaySettings: GatewaySettings by inject()
    private val gateway: GatewayService by inject()

    private lateinit var cloudSignUp: CloudSignUp
    private lateinit var form: ConnectionForm
    private lateinit var target: WebhookTarget
    private var askedPermissions = emptySet<String>()

    private val permissionRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        // Android stops showing the dialog after two refusals. Only the settings help then.
        val blocked = results.any { (permission, granted) ->
            !granted && permission in askedPermissions && !shouldShowRequestPermissionRationale(permission)
        }
        if (blocked) device.openAppInfo(requireContext())
        showChecks()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cloudSignUp = CloudSignUp(
            this,
            gatewaySettings,
            gateway,
            onBusy = { _binding?.buttonStart?.isEnabled = !it },
            onRegistered = ::startGateway,
        )
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSetupBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        form = ConnectionForm(binding.connection)

        binding.buttonCopyPrompt.setOnClickListener { it.copySetupPrompt() }
        binding.buttonSave.setOnClickListener {
            if (save()) toast(getString(R.string.saved))
        }
        binding.buttonTargets.setOnClickListener {
            startActivity(
                MainActivity.starter(requireContext(), MainActivity.TAB_INDEX_BOTS)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
        binding.buttonPing.setOnClickListener { sendPing() }
        binding.buttonStart.setOnClickListener { start() }
        binding.buttonAppInfo.setOnClickListener { device.openAppInfo(requireContext()) }
        binding.buttonSamsungBattery.isVisible = device.isSamsung
        binding.buttonSamsungBattery.setOnClickListener { device.openSamsungBattery(requireContext()) }

        orchestrator.running.observe(viewLifecycleOwner) { isRunning ->
            binding.buttonStart.isVisible = !isRunning
            binding.textRunning.setText(
                if (isRunning) R.string.setup_running else R.string.setup_step_start_hint
            )
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        // Runs after the text fields restored their state, which would overwrite the bot shown.
        val saved = targets.getAll()
        target = saved.find { it.isDefault } ?: saved.firstOrNull() ?: targets.newTarget()
        if (savedInstanceState == null) {
            form.show(target, targets.hasSecret(target.id))
        } else {
            form.showSecretState(targets.hasSecret(target.id))
        }
    }

    override fun onResume() {
        super.onResume()
        showChecks()
    }

    private fun save(): Boolean = try {
        target = targets.save(form.applyTo(targets.get(target.id) ?: target), form.secret)
        form.show(target, targets.hasSecret(target.id))
        true
    } catch (e: Exception) {
        toast(e.message ?: e.toString())
        false
    }

    private fun sendPing() {
        // Saving resets the key field. While focused, it would pull the scroll position back up.
        requireActivity().currentFocus?.clearFocus()
        if (!save()) return

        binding.buttonPing.isEnabled = false
        binding.pingResult.showSending()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = targets.sendTestPing(target)
                binding.pingResult.show(result, target.authMode)
            } finally {
                _binding?.buttonPing?.isEnabled = true
            }
        }
    }

    private fun start() {
        if (targets.getAll().isEmpty() && !save()) return
        val missing = device.missingPermissions()
        if (!device.hasSms()) {
            request(missing)
            return
        }
        if (cloudSignUp.isDone()) startGateway()
    }

    private fun startGateway() {
        settings.autostart = true
        orchestrator.start(requireContext().applicationContext, false)
        MessagesNotificationListener.ensureBound(requireContext())
    }

    private fun showChecks() {
        val b = _binding ?: return
        val context = requireContext()

        b.checkSms.show(
            R.string.setup_check_sms,
            device.hasSms(),
            R.string.setup_check_sms_ok,
            R.string.setup_check_sms_missing,
        ) { request(device.smsPermissions) }

        b.checkNotifications.show(
            R.string.setup_check_notifications,
            device.hasNotifications(),
            R.string.setup_check_notifications_ok,
            R.string.setup_check_notifications_missing,
        ) { request(device.notificationPermissions) }

        b.checkBattery.show(
            R.string.setup_check_battery,
            device.isBatteryUnrestricted(),
            R.string.setup_check_battery_ok,
            R.string.setup_check_battery_missing,
        ) { device.openBatterySettings(context) }

        showRcsCheck(b.checkRcs)

        b.checkContacts.show(
            R.string.setup_check_contacts,
            device.hasContacts(),
            R.string.setup_check_contacts_ok,
            R.string.setup_check_contacts_missing,
            isOptional = true,
        ) { request(listOf(Manifest.permission.READ_CONTACTS)) }
    }

    private fun showRcsCheck(check: ViewSetupCheckBinding) {
        val hasAccess = device.hasNotificationAccess()
        val isOn = hasAccess && rcsSettings.enabled

        check.show(
            R.string.setup_check_rcs,
            isOn,
            R.string.setup_check_rcs_ok,
            when {
                rcsSettings.enabled -> R.string.setup_check_rcs_missing
                else -> R.string.setup_check_rcs_off
            },
            isOptional = !rcsSettings.enabled,
        ) {
            rcsSettings.enabled = true
            if (hasAccess) MessagesNotificationListener.ensureBound(requireContext())
            else device.openNotificationAccess(requireContext())
            showChecks()
        }

        if (isOn) {
            check.action.isVisible = true
            check.action.setText(R.string.setup_turn_off)
            check.action.setOnClickListener {
                rcsSettings.enabled = false
                showChecks()
            }
        } else {
            check.action.setText(if (rcsSettings.enabled) R.string.setup_fix else R.string.setup_turn_on)
        }
    }

    private fun ViewSetupCheckBinding.show(
        @StringRes title: Int,
        isOk: Boolean,
        @StringRes okText: Int,
        @StringRes missingText: Int,
        isOptional: Boolean = false,
        fix: () -> Unit,
    ) {
        this.title.setText(title)
        summary.setText(if (isOk) okText else missingText)
        icon.setImageResource(if (isOk) R.drawable.ic_check_circle else R.drawable.ic_error_circle)
        icon.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                root.context,
                when {
                    isOk -> R.color.green_700
                    isOptional -> R.color.grey_700
                    else -> R.color.red_800
                }
            )
        )
        action.setText(R.string.setup_fix)
        action.isVisible = !isOk
        action.contentDescription = null
        action.setOnClickListener { fix() }
    }

    private fun request(permissions: List<String>) {
        askedPermissions = permissions
            .filterNot(::shouldShowRequestPermissionRationale)
            .filter { it in previouslyAsked }
            .toSet()
        previouslyAsked += permissions
        permissionRequest.launch(permissions.toTypedArray())
    }

    private fun toast(text: String) =
        Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        /** Before the first request the rationale flag is false as well, so it has to be told apart. */
        private val previouslyAsked = mutableSetOf<String>()
    }
}
