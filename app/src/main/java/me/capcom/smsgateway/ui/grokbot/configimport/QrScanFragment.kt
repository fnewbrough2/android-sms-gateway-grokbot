package me.capcom.smsgateway.ui.grokbot.configimport

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import me.capcom.smsgateway.R
import me.capcom.smsgateway.databinding.FragmentQrScanBinding
import me.capcom.smsgateway.modules.gbconfig.QrDecoder
import me.capcom.smsgateway.modules.setup.DeviceSetup
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Reads a config from a QR code. The only screen that uses the camera, and the only one to ask for it. */
class QrScanFragment : Fragment() {
    private var _binding: FragmentQrScanBinding? = null
    private val binding get() = _binding!!

    private val import: ConfigImportViewModel by activityViewModel()
    private val device: DeviceSetup by inject()

    private var controller: LifecycleCameraController? = null
    private lateinit var executor: ExecutorService
    private var hasAsked = false

    /** Both only change on the main thread. */
    private var isPaused = false
    private var handled: Handled? = null

    /** A code that was already shown. It counts again once the camera has looked away from it. */
    private class Handled(val text: String, var seenAt: Long)

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        showCamera()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasAsked = savedInstanceState?.getBoolean(HAS_ASKED) ?: false
        parentFragmentManager.setFragmentResultListener(ConfigImportSheet.RESULT, this) { _, result ->
            if (result.getBoolean(ConfigImportSheet.IS_IMPORTED)) requireActivity().finish()
            handled?.seenAt = SystemClock.elapsedRealtime()
            isPaused = false
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentQrScanBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        executor = Executors.newSingleThreadExecutor()
        // After a rotation the sheet is still open.
        isPaused = import.state.value != ConfigImportViewModel.State.Idle

        binding.buttonAllow.setOnClickListener {
            // Without a rationale Android no longer shows its dialog, and only the settings help.
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) askPermission()
            else device.openAppInfo(requireContext())
        }
        if (!hasPermission() && !hasAsked) askPermission()
    }

    override fun onResume() {
        super.onResume()
        showCamera()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(HAS_ASKED, hasAsked)
    }

    private fun hasPermission() = ContextCompat.checkSelfPermission(
        requireContext(), Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    private fun askPermission() {
        hasAsked = true
        permission.launch(Manifest.permission.CAMERA)
    }

    private fun showCamera() {
        val b = _binding ?: return
        val isAllowed = hasPermission()
        b.groupDenied.isVisible = !isAllowed
        b.camera.isVisible = isAllowed
        b.textHint.isVisible = isAllowed
        if (isAllowed && controller == null) startCamera()
    }

    private fun startCamera() {
        val controller = LifecycleCameraController(requireContext()).also { controller = it }
        controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
        // A full code has 177 modules per side, which needs more than the default of 640 x 480.
        controller.imageAnalysisResolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()
        controller.setImageAnalysisAnalyzer(executor, analyzer())

        controller.initializationFuture.addListener({
            val b = _binding ?: return@addListener
            val camera = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA)
                .find { selector -> runCatching { controller.hasCamera(selector) }.getOrDefault(false) }
            if (camera == null) {
                b.textHint.setText(R.string.scan_no_camera)
                return@addListener
            }
            controller.cameraSelector = camera
            controller.bindToLifecycle(viewLifecycleOwner)
            b.camera.controller = controller
        }, ContextCompat.getMainExecutor(requireContext()))
    }

    private fun analyzer(): ImageAnalysis.Analyzer {
        val decoder = QrDecoder()
        // Reused, because a frame has 2 MB and there are many per second.
        var luma = ByteArray(0)
        return ImageAnalysis.Analyzer { image ->
            val text = image.use {
                val plane = it.planes[0]
                val size = plane.buffer.remaining()
                if (luma.size != size) luma = ByteArray(size)
                plane.buffer.get(luma)
                decoder.decode(luma, it.width, it.height, plane.rowStride)
            }
            if (text != null) view?.post { onCode(text) }
        }
    }

    private fun onCode(text: String) {
        val b = _binding ?: return
        if (isPaused || !isResumed) return

        val now = SystemClock.elapsedRealtime()
        handled?.takeIf { it.text == text && now - it.seenAt < LOOKED_AWAY_MS }?.let {
            it.seenAt = now
            return
        }
        handled = Handled(text, now)

        if (!text.trimStart().startsWith("{")) {
            b.textHint.setText(R.string.scan_other_code)
            return
        }
        b.textHint.setText(R.string.scan_hint)
        isPaused = true
        import.load(text)
        ConfigImportSheet.show(parentFragmentManager)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        controller?.clearImageAnalysisAnalyzer()
        controller?.unbind()
        controller = null
        executor.shutdown()
        _binding = null
    }

    companion object {
        private const val HAS_ASKED = "hasAsked"
        private const val LOOKED_AWAY_MS = 1500L
    }
}
