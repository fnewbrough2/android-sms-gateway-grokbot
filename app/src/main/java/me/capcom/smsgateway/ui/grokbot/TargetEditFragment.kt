package me.capcom.smsgateway.ui.grokbot

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentTargetEditBinding
import me.capcom.smsgateway.modules.avatars.AvatarImages
import me.capcom.smsgateway.modules.avatars.BotAvatars
import me.capcom.smsgateway.modules.targets.WebhookTargetsService
import me.capcom.smsgateway.modules.targets.db.WebhookTarget
import me.capcom.smsgateway.modules.webhooks.domain.WebHookEvent
import me.capcom.smsgateway.ui.showBot
import org.koin.android.ext.android.inject
import java.io.FileNotFoundException

class TargetEditFragment : Fragment() {
    private var _binding: FragmentTargetEditBinding? = null
    private val binding get() = _binding!!

    private val targets: WebhookTargetsService by inject()
    private val avatars: BotAvatars by inject()
    private val photoPicker = registerForActivityResult(PickVisualMedia()) { uri -> uri?.let(::usePhoto) }

    private lateinit var form: ConnectionForm
    private lateinit var target: WebhookTarget
    private val eventBoxes = mutableMapOf<WebHookEvent, MaterialCheckBox>()

    /** The picture to save, empty to remove it, null when it was not changed. */
    private var newPicture: ByteArray? = null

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
                setOnCheckedChangeListener { _, _ -> refreshEventWarning() }
            }
            binding.layoutEvents.addView(box)
            eventBoxes[event] = box
        }

        binding.buttonChoosePhoto.setOnClickListener { choosePhoto() }
        binding.buttonRemovePhoto.setOnClickListener { changePicture(ByteArray(0)) }

        binding.buttonSave.setOnClickListener {
            confirmDuplicates {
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
        refreshEventWarning()
        binding.buttonDelete.isVisible = targets.get(target.id) != null
        changePicture(savedInstanceState?.getByteArray(STATE_PICTURE))
        binding.connection.editName.doAfterTextChanged { showPicture() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::target.isInitialized) outState.putString(ARG_ID, target.id)
        outState.putByteArray(STATE_PICTURE, newPicture)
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

    //region Picture
    private fun choosePhoto() = try {
        photoPicker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
    } catch (_: ActivityNotFoundException) {
        toast(getString(R.string.bot_picture_no_picker))
    }

    @VisibleForTesting
    internal fun usePhoto(uri: Uri) {
        val resolver = requireContext().applicationContext.contentResolver
        setPhotoLoading(true)
        viewLifecycleOwner.lifecycleScope.launch {
            val picture = try {
                withContext(Dispatchers.IO) {
                    AvatarImages.normalize { resolver.openInputStream(uri) ?: throw FileNotFoundException() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Photos from a cloud album can fail in any way that the other app likes.
                null
            }
            setPhotoLoading(false)
            if (picture == null) toast(getString(R.string.bot_picture_unreadable)) else changePicture(picture)
        }
    }

    /** Saving now would leave the photo out. */
    private fun setPhotoLoading(isLoading: Boolean) = with(binding) {
        listOf(buttonChoosePhoto, buttonRemovePhoto, buttonSave, buttonPing).forEach { it.isEnabled = !isLoading }
    }

    private fun changePicture(picture: ByteArray?) {
        newPicture = picture
        showPicture()
    }

    private fun showPicture() {
        val image = newPicture ?: avatars.getImage(target.id)
        val bitmap = image?.takeIf { it.isNotEmpty() }?.let(AvatarImages::decode)
        val name = binding.connection.editName.text?.toString()?.trim().orEmpty()
        binding.imageBot.showBot(bitmap, name.ifEmpty { WebhookTargetsService.DEFAULT_NAME }, target.id)
        binding.buttonRemovePhoto.isVisible = bitmap != null
    }
    //endregion

    /** The warning stays on screen, and Save asks before it closes the editor. */
    private fun refreshEventWarning() {
        val pairs = selectedDuplicates()
        binding.textEventWarning.isVisible = pairs.isNotEmpty()
        if (pairs.isNotEmpty()) binding.textEventWarning.text = duplicateMessage(pairs)
    }

    private fun selectedDuplicates(): List<Pair<String, String>> =
        WebhookTargetsService.duplicateEventNames(
            eventBoxes.filterValues { it.isChecked }.keys.map { it.value }
        )

    private fun duplicateMessage(pairs: List<Pair<String, String>>): String {
        val names = pairs.joinToString(", and ") { (legacy, modern) ->
            "${boxText(modern)} and ${boxText(legacy)}"
        }
        return getString(R.string.event_both_names, names)
    }

    private fun boxText(value: String): CharSequence =
        eventBoxes.entries.first { it.key.value == value }.value.text

    private fun confirmDuplicates(andThen: () -> Unit) {
        val pairs = selectedDuplicates()
        if (pairs.isEmpty()) {
            if (save()) andThen()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(duplicateMessage(pairs))
            .setPositiveButton(R.string.event_keep_both) { _, _ -> if (save()) andThen() }
            .setNegativeButton(R.string.event_go_back, null)
            .show()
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
            newPicture?.let { picture -> avatars.set(target.id, picture.takeIf { it.isNotEmpty() }) }
            changePicture(null)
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
        confirmDuplicates { startPing() }
    }

    private fun startPing() {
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
        private const val STATE_PICTURE = "picture"
        private val MAX_BODY_RANGE_KB =
            WebhookTarget.MAX_BODY_BYTES_RANGE.run { first / 1024..last / 1024 }

        private val EVENT_LABELS = mapOf(
            WebHookEvent.SmsReceived to R.string.event_sms_received,
            WebHookEvent.MmsDownloaded to R.string.event_mms_downloaded,
            WebHookEvent.MmsReceived to R.string.event_mms_received,
            WebHookEvent.MessageSent to R.string.event_message_sent,
            WebHookEvent.MessageDelivered to R.string.event_message_delivered,
            WebHookEvent.MessageFailed to R.string.event_message_failed,
            WebHookEvent.MessageCancelled to R.string.event_message_cancelled,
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
