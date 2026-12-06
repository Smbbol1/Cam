package com.example.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Rational
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import com.example.app.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var camera: Camera? = null

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var isOpticalRedActive = false
    private var isNightVisionActive = false
    private var isTorchEnabled = false
    private var secondsElapsed = 0L

    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            secondsElapsed++
            val mins = secondsElapsed / 60
            val secs = secondsElapsed % 60
            binding.tvTimer.text = String.format(Locale.US, "%02d:%02d", mins, secs)
            timerHandler.postDelayed(this, 1000L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.CAMERA] == true) {
            startCamera()
        } else {
            Toast.makeText(this, "Permiso de camara requerido", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupButtons()
        setupTouchGestures()
        requestRequiredPermissions()
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startCamera() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun setupButtons() {
        binding.btnRecord.setOnClickListener {
            if (activeRecording != null) stopVideoRecording() else startVideoRecording()
        }
        binding.btnPhoto.setOnClickListener { takePhoto() }
        binding.btnPip.setOnClickListener { enterPipWindow() }
        binding.btnOptical.setOnClickListener {
            isOpticalRedActive = !isOpticalRedActive
            if (isOpticalRedActive) isNightVisionActive = false
            updateVisualModes()
        }
        binding.btnNight.setOnClickListener {
            isNightVisionActive = !isNightVisionActive
            if (isNightVisionActive) isOpticalRedActive = false
            updateVisualModes()
            if (activeRecording == null) startCamera()
        }
        binding.btnTorch.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            if (!cam.cameraInfo.hasFlashUnit()) {
                Toast.makeText(this, "Esta lente no tiene flash", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            isTorchEnabled = !isTorchEnabled
            cam.cameraControl.enableTorch(isTorchEnabled)
            binding.btnTorch.alpha = if (isTorchEnabled) 1.0f else 0.75f
        }
        binding.btnSwitchCam.setOnClickListener {
            if (activeRecording != null) {
                Toast.makeText(this, "Deten la grabacion para cambiar de lente", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            isTorchEnabled = false
            startCamera()
        }
        binding.tvZoomBadge.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            val zState = cam.cameraInfo.zoomState.value ?: return@setOnClickListener
            val nextZoom = when {
                zState.zoomRatio < 2.0f && zState.maxZoomRatio >= 2.0f -> 2.0f
                zState.zoomRatio < zState.maxZoomRatio - 0.2f -> zState.maxZoomRatio
                else -> zState.minZoomRatio
            }
            cam.cameraControl.setZoomRatio(nextZoom)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchGestures() {
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val cam = camera ?: return false
                val zState = cam.cameraInfo.zoomState.value ?: return false
                val target = (zState.zoomRatio * detector.scaleFactor)
                    .coerceIn(zState.minZoomRatio, zState.maxZoomRatio)
                cam.cameraControl.setZoomRatio(target)
                return true
            }
        })

        binding.rootContainer.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !scaleDetector.isInProgress) {
                focusAndMeterAt(event.x, event.y)
            }
            true
        }

        binding.btnMaxZoom.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            val zState = cam.cameraInfo.zoomState.value ?: return@setOnClickListener
            val target = if (zState.zoomRatio < zState.maxZoomRatio - 0.1f) {
                zState.maxZoomRatio
            } else {
                zState.minZoomRatio
            }
            cam.cameraControl.setZoomRatio(target)
        }

        binding.seekZoom.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val cam = camera ?: return
                cam.cameraControl.setLinearZoom(progress / 100f)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun focusAndMeterAt(x: Float, y: Float) {
        val cam = camera ?: return
        val point = binding.previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB
        ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()

        cam.cameraControl.startFocusAndMetering(action)

        val half = binding.focusRing.width / 2f
        binding.focusRing.x = x - half
        binding.focusRing.y = y - half
        binding.focusRing.visibility = View.VISIBLE
        binding.focusRing.animate().cancel()
        binding.focusRing.scaleX = 1.25f
        binding.focusRing.scaleY = 1.25f
        binding.focusRing.alpha = 1f
        binding.focusRing.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(180L)
            .withEndAction {
                binding.focusRing.postDelayed({ binding.focusRing.visibility = View.GONE }, 900L)
            }
            .start()
    }

    private fun updateVisualModes() {
        val redVis = if (isOpticalRedActive) View.VISIBLE else View.GONE
        binding.opticalOverlay.visibility = redVis
        binding.tvOpticalHint.visibility = redVis
        binding.btnOptical.text = getString(
            if (isOpticalRedActive) R.string.btn_optical_off else R.string.btn_optical_on
        )
        binding.btnNight.text = getString(
            if (isNightVisionActive) R.string.btn_night_off else R.string.btn_night_on
        )
        if (isNightVisionActive) {
            val bwMatrix = ColorMatrix().apply { setSaturation(0f) }
            val contrast = 1.65f
            val brightness = 42f
            val boostMatrix = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, brightness,
                    0f, contrast, 0f, 0f, brightness,
                    0f, 0f, contrast, 0f, brightness,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            bwMatrix.postConcat(boostMatrix)
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(bwMatrix) }
            binding.previewView.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            binding.previewView.setLayerType(View.LAYER_TYPE_NONE, null)
        }
        applyExposureBoost()
        if (activeRecording == null) {
            when {
                isNightVisionActive -> {
                    binding.tvStatus.text = getString(R.string.status_night)
                    binding.statusDot.setBackgroundColor(getColor(R.color.night_vision_bright))
                }
                isOpticalRedActive -> {
                    binding.tvStatus.text = getString(R.string.status_optical)
                    binding.statusDot.setBackgroundColor(getColor(R.color.optical_red_bright))
                }
                else -> {
                    binding.tvStatus.text = getString(R.string.status_ready)
                    binding.statusDot.setBackgroundColor(getColor(R.color.accent_cyan))
                }
            }
        }
    }

    private fun applyExposureBoost() {
        val cam = camera ?: return
        val range = cam.cameraInfo.exposureState.exposureCompensationRange
        if (range.upper > 0) {
            cam.cameraControl.setExposureCompensationIndex(if (isNightVisionActive) range.upper else 0)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val previewBuilder = Preview.Builder()
            if (isNightVisionActive) {
                Camera2Interop.Extender(previewBuilder).setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    Range(8, 15)
                )
            }
            val preview = previewBuilder.build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD))
                .build()
            videoCapture = VideoCapture.withOutput(recorder)
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, selector, preview, imageCapture, videoCapture)
                camera?.cameraInfo?.zoomState?.observe(this) { zState ->
                    binding.tvZoomBadge.text = String.format(Locale.US, "%.1fx", zState.zoomRatio)
                    binding.seekZoom.progress = (zState.linearZoom * 100f).toInt()
                }
                applyExposureBoost()
            } catch (ex: Exception) {
                Toast.makeText(this, "Error camara: ${ex.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Camtwo_IMG_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Camtwo")
        }
        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values
        ).build()

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@MainActivity, "Foto guardada en Pictures/Camtwo", Toast.LENGTH_SHORT).show()
                }
                override fun onError(exc: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Error foto: ${exc.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun startVideoRecording() {
        val capture = videoCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Camtwo_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Camtwo")
        }
        val options = MediaStoreOutputOptions.Builder(
            contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        val serviceIntent = Intent(this, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
        }
        ContextCompat.startForegroundService(this, serviceIntent)

        var pending = capture.output.prepareRecording(this, options)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    secondsElapsed = 0L
                    binding.tvTimer.text = "00:00"
                    timerHandler.postDelayed(timerRunnable, 1000L)
                    binding.btnRecord.text = getString(R.string.btn_record_stop)
                    binding.tvStatus.text = getString(R.string.status_recording)
                    binding.statusDot.setBackgroundColor(getColor(R.color.accent_red_rec))
                }
                is VideoRecordEvent.Finalize -> {
                    timerHandler.removeCallbacks(timerRunnable)
                    activeRecording = null
                    stopService(Intent(this, RecordingService::class.java))
                    binding.btnRecord.text = getString(R.string.btn_record_start)
                    updateVisualModes()
                    if (!event.hasError()) {
                        Toast.makeText(this, "Video guardado en Movies/Camtwo", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun stopVideoRecording() {
        activeRecording?.stop()
        activeRecording = null
    }

    private fun enterPipWindow() {
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(9, 16))
                .build()
            enterPictureInPictureMode(params)
        } else {
            Toast.makeText(this, "PiP no soportado", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (activeRecording != null) enterPipWindow()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val vis = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
        binding.topHud.visibility = vis
        binding.bottomControlsCard.visibility = vis
    }

    override fun onDestroy() {
        super.onDestroy()
        timerHandler.removeCallbacks(timerRunnable)
        activeRecording?.stop()
        stopService(Intent(this, RecordingService::class.java))
    }
}
