package com.sandtrux.pokecam

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.view.MotionEvent
import android.view.GestureDetector
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.TextureView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

class MainActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var drawer: LinearLayout
    private lateinit var thumbnail: ImageView
    private lateinit var shutterOverlay: View
    private lateinit var saturationLabel: TextView
    private lateinit var zoomLabel: TextView
    private lateinit var focusStatus: TextView
    private lateinit var resolutionButton: Button
    private lateinit var resolutionLabel: TextView
    private lateinit var focusMarkerLayer: FrameLayout
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var isFrontCamera = false
    private var currentZoom = 1f
    private var useHighestResolution = true
    // Start close to the unprocessed camera image; the optional slider adds strength.
    private var saturation = 1f
    private var highlightReduction = 0f
    private var lastPhoto: Uri? = null
    private var previewWarningShown = false
    private var wideAfRequested = false
    private data class FocusPoint(val x: Float, val y: Float)

    private enum class Mode(val label: String) {
        NATURAL("Natural"), VIVO("Vivo suave"), CINE("Cine/Bonito")
    }

    private data class ColorSettings(
        val saturation: Float,
        val contrast: Float,
        val redWarmth: Float,
        val greenWarmth: Float,
        val blueWarmth: Float,
        val highlightReduction: Float
    )

    private val selectedModes = mutableSetOf(Mode.NATURAL)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "Hace falta permiso de cámara.", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildInterface()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun buildInterface() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        focusMarkerLayer = FrameLayout(this).apply { isClickable = false; isFocusable = false }
        root.addView(focusMarkerLayer, FrameLayout.LayoutParams(-1, -1))

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = rounded(0x990C0D10.toInt(), 22)
        }
        val brand = TextView(this).apply {
            text = "POKECAM  ·  Cámara"
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(brand, LinearLayout.LayoutParams(0, dp(42), 1f))
        val settingsButton = smallButton("⚙ Ajustes") { toggleDrawer() }.apply {
            contentDescription = "Abrir ajustes de cámara"
            minHeight = dp(48)
        }
        top.addView(settingsButton, LinearLayout.LayoutParams(-2, dp(48)))
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(dp(12), dp(10), dp(12), 0)
        })

        // Essential controls stay visible; the focus selector never changes shutter behavior.
        val quickControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(4), dp(5), dp(4))
            background = rounded(0xB90C0D10.toInt(), 20)
        }
        val evDown = smallButton("EV −") { changeExposure(-1) }.apply {
            contentDescription = "Bajar exposición un paso"
            minHeight = dp(48)
        }
        val evUp = smallButton("EV +") { changeExposure(1) }.apply {
            contentDescription = "Subir exposición un paso"
            minHeight = dp(48)
        }
        quickControls.addView(evDown, LinearLayout.LayoutParams(0, dp(48), 0.8f).apply { setMargins(dp(2), 0, dp(2), 0) })
        quickControls.addView(evUp, LinearLayout.LayoutParams(0, dp(48), 0.8f).apply { setMargins(dp(2), 0, dp(2), 0) })
        root.addView(quickControls, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(dp(12), dp(68), dp(12), 0)
        })

        focusStatus = TextView(this).apply {
            text = "Un toque: enfoca ese punto. Doble toque: solicita AF amplio (mejor esfuerzo). Después, una sola foto."
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = rounded(0x990C0D10.toInt(), 18)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(focusStatus, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(dp(18), dp(124), dp(18), 0)
        })
        val focusGestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                handleSingleTap(e.x, e.y)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                activateWideAutofocus()
                return true
            }
        })
        previewView.setOnTouchListener { _, event -> focusGestures.onTouchEvent(event); true }

        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = rounded(0xE8191B20.toInt(), 22)
            visibility = View.GONE
            elevation = dp(14).toFloat()
        }

        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        Mode.values().forEach { mode ->
            val button = smallButton(mode.label) { setMode(mode) }
            button.tag = mode
            modeRow.addView(button, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                setMargins(dp(3), 0, dp(3), 0)
            })
        }
        drawer.addView(modeRow, LinearLayout.LayoutParams(-1, dp(44)))

        val resolutionRow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        resolutionButton = smallButton("Resolución: Alta") { 
            useHighestResolution = !useHighestResolution
            resolutionButton.text = if (useHighestResolution) "Resolución: Alta" else "Resolución: Auto"
            bindCamera()
        }.apply {
            textSize = 12f
            contentDescription = "Alternar entre resolución automática y la mayor resolución que admita la cámara"
        }
        resolutionRow.addView(resolutionButton, LinearLayout.LayoutParams(-1, dp(36)))
        resolutionLabel = TextView(this).apply {
            text = "Salida real: consultando cámara…"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
        }
        resolutionRow.addView(resolutionLabel, LinearLayout.LayoutParams(-1, dp(22)))
        drawer.addView(resolutionRow, LinearLayout.LayoutParams(-1, dp(60)))

        saturationLabel = TextView(this).apply {
            text = "Ajuste manual de saturación 100%"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
        }
        drawer.addView(saturationLabel, LinearLayout.LayoutParams(-1, dp(24)))

        val satBar = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    saturation = 1f + progress / 100f * 1.5f
                    saturationLabel.text = "Ajuste manual de saturación $progress%"
                    updatePreviewEffect()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        drawer.addView(satBar, LinearLayout.LayoutParams(-1, dp(34)))

        val highlightLabel = TextView(this).apply {
            text = "Bajar reflejos 0%"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
        }
        drawer.addView(highlightLabel, LinearLayout.LayoutParams(-1, dp(24)))

        val highlightBar = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    highlightReduction = progress / 100f
                    highlightLabel.text = "Bajar reflejos $progress%"
                    updatePreviewEffect()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        drawer.addView(highlightBar, LinearLayout.LayoutParams(-1, dp(34)))

        zoomLabel = TextView(this).apply {
            text = "Zoom 1.0× · máximo 2×"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
        }
        drawer.addView(zoomLabel, LinearLayout.LayoutParams(-1, dp(22)))

        val zoomBar = SeekBar(this).apply {
            max = 100
            progress = 0
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val deviceMax = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f
                    val maxZoom = min(deviceMax, 2f)
                    val ratio = 1f + (maxZoom - 1f) * progress / 100f
                    currentZoom = ratio
                    camera?.cameraControl?.setZoomRatio(ratio)
                    zoomLabel.text = "Zoom %.1f× · máximo 2×".format(Locale.US, ratio)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        drawer.addView(zoomBar, LinearLayout.LayoutParams(-1, dp(32)))

        val exposureRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        exposureRow.addView(smallButton("EV −") { changeExposure(-1) },
            LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        exposureRow.addView(smallButton("EV +") { changeExposure(1) },
            LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
        drawer.addView(exposureRow, LinearLayout.LayoutParams(-1, dp(42)))

        root.addView(drawer, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(12), 0, dp(12), dp(105))
        })

        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(12))
            background = rounded(0xD90C0D10.toInt(), 28)
        }

        thumbnail = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(0xFF35363B.toInt(), 14)
            clipToOutline = true
            setOnClickListener { openLastPhoto() }
            contentDescription = "Abrir última foto"
        }
        dock.addView(thumbnail, LinearLayout.LayoutParams(dp(48), dp(48)))

        dock.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))

        val captureButton = TextView(this).apply {
            text = "●"
            textSize = 30f
            gravity = Gravity.CENTER
            setTextColor(0xFF17181B.toInt())
            background = rounded(Color.WHITE, 50)
            elevation = dp(4).toFloat()
            setOnClickListener { takePhoto() }
            contentDescription = "Tomar foto"
        }
        dock.addView(captureButton, LinearLayout.LayoutParams(dp(68), dp(68)))

        dock.addView(View(this), LinearLayout.LayoutParams(0, dp(1), 1f))

        val flipButton = smallButton("↻") { switchCamera() }
        flipButton.textSize = 24f
        dock.addView(flipButton, LinearLayout.LayoutParams(dp(52), dp(48)))

        root.addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(12), 0, dp(12), dp(10))
        })

        shutterOverlay = View(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            alpha = 1f
            isClickable = false
        }
        root.addView(shutterOverlay, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        updateModeButtons()
        updateFocusStatus()
        updatePreviewEffect()
    }

    private fun rounded(color: Int, radiusDp: Int) =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun smallButton(label: String, action: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.WHITE)
            background = rounded(0xCC303238.toInt(), 18)
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { action() }
        }

    private fun toggleDrawer() {
        drawer.visibility = if (drawer.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun setMode(mode: Mode) {
        selectedModes.clear()
        selectedModes.add(mode)
        updateModeButtons()
        updatePreviewEffect()
    }

    private fun updateModeButtons() {
        if (!::drawer.isInitialized) return
        val row = drawer.getChildAt(0) as? LinearLayout ?: return
        for (i in 0 until row.childCount) {
            val button = row.getChildAt(i) as Button
            val selected = button.tag in selectedModes
            button.background = rounded(
                if (selected) 0xFFB77724.toInt() else 0xCC303238.toInt(),
                18
            )
        }
    }

    private fun currentColorSettings(): ColorSettings {
        var sat = 1f
        var contrast = 1f
        var redWarmth = 0f
        var greenWarmth = 0f
        var blueWarmth = 0f
        when {
            Mode.NATURAL in selectedModes -> {
                // Keep the previous Natural look as the neutral/normal baseline.
                sat = 1.08f
                contrast = 1.04f
            }
            Mode.VIVO in selectedModes -> {
                // Gently richer color, deliberately restrained.
                sat = 1.16f
                contrast = 1.05f
            }
            Mode.CINE in selectedModes -> {
                // A touch more contrast and warm tone without a strong saturation boost.
                sat = 1.10f
                contrast = 1.09f
                redWarmth = 2f
                greenWarmth = 0.5f
                blueWarmth = -1f
            }
        }
        sat *= saturation
        return ColorSettings(sat, contrast, redWarmth, greenWarmth, blueWarmth, highlightReduction)
    }

    private fun updatePreviewEffect() {
        if (!::previewView.isInitialized) return
        val settings = currentColorSettings()
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                val shader = RuntimeShader(PREVIEW_SHADER)
                shader.setFloatUniform("saturation", settings.saturation)
                shader.setFloatUniform("contrast", settings.contrast)
                shader.setFloatUniform("redWarmth", settings.redWarmth / 255f)
                shader.setFloatUniform("greenWarmth", settings.greenWarmth / 255f)
                shader.setFloatUniform("blueWarmth", settings.blueWarmth / 255f)
                shader.setFloatUniform("highlightReduction", settings.highlightReduction)
                val target = previewEffectTarget()
                target.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "input"))
                target.invalidate()
                target.postInvalidateOnAnimation()
                return
            } catch (error: Exception) {
                // Keep the live image usable if this GPU/OS cannot compile the runtime shader.
                applyPreviewColorMatrix(settings)
                warnPreviewOnce("Vista previa en modo compatible; los reflejos pueden diferir. La foto conserva el ajuste completo.")
                return
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            applyPreviewColorMatrix(settings)
            if (settings.highlightReduction > 0f) {
                warnPreviewOnce("En esta versión de Android, bajar reflejos se aplica al guardar; el resto se previsualiza.")
            }
        } else {
            // RenderEffect does not exist before API 31; leave the camera view untouched.
            warnPreviewOnce("Android no permite estos ajustes en vista previa; la foto sí se procesa al tomarla.")
        }
    }

    private fun previewEffectTarget(): View {
        for (index in 0 until previewView.childCount) {
            val child = previewView.getChildAt(index)
            if (child is TextureView) return child
        }
        // CameraX may not have attached its TextureView yet; the parent is a safe fallback.
        return previewView
    }

    private fun applyPreviewColorMatrix(settings: ColorSettings) {
        if (Build.VERSION.SDK_INT < 31) return
        val sat = settings.saturation
        val contrast = settings.contrast
        val invSat = 1f - sat
        val rw = 0.213f
        val gw = 0.715f
        val bw = 0.072f
        val offset = 128f * (1f - contrast)
        val matrix = ColorMatrix(floatArrayOf(
            contrast * (invSat * rw + sat), contrast * (invSat * gw), contrast * (invSat * bw), 0f,
            offset + settings.redWarmth,
            contrast * (invSat * rw), contrast * (invSat * gw + sat), contrast * (invSat * bw), 0f,
            offset + settings.greenWarmth,
            contrast * (invSat * rw), contrast * (invSat * gw), contrast * (invSat * bw + sat), 0f,
            offset + settings.blueWarmth,
            0f, 0f, 0f, 1f, 0f
        ))
        try {
            val target = previewEffectTarget()
            target.setRenderEffect(
                RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix))
            )
            target.invalidate()
            target.postInvalidateOnAnimation()
        } catch (error: Exception) {
            previewEffectTarget().setRenderEffect(null)
            warnPreviewOnce("No se pudo aplicar el color en vivo; la foto sí se procesa al tomarla.")
        }
    }

    private fun warnPreviewOnce(message: String) {
        if (previewWarningShown) return
        previewWarningShown = true
        previewView.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                bindCamera()
            } catch (_: Exception) {
                Toast.makeText(this, "No pude iniciar la cámara.", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        try {
            val selector = if (isFrontCamera) CameraSelector.DEFAULT_FRONT_CAMERA
                else CameraSelector.DEFAULT_BACK_CAMERA
            if (!provider.hasCamera(selector)) {
                isFrontCamera = false
                Toast.makeText(this, "Esa cámara no está disponible.", Toast.LENGTH_SHORT).show()
                return
            }
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setTargetRotation(previewView.display.rotation)
            if (useHighestResolution) {
                // CameraX chooses the highest size advertised as supported by this camera/use case.
                captureBuilder.setResolutionSelector(
                    androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            androidx.camera.core.resolutionselector.ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
                        )
                        .build()
                )
            }
            imageCapture = captureBuilder.build()
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
            updateResolutionLabel()
            currentZoom = 1f
            camera?.cameraControl?.setZoomRatio(1f)
            previewView.post { updatePreviewEffect() }
        } catch (_: Exception) {
            Toast.makeText(this, "Error al cambiar de cámara.", Toast.LENGTH_LONG).show()
        }
    }

    private fun switchCamera() {
        isFrontCamera = !isFrontCamera
        bindCamera()
    }

    private fun changeExposure(delta: Int) {
        val active = camera ?: return
        val state = active.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) {
            Toast.makeText(this, "Este teléfono no permite ajustar EV desde la app.", Toast.LENGTH_SHORT).show()
            return
        }
        val target = (state.exposureCompensationIndex + delta).coerceIn(
            state.exposureCompensationRange.lower,
            state.exposureCompensationRange.upper
        )
        active.cameraControl.setExposureCompensationIndex(target)
    }

    private fun flashScreen() {
        shutterOverlay.animate().cancel()
        shutterOverlay.alpha = 1f
        shutterOverlay.visibility = View.VISIBLE
        shutterOverlay.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            shutterOverlay.animate().alpha(0f).setDuration(380).withEndAction {
                shutterOverlay.visibility = View.GONE
                shutterOverlay.alpha = 1f
            }.start()
        }, 120)
    }


    private fun updateResolutionLabel() {
        val actual = imageCapture?.resolutionInfo?.resolution
        resolutionLabel.text = if (actual != null) {
            val mp = actual.width.toLong() * actual.height.toLong() / 1_000_000.0
            "Salida real: %.1f MP · %d×%d".format(Locale.US, mp, actual.width, actual.height)
        } else {
            "Salida real: tamaño no informado por CameraX"
        }
        resolutionButton.text = if (useHighestResolution) "Resolución: Alta (máxima admitida)" else "Resolución: Auto"
    }

    private fun updateFocusStatus(message: String? = null) {
        if (!::focusStatus.isInitialized) return
        focusStatus.text = message ?: if (wideAfRequested)
            "AF amplio solicitado (mejor esfuerzo). No cambia EV ni brillo; pulsa el disparador para una sola foto."
        else "Un toque enfoca ese punto. Doble toque solicita AF amplio (mejor esfuerzo). No cambia EV. El disparador toma una sola foto."
        focusStatus.contentDescription = focusStatus.text.toString()
    }

    private fun showFocusMarker(point: FocusPoint) {
        focusMarkerLayer.removeAllViews()
        val marker = TextView(this).apply {
            text = "•"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(0xCC1D8FE1.toInt(), 24)
            elevation = dp(6).toFloat()
            contentDescription = "Punto de enfoque seleccionado"
        }
        val size = dp(38)
        val left = (point.x - size / 2f).toInt().coerceIn(0, (focusMarkerLayer.width - size).coerceAtLeast(0))
        val top = (point.y - size / 2f).toInt().coerceIn(0, (focusMarkerLayer.height - size).coerceAtLeast(0))
        focusMarkerLayer.addView(marker, FrameLayout.LayoutParams(size, size).apply {
            leftMargin = left
            topMargin = top
        })
    }

    private fun handleSingleTap(x: Float, y: Float) {
        val active = camera ?: run {
            updateFocusStatus("La cámara todavía está iniciando.")
            return
        }
        wideAfRequested = false
        val point = FocusPoint(x, y)
        showFocusMarker(point)
        startFocusAt(active, point, isWide = false)
    }

    /** A double tap requests the camera's default centered AF region only; it is not all-distance focus. */
    private fun activateWideAutofocus() {
        val active = camera ?: run {
            updateFocusStatus("La cámara todavía está iniciando.")
            return
        }
        wideAfRequested = true
        focusMarkerLayer.removeAllViews()
        try {
            startFocusAt(active, FocusPoint(previewView.width / 2f, previewView.height / 2f), isWide = true)
        } catch (_: Exception) {
            try {
                active.cameraControl.cancelFocusAndMetering()
                updateFocusStatus("AF amplio no está disponible en este teléfono; restablecí el AF automático. No cambia EV ni brillo; una sola foto.")
            } catch (_: Exception) {
                updateFocusStatus("Este teléfono no admite AF amplio; el enfoque y la exposición automática actuales siguen igual. Una sola foto.")
            }
        }
    }

    private fun startFocusAt(active: Camera, point: FocusPoint, isWide: Boolean) {
        try {
            val meteringPoint = if (isWide) {
                previewView.meteringPointFactory.createPoint(point.x, point.y, 1f)
            } else {
                previewView.meteringPointFactory.createPoint(point.x, point.y)
            }
            // AF only: deliberately omit AE/AWB so a focus gesture cannot change exposure or color intensity.
            val action = FocusMeteringAction.Builder(meteringPoint, FocusMeteringAction.FLAG_AF)
                .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
            if (!active.cameraInfo.isFocusMeteringSupported(action)) {
                if (isWide) {
                    active.cameraControl.cancelFocusAndMetering()
                    updateFocusStatus("Este teléfono no admite el AF amplio solicitado; restablecí su AF automático. EV/brillo sin cambios; una sola foto.")
                } else {
                    updateFocusStatus("No se admite AF en ese punto; usaré el enfoque automático disponible. EV/brillo sin cambios.")
                }
                return
            }
            val future = active.cameraControl.startFocusAndMetering(action)
            future.addListener({
                val succeeded = try { future.get().isFocusSuccessful } catch (_: Exception) { false }
                val message = when {
                    isWide && succeeded -> "AF amplio solicitado (mejor esfuerzo); no garantiza nitidez en todas las distancias. EV/brillo sin cambios; una sola foto."
                    isWide -> "El teléfono no confirmó el AF amplio; resultado no garantizado. EV/brillo sin cambios; una sola foto."
                    succeeded -> "Enfoque del punto solicitado. Pulsa el disparador para una sola foto."
                    else -> "El teléfono no confirmó ese enfoque. La exposición no cambió; puedes tomar una sola foto."
                }
                runOnUiThread { if (!isFinishing && !isDestroyed) updateFocusStatus(message) }
            }, ContextCompat.getMainExecutor(this))
        } catch (_: Exception) {
            updateFocusStatus(if (isWide)
                "No se pudo solicitar AF amplio en este teléfono. No cambié EV/brillo; puedes tomar una sola foto con AF disponible."
            else "No se pudo solicitar AF en ese punto. No cambié EV/brillo; puedes tomar una sola foto.")
        }
    }

    /** Crop stills to the exact aspect ratio of the visible PreviewView (FILL_CENTER). */
    private fun cropToPreviewFrame(source: Bitmap): Bitmap {
        val vw = previewView.width
        val vh = previewView.height
        if (vw <= 0 || vh <= 0) return source
        val targetRatio = vw.toFloat() / vh.toFloat()
        val sourceRatio = source.width.toFloat() / source.height.toFloat()
        if (kotlin.math.abs(sourceRatio - targetRatio) < 0.01f) return source
        val cropWidth: Int
        val cropHeight: Int
        if (sourceRatio > targetRatio) {
            cropHeight = source.height
            cropWidth = (source.height * targetRatio).toInt().coerceIn(1, source.width)
        } else {
            cropWidth = source.width
            cropHeight = (source.width / targetRatio).toInt().coerceIn(1, source.height)
        }
        val left = (source.width - cropWidth) / 2
        val top = (source.height - cropHeight) / 2
        val cropped = Bitmap.createBitmap(source, left, top, cropWidth, cropHeight)
        if (cropped !== source) source.recycle()
        return cropped
    }

    private fun takePhoto() {
        val capture = imageCapture ?: run {
            Toast.makeText(this, "La cámara todavía está iniciando.", Toast.LENGTH_SHORT).show()
            return
        }
        flashScreen()
        val photoSettings = currentColorSettings()
        capture.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                var bitmap: Bitmap? = null
                try {
                    val buffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    bitmap = BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.size,
                        BitmapFactory.Options().apply {
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                            inMutable = true
                        }
                    ) ?: throw IllegalStateException("No se pudo leer la imagen")

                    if (image.imageInfo.rotationDegrees != 0) {
                        val matrix = Matrix().apply {
                            postRotate(image.imageInfo.rotationDegrees.toFloat())
                        }
                        val rotated = Bitmap.createBitmap(
                            bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true
                        )
                        if (rotated !== bitmap) bitmap.recycle()
                        bitmap = if (rotated.isMutable) rotated
                            else rotated.copy(Bitmap.Config.ARGB_8888, true)
                                .also { rotated.recycle() }
                                ?: throw IllegalStateException("No se pudo girar la foto")
                    }

                    bitmap = cropToPreviewFrame(bitmap!!)
                    enhance(bitmap!!, photoSettings)
                    val uri = saveImage(bitmap!!)
                    runOnUiThread {
                        if (uri != null) {
                            lastPhoto = uri
                            thumbnail.setImageURI(uri)
                            Toast.makeText(
                                this@MainActivity,
                                "Foto guardada en Pictures/PokeCam",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(this@MainActivity, "No se pudo guardar la foto.", Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (_: Exception) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "No se pudo procesar la foto.", Toast.LENGTH_SHORT).show()
                    }
                } catch (_: OutOfMemoryError) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "La foto es demasiado grande para procesarla.", Toast.LENGTH_LONG).show()
                    }
                } finally {
                    bitmap?.let { if (!it.isRecycled) it.recycle() }
                    image.close()
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "No se pudo tomar la foto.", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    private fun enhance(bitmap: Bitmap, settings: ColorSettings) {
        val sat = settings.saturation
        val contrast = settings.contrast
        val contrastOffset = 128f * (1f - contrast)
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (x in row.indices) {
                val color = row[x]
                val r = Color.red(color).toFloat()
                val g = Color.green(color).toFloat()
                val b = Color.blue(color).toFloat()
                val gray = 0.213f * r + 0.715f * g + 0.072f * b

                val nr = (gray + (r - gray) * sat) * contrast + contrastOffset + settings.redWarmth
                val ng = (gray + (g - gray) * sat) * contrast + contrastOffset + settings.greenWarmth
                var nb = (gray + (b - gray) * sat) * contrast + contrastOffset + settings.blueWarmth

                // Reduce only strong highlights; midtones and shadows stay nearly unchanged.
                val peak = (0.2126f * nr + 0.7152f * ng + 0.0722f * nb).coerceIn(0f, 255f)
                val highlightMask = ((peak - 150f) / 95f).coerceIn(0f, 1f)
                val smoothMask = highlightMask * highlightMask * (3f - 2f * highlightMask)
                val compressedPeak = peak -
                    (peak - 178f).coerceAtLeast(0f) * settings.highlightReduction * smoothMask * 0.78f
                val scale = if (peak > 0.01f) compressedPeak / peak else 1f

                val adjustedRed = (nr * scale).toInt().coerceIn(0, 255)
                val adjustedGreen = (ng * scale).toInt().coerceIn(0, 255)
                val adjustedBlue = (nb * scale).toInt().coerceIn(0, 255)

                row[x] = Color.argb(
                    Color.alpha(color),
                    adjustedRed,
                    adjustedGreen,
                    adjustedBlue
                )
            }
            bitmap.setPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        }
    }

    private fun saveImage(bitmap: Bitmap): Uri? {
        val values = ContentValues().apply {
            put(
                MediaStore.Images.Media.DISPLAY_NAME,
                "PokeCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
            )
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PokeCam")
            }
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        val stream = contentResolver.openOutputStream(uri)
        if (stream == null) {
            contentResolver.delete(uri, null, null)
            return null
        }
        val ok = try {
            stream.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it) }
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            contentResolver.delete(uri, null, null)
            return null
        }
        return uri
    }

    private fun openLastPhoto() {
        val uri = lastPhoto ?: run {
            Toast.makeText(this, "Toma una foto para verla aquí.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: Exception) {
            Toast.makeText(this, "No hay una app para abrir la foto.", Toast.LENGTH_SHORT).show()
        }
    }

    private companion object {
        const val PREVIEW_SHADER = """
            uniform shader input;
            uniform float saturation;
            uniform float contrast;
            uniform float redWarmth;
            uniform float greenWarmth;
            uniform float blueWarmth;
            uniform float highlightReduction;

            half4 main(float2 p) {
                half4 color = input.eval(p);
                float3 rgb = float3(color.r, color.g, color.b);
                float gray = dot(rgb, float3(0.213, 0.715, 0.072));
                rgb = float3(gray) + (rgb - float3(gray)) * saturation;
                rgb = (rgb - float3(0.5)) * contrast + float3(0.5);
                rgb += float3(redWarmth, greenWarmth, blueWarmth);
                float peak = clamp(dot(rgb, float3(0.2126, 0.7152, 0.0722)), 0.0, 1.0);
                float highlightMask = clamp((peak - (150.0 / 255.0)) / (95.0 / 255.0), 0.0, 1.0);
                float smoothMask = highlightMask * highlightMask * (3.0 - 2.0 * highlightMask);
                float compressedPeak = peak - max(peak - (178.0 / 255.0), 0.0) * highlightReduction * smoothMask * 0.78;
                float scale = peak > (0.01 / 255.0) ? compressedPeak / peak : 1.0;
                rgb *= scale;
                return half4(clamp(rgb, 0.0, 1.0), color.a);
            }
        """
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()


    override fun onDestroy() {
        super.onDestroy()
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
    }
}
