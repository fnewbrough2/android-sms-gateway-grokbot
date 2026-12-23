package me.capcom.smsgateway.ui.grokbot.configsync

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import com.google.android.material.snackbar.Snackbar
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentConfigSyncBinding
import org.koin.androidx.viewmodel.ext.android.viewModel

/** Where the Bot Directory looks for new configs. */
class ConfigSyncFragment : Fragment() {
    private var _binding: FragmentConfigSyncBinding? = null
    private val binding get() = _binding!!

    private val viewModel: ConfigSyncViewModel by viewModel()
    private val folderPicker = ConfigFolderPicker(this) { viewModel }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentConfigSyncBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.buttonFolder.setOnClickListener { folderPicker.open() }
        binding.buttonForgetFolder.setOnClickListener { viewModel.forgetFolder() }

        binding.editUrl.setText(viewModel.url)
        binding.editUrl.doAfterTextChanged { binding.layoutUrl.error = null }
        binding.buttonSaveUrl.setOnClickListener { saveUrl() }

        viewModel.state.observe(viewLifecycleOwner) { state ->
            val isSet = state.folderName != null
            binding.textFolder.text =
                state.folderText(requireContext()) ?: getString(R.string.sync_folder_none)
            binding.buttonFolder.setText(if (isSet) R.string.sync_change_folder else R.string.sync_set_folder)
            binding.buttonForgetFolder.isVisible = isSet
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }

    private fun saveUrl() {
        val text = binding.editUrl.text?.toString().orEmpty()
        val error = viewModel.saveUrl(text)
        binding.layoutUrl.error = error
        if (error != null) return

        val done = if (text.isBlank()) R.string.sync_url_removed else R.string.sync_url_saved
        Snackbar.make(binding.root, done, Snackbar.LENGTH_LONG).show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
