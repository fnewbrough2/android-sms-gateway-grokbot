package me.capcom.smsgateway.ui.grokbot

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentTargetEditBinding
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import org.koin.android.ext.android.inject

class TargetEditFragment : Fragment() {
    private var _binding: FragmentTargetEditBinding? = null
    private val binding get() = _binding!!

    private val targets: WebhookTargetsService by inject()

    private lateinit var form: ConnectionForm
    private lateinit var target: WebhookTarget
    private val eventBoxes = mutableMapOf<WebHookEvent, MaterialCheckBox>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTargetEditBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        form = ConnectionForm(binding.connection)
        eventBoxes.clear()
        WebhookTargetsService.EVENTS.forEach { event ->
            val box = MaterialCheckBox(requireContext()).apply {
                // A fixed id lets the box restore its state after rotation.
                id = event.ordinal + 1
                setText(EVENT_LABELS.getValue(event))
                minHeight = resources.getDimensionPixelSize(R.dimen.min_touch_target)
            }
            binding.layoutEvents.addView(box)
            eventBoxes[event] = box
        }

        binding.buttonSave.setOnClickListener {
            if (save()) {
                toast(getString(R.string.saved))
                requireActivity().finish()
            }
        }
        binding.buttonPing.setOnClickListener { sendPing() }
        binding.buttonDelete.setOnClickListener { confirmDelete() }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)

        // Keeps the id of a new bot, so saving after a rotation doesn't create a second one.
        val id = savedInstanceState?.getString(ARG_ID) ?: arguments?.getString(ARG_ID)
        target = id?.let(targets::get)
            ?: targets.newTarget().let { new -> id?.let { new.copy(id = it) } ?: new }

        if (savedInstanceState == null) show() else form.showSecretState(targets.hasSecret(target.id))
        binding.buttonDelete.isVisible = targets.get(target.id) != null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::target.isInitialized) outState.putString(ARG_ID, target.id)
    }

    private fun show() = with(binding) {
        form.show(target, targets.hasSecret(target.id))
        switchDefault.isChecked = target.isDefault
        editPrefixes.showLines(target.prefixes)
        editKeywords.showLines(target.keywords)
        editSenders.showLines(target.senders)
        editMaxBody.setText((target.maxBodyBytes / 1024).toString())
        eventBoxes.forEach { (event, box) -> box.isChecked = event.value in target.events }
        switchAutoReply.isChecked = target.autoReplyEnabled
        switchIncludeRecent.isChecked = target.includeRecent
        editMaxPerHour.setText(target.maxDeliveriesPerHour.toString())
        editCoalesceWindow.setText(target.coalesceWindowSeconds.toString())
    }

    private fun save(): Boolean {
        val maxBodyKb = number(binding.editMaxBody, MAX_BODY_RANGE_KB, R.string.target_max_body_error)
            ?: return false
        val maxPerHour = number(
            binding.editMaxPerHour,
            WebhookTarget.DELIVERIES_PER_HOUR_RANGE,
            R.string.target_max_per_hour_error,
            ifEmpty = 0
        ) ?: return false
        val coalesceWindow = number(
            binding.editCoalesceWindow,
            WebhookTarget.COALESCE_WINDOW_RANGE,
            R.string.target_coalesce_error,
            ifEmpty = 0
        ) ?: return false

        return try {
            target = targets.save(
                form.applyTo(target).copy(
                    isDefault = binding.switchDefault.isChecked,
                    prefixes = binding.editPrefixes.lines(),
                    keywords = binding.editKeywords.lines(),
                    senders = binding.editSenders.lines(),
                    maxBodyBytes = maxBodyKb * 1024,
                    events = eventBoxes.filterValues { it.isChecked }.keys.map { it.value },
                    autoReplyEnabled = binding.switchAutoReply.isChecked,
                    maxDeliveriesPerHour = maxPerHour,
                    coalesceWindowSeconds = coalesceWindow,
                    includeRecent = binding.switchIncludeRecent.isChecked,
                ),
                form.secret
            )
            form.showSecretState(targets.hasSecret(target.id))
            binding.buttonDelete.isVisible = true
            true
        } catch (e: Exception) {
            toast(e.message ?: e.toString())
            false
        }
    }

    /** Null after telling the user what is wrong. */
    private fun number(field: EditText, range: IntRange, @StringRes error: Int, ifEmpty: Int? = null): Int? {
        val text = field.text?.toString().orEmpty()
        val value = if (text.isEmpty()) ifEmpty else text.toIntOrNull()?.takeIf { it in range }
        if (value == null) toast(getString(error))
        return value
    }

    private fun sendPing() {
        // Saving resets the key field. While focused, it would pull the scroll position back up.
        requireActivity().currentFocus?.clearFocus()
        if (!save()) return

        binding.buttonPing.isEnabled = false
        binding.pingResult.showSending()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                binding.pingResult.show(targets.sendTestPing(target), target.authMode)
            } finally {
                _binding?.buttonPing?.isEnabled = true
            }
        }
    }

    private fun confirmDelete() {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(getString(R.string.target_delete_confirm, target.name))
            .setPositiveButton(R.string.target_delete) { _, _ ->
                targets.delete(target.id)
                requireActivity().finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun toast(text: String) =
        Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_ID = "id"
        private val MAX_BODY_RANGE_KB =
            WebhookTarget.MAX_BODY_BYTES_RANGE.run { first / 1024..last / 1024 }

        private val EVENT_LABELS = mapOf(
            WebHookEvent.SmsReceived to R.string.event_sms_received,
            WebHookEvent.MmsDownloaded to R.string.event_mms_downloaded,
            WebHookEvent.MmsReceived to R.string.event_mms_received,
            WebHookEvent.SmsSent to R.string.event_sms_sent,
            WebHookEvent.SmsDelivered to R.string.event_sms_delivered,
            WebHookEvent.SmsFailed to R.string.event_sms_failed,
            WebHookEvent.SmsCancelled to R.string.event_sms_cancelled,
            WebHookEvent.SmsDataReceived to R.string.event_data_received,
            WebHookEvent.SystemPing to R.string.event_system_ping,
            WebHookEvent.AppStarted to R.string.event_app_started,
        )

        fun newInstance(id: String?) = TargetEditFragment().apply {
            arguments = Bundle().apply { putString(ARG_ID, id) }
        }
    }
}
