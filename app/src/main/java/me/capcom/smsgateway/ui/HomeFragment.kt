package me.capcom.smsgateway.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.text.toSpanned
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import me.capcom.smsgateway.MainActivity
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentHomeBinding
import me.capcom.smsgateway.helpers.SettingsHelper
import me.capcom.smsgateway.modules.connection.ConnectionService
import me.capcom.smsgateway.modules.events.EventBus
import me.capcom.smsgateway.modules.gateway.GatewayService
import me.capcom.smsgateway.modules.gateway.GatewaySettings
import me.capcom.smsgateway.modules.gateway.events.DeviceRegisteredEvent
import me.capcom.smsgateway.modules.orchestrator.OrchestratorService
import me.capcom.smsgateway.modules.setup.DeviceSetup
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.ui.dialogs.CloudSignUp
import me.capcom.smsgateway.ui.grokbot.GrokBotActivity
import org.koin.android.ext.android.inject

class HomeFragment : Fragment() {

    private lateinit var cloudSignUp: CloudSignUp

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private val settingsHelper: SettingsHelper by inject()
    private val gatewaySettings: GatewaySettings by inject()
    private val connectionService: ConnectionService by inject()

    private val events: EventBus by inject()

    private val gatewaySvc: GatewayService by inject()

    private val orchestratorSvc: OrchestratorService by inject()
    private val device: DeviceSetup by inject()
    private val targets: WebhookTargetsService by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        cloudSignUp = CloudSignUp(
            this,
            gatewaySettings,
            gatewaySvc,
            onBusy = { setStartEnabled(!it) },
            onRegistered = ::requestPermissionsAndStart,
        )
    }

    private fun setStartEnabled(enabled: Boolean) {
        _binding?.buttonStart?.isEnabled = enabled
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.textRemoteDeviceId.movementMethod = LinkMovementMethod.getInstance()

        binding.switchAutostart.isChecked = settingsHelper.autostart

        binding.switchAutostart.setOnCheckedChangeListener { _, isChecked ->
            settingsHelper.autostart = isChecked
        }
        binding.switchUseRemoteServer.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked != gatewaySettings.enabled) {
                restartRequiredNotification()
            }

            gatewaySettings.enabled = isChecked
            binding.layoutRemoteServer.isVisible = isChecked
            binding.textConnectionStatus.isVisible = isChecked
        }
        binding.buttonStart.setOnClickListener {
            actionStart(!orchestratorSvc.isRunning)
        }

        mapOf(
            binding.buttonGrokBotSetup to GrokBotActivity.Screen.Setup,
            binding.buttonGrokBotFilters to GrokBotActivity.Screen.Filters,
            binding.buttonGrokBotDeliveries to GrokBotActivity.Screen.Deliveries,
        ).forEach { (button, screen) ->
            button.setOnClickListener { GrokBotActivity.start(requireContext(), screen) }
        }

        binding.buttonGrokBotTargets.setOnClickListener {
            (requireActivity() as MainActivity).showTab(MainActivity.TAB_INDEX_BOTS)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            events.collect<DeviceRegisteredEvent.Success> { showRegistration(it) }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            events.collect<DeviceRegisteredEvent.Failure> { event ->
                binding.textRemoteAddress.text = getString(R.string.address_is, event.server)

                binding.textRemoteUsername.text = getString(R.string.not_registered)
                binding.textRemotePassword.text = getString(R.string.n_a)

                // Set Cloud Server Device ID (even for failure cases)
                binding.textRemoteDeviceId.text = gatewaySettings.deviceId?.let {
                    makeCopyableLink(
                        Html.fromHtml(
                            "<a href>$it</a>"
                        )
                    )
                } ?: getString(R.string.n_a)
            }
        }

        // The gateway may have started long before this screen, for example on boot.
        if (orchestratorSvc.isRunning) gatewaySvc.registration?.let(::showRegistration)

        orchestratorSvc.running.observe(viewLifecycleOwner) { isRunning ->
            binding.buttonStart.apply {
                text = getString(
                    if (isRunning) R.string.button_stop_service
                    else R.string.button_start_service
                )
                backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        requireContext(),
                        if (isRunning) R.color.red_800 else R.color.grey_700
                    )
                )
            }
        }

        connectionService.status.observe(viewLifecycleOwner) {
            binding.textConnectionStatus.apply {
                isVisible = binding.switchUseRemoteServer.isChecked
                isEnabled = it
                text = when (it) {
                    true -> context.getString(R.string.internet_connection_available)
                    false -> context.getString(R.string.internet_connection_unavailable)
                }
            }
        }
    }

    private fun showRegistration(event: DeviceRegisteredEvent.Success) {
        binding.textRemoteAddress.text = getString(R.string.address_is, event.server)

        binding.textRemoteUsername.movementMethod = LinkMovementMethod.getInstance()
        binding.textRemotePassword.movementMethod = LinkMovementMethod.getInstance()

        binding.textRemoteUsername.text = makeCopyableLink(
            Html
                .fromHtml(
                    "<a href>${event.login}</a>"
                )
        )

        binding.textRemotePassword.text = when (event.password) {
            null -> getString(R.string.password_hidden)
            else -> makeCopyableLink(
                Html
                    .fromHtml(
                        "<a href>${event.password}</a>"
                    )
            )
        }

        // Set Cloud Server Device ID
        binding.textRemoteDeviceId.text = gatewaySettings.deviceId?.let {
            makeCopyableLink(
                Html.fromHtml(
                    "<a href>$it</a>"
                )
            )
        } ?: getString(R.string.n_a)
    }

    private fun makeCopyableLink(source: Spanned): Spanned {
        val builder = SpannableStringBuilder(source)
        val spans = builder.getSpans(0, builder.length, URLSpan::class.java)
        for (span in spans) {
            val innerText = builder.subSequence(
                builder.getSpanStart(span),
                builder.getSpanEnd(span)
            ).toString()
            val clickableSpan = object : ClickableSpan() {

                override fun onClick(widget: View) {
                    val clipboard = requireContext().getSystemService(
                        Context.CLIPBOARD_SERVICE
                    ) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("", innerText))
                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2)
                        Toast.makeText(context, R.string.copied_to_clipboard, Toast.LENGTH_SHORT)
                            .show()
                }
            }
            builder.setSpan(
                clickableSpan,
                builder.getSpanStart(span),
                builder.getSpanEnd(span),
                builder.getSpanFlags(span)
            )
            builder.removeSpan(span)
        }

        return builder.toSpanned()
    }

    override fun onResume() {
        super.onResume()

        binding.switchUseRemoteServer.isChecked = gatewaySettings.enabled
        binding.switchAutostart.isChecked = settingsHelper.autostart
        showGrokBotStatus()
    }

    private fun actionStart(start: Boolean) {
        if (start) {
            if (cloudSignUp.isDone()) requestPermissionsAndStart()
        } else {
            stop()
        }
    }

    private fun stop() {
        orchestratorSvc.stop(requireContext())
    }

    private fun start() {
        orchestratorSvc.start(requireContext().applicationContext, false)
    }

    private fun requestPermissionsAndStart() {
        val missing = device.missingPermissions()
        if (missing.isEmpty()) {
            start()
            return
        }

        permissionsRequest.launch(missing.toTypedArray())
    }

    private fun showGrokBotStatus() {
        val enabled = targets.getAll().count { it.enabled }
        binding.textGrokBotStatus.text = when (enabled) {
            0 -> getString(R.string.grokbot_not_set_up)
            else -> resources.getQuantityString(R.plurals.grokbot_targets, enabled, enabled)
        }
    }

    private fun restartRequiredNotification() {
        if (!orchestratorSvc.isRunning) {
            return
        }

        Toast.makeText(
            requireContext(),
            getString(R.string.to_apply_the_changes_restart_the_app_using_the_button_below),
            Toast.LENGTH_SHORT
        ).show()
    }

    private val permissionsRequest = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            // Permission is granted. Continue the action or workflow in your
            // app.
            Log.d(javaClass.name, "Permissions granted")
        } else {
            Toast.makeText(
                requireContext(),
                "Not all permissions granted, some features may not work",
                Toast.LENGTH_SHORT
            )
                .show()
        }

        start()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        @JvmStatic
        fun newInstance() =
            HomeFragment()
    }
}