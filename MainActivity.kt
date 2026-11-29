package com.sandtrux.pokecam

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.view.MotionEvent
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import kotlin.math.sqrt

class MainActivity : AppCompatActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var drawer: LinearLayout
    private lateinit var thumbnail: ImageView
    private lateinit var shutterOverlay: View
    private lateinit var saturationLabel: TextView
    private lateinit var zoomLabel: TextView
    private lateinit var focusStackButton: Button
    private lateinit var focusStackStatus: TextView
    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var isFrontCamera = false
    private var currentZoom = 1f
    // Start close to the unprocessed camera image; the optional slider adds strength.
    private var saturation = 1f
    private var highlightReduction = 0f
    private var lastPhoto: Uri? = null
    private var previewWarningShown = false
    private var focusStackEnabled = false
    private var focusStackStep = FocusStackStep.OFF
    private var firstStackJpeg: ByteArray? = null
    private var firstStackRotation = 0
    private var focusStackSettings: ColorSettings? = null
    private val processingExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val motionHandler = Handler(Looper.getMainLooper())
    private var sensorManager: SensorManager? = null
    private var linearAccelerationSensor: Sensor? = null
    private var accelerometerSensor: Sensor? = null
    private var gyroscopeSensor: Sensor? = null
    private var motionSensorsRegistered = false
    private var hasLinearAccelerationSample = false
    private var hasAccelerometerSample = false
    private var hasGyroscopeSample = false
    private var linearAccelerationMagnitude = Float.MAX_VALUE
    private var gyroscopeMagnitude = Float.MAX_VALUE
    private var accelerometerMagnitude = Float.MAX_VALUE
    private var linearAccelerationAtMs = 0L
    private var accelerometerAtMs = 0L
    private var gyroscopeAtMs = 0L
    private val gravityEstimate = FloatArray(3)
    private var gravityInitialized = false
    private var settleStableSinceMs = 0L
    private var settleStartedAtMs = 0L
    private var settleRunnable: Runnable? = null

    private enum class FocusStackStep { OFF, WAIT_FAR, FOCUSING_FAR, WAIT_NEAR, FOCUSING_NEAR, PROCESSING }
    private data class Alignment(val x: Int, val y: Int, val confidence: Float, val localMatches: Int)
    private data class Match(val x: Int, val y: Int, val score: Float, val margin: Float)
    private class UnsafeStackMovementException(message: String) : Exception(message)

    private enum class Mode(val label: String) {
        NATURAL("Natural"), SATURADO("Saturado"), CALIDO("Cálido")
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
        sensorManager = getSystemService(SENSOR_SERVICE) as? SensorManager
        linearAccelerationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        accelerometerSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        gyroscopeSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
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

        // Essential controls stay visible; no drawer or swipe is needed for EV or focus stack.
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
        focusStackButton = smallButton("Todo enfocado") { toggleFocusStack() }.apply {
            contentDescription = "Activar modo Todo enfocado: combina dos fotos con enfoque lejano y cercano"
            minHeight = dp(48)
            textSize = 12f
        }
        val evUp = smallButton("EV +") { changeExposure(1) }.apply {
            contentDescription = "Subir exposición un paso"
            minHeight = dp(48)
        }
        quickControls.addView(evDown, LinearLayout.LayoutParams(0, dp(48), 0.8f).apply { setMargins(dp(2), 0, dp(2), 0) })
        quickControls.addView(focusStackButton, LinearLayout.LayoutParams(0, dp(48), 1.4f).apply { setMargins(dp(2), 0, dp(2), 0) })
        quickControls.addView(evUp, LinearLayout.LayoutParams(0, dp(48), 0.8f).apply { setMargins(dp(2), 0, dp(2), 0) })
        root.addView(quickControls, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(dp(12), dp(68), dp(12), 0)
        })

        focusStackStatus = TextView(this).apply {
            text = "Toca la vista previa para enfocar"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = rounded(0x990C0D10.toInt(), 18)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(focusStackStatus, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(dp(22), dp(124), dp(22), 0)
        })
        previewView.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                handlePreviewTap(event.x, event.y)
                true
            } else true
        }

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

        saturationLabel = TextView(this).apply {
            text = "Intensidad de saturación 100%"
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
                    saturationLabel.text = "Intensidad de saturación $progress%"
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
        updateFocusStackUi()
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
        if (!selectedModes.add(mode)) selectedModes.remove(mode)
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
        if (Mode.NATURAL in selectedModes) {
            sat *= 1.08f
            contrast *= 1.04f
        }
        if (Mode.SATURADO in selectedModes) sat *= saturation
        if (Mode.CALIDO in selectedModes) {
            sat *= 1.06f
            redWarmth += 7f
            greenWarmth += 2f
            blueWarmth -= 4f
        }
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
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setTargetRotation(previewView.display.rotation)
                .build()
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, selector, preview, imageCapture)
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


    private fun toggleFocusStack() {
        if (focusStackStep == FocusStackStep.PROCESSING) {
            Toast.makeText(this, "Estoy combinando las dos tomas; espera un momento.", Toast.LENGTH_SHORT).show()
            return
        }
        focusStackEnabled = !focusStackEnabled
        firstStackJpeg = null
        focusStackSettings = null
        focusStackStep = if (focusStackEnabled) FocusStackStep.WAIT_FAR else FocusStackStep.OFF
        drawer.visibility = View.GONE
        updateFocusStackUi()
    }

    private fun updateFocusStackUi(message: String? = null) {
        if (!::focusStackButton.isInitialized) return
        focusStackButton.text = if (focusStackEnabled) "Todo enfocado · ON" else "Todo enfocado"
        focusStackButton.background = rounded(
            if (focusStackEnabled) 0xFFB77724.toInt() else 0xCC303238.toInt(), 18
        )
        focusStackButton.contentDescription = if (focusStackEnabled)
            "Desactivar modo Todo enfocado" else
            "Activar modo Todo enfocado: combina dos fotos con enfoque lejano y cercano"
        focusStackStatus.text = message ?: when (focusStackStep) {
            FocusStackStep.OFF -> "Toca la vista previa para enfocar"
            FocusStackStep.WAIT_FAR -> "Mantén el encuadre · 1/2 toca un objeto lejano con textura"
            FocusStackStep.FOCUSING_FAR -> "Enfocando el objeto lejano…"
            FocusStackStep.WAIT_NEAR -> "Sin mover el encuadre · 2/2 toca un objeto cercano con textura"
            FocusStackStep.FOCUSING_NEAR -> "Enfocando el objeto cercano…"
            FocusStackStep.PROCESSING -> "Alineando y combinando las dos fotos…"
        }
        focusStackStatus.contentDescription = focusStackStatus.text.toString()
    }

    private fun handlePreviewTap(x: Float, y: Float) {
        when (focusStackStep) {
            FocusStackStep.WAIT_FAR -> focusAndCaptureStackPoint(x, y, far = true)
            FocusStackStep.WAIT_NEAR -> focusAndCaptureStackPoint(x, y, far = false)
            FocusStackStep.FOCUSING_FAR, FocusStackStep.FOCUSING_NEAR, FocusStackStep.PROCESSING -> Unit
            FocusStackStep.OFF -> focusForNormalPhoto(x, y)
        }
    }

    private fun focusForNormalPhoto(x: Float, y: Float) {
        val active = camera ?: return
        try {
            val point = previewView.meteringPointFactory.createPoint(x, y)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
            active.cameraControl.startFocusAndMetering(action)
        } catch (_: Exception) {
            // Some camera implementations do not expose tappable AF regions; the default AF remains available.
        }
    }

    private fun focusAndCaptureStackPoint(x: Float, y: Float, far: Boolean) {
        val expected = if (far) FocusStackStep.WAIT_FAR else FocusStackStep.WAIT_NEAR
        if (focusStackStep != expected) return
        val focusingStep = if (far) FocusStackStep.FOCUSING_FAR else FocusStackStep.FOCUSING_NEAR
        focusStackStep = focusingStep
        updateFocusStackUi()
        val active = camera
        if (active == null) {
            focusStackStep = expected
            updateFocusStackUi("La cámara aún no está lista; vuelve a tocar el punto.")
            return
        }
        try {
            val point = previewView.meteringPointFactory.createPoint(x, y)
            val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                .setAutoCancelDuration(3, TimeUnit.SECONDS).build()
            val future = active.cameraControl.startFocusAndMetering(action)
            future.addListener({
                if (focusStackStep != focusingStep) return@addListener
                val focusSucceeded = try { future.get().isFocusSuccessful } catch (_: Exception) { false }
                if (!focusSucceeded) {
                    Toast.makeText(this, "El teléfono no confirmó el enfoque en ese punto; intentaré capturar con su AF disponible.", Toast.LENGTH_LONG).show()
                }
                awaitDeviceSettle(far, focusingStep)
            }, ContextCompat.getMainExecutor(this))
        } catch (_: Exception) {
            // Unsupported AF metering is handled gracefully: capture using the camera's current/default focus.
            Toast.makeText(this, "Este teléfono no permite elegir ese punto de enfoque; usaré el enfoque disponible.", Toast.LENGTH_LONG).show()
            awaitDeviceSettle(far, focusingStep)
        }
    }

    /** Still-capture settling gate only; it is not optical stabilization or video EIS. */
    private fun awaitDeviceSettle(far: Boolean, focusingStep: FocusStackStep) {
        settleRunnable?.let(motionHandler::removeCallbacks)
        settleStartedAtMs = SystemClock.elapsedRealtime()
        settleStableSinceMs = 0L
        updateFocusStackUi("Enfoque listo · mantén el teléfono quieto…")
        val hasAnyMotionSensor = linearAccelerationSensor != null || accelerometerSensor != null || gyroscopeSensor != null
        if (!hasAnyMotionSensor) {
            val fallback = Runnable {
                settleRunnable = null
                if (focusStackStep == focusingStep) captureFocusStackFrame(far)
            }
            settleRunnable = fallback
            motionHandler.postDelayed(fallback, SENSOR_FALLBACK_SETTLE_MS)
            return
        }
        val check = object : Runnable {
            override fun run() {
                if (focusStackStep != focusingStep) return
                val now = SystemClock.elapsedRealtime()
                val accStable = when {
                    linearAccelerationSensor != null -> hasLinearAccelerationSample && now - linearAccelerationAtMs <= SENSOR_FRESH_MS && linearAccelerationMagnitude <= LINEAR_ACCEL_STABLE_MPS2
                    accelerometerSensor != null -> hasAccelerometerSample && now - accelerometerAtMs <= SENSOR_FRESH_MS && accelerometerMagnitude <= LINEAR_ACCEL_STABLE_MPS2
                    else -> true
                }
                val gyroStable = gyroscopeSensor == null ||
                    (hasGyroscopeSample && now - gyroscopeAtMs <= SENSOR_FRESH_MS && gyroscopeMagnitude <= GYRO_STABLE_RAD_S)
                if (accStable && gyroStable) {
                    if (settleStableSinceMs == 0L) settleStableSinceMs = now
                    if (now - settleStableSinceMs >= STABLE_WINDOW_MS) {
                        settleRunnable = null
                        captureFocusStackFrame(far)
                        return
                    }
                } else {
                    settleStableSinceMs = 0L
                }
                if (now - settleStartedAtMs >= SETTLE_TIMEOUT_MS) {
                    settleRunnable = null
                    focusStackStep = if (far) FocusStackStep.WAIT_FAR else FocusStackStep.WAIT_NEAR
                    updateFocusStackUi("Detecté movimiento. Apoya el teléfono, conserva el encuadre y vuelve a tocar el punto.")
                    return
                }
                motionHandler.postDelayed(this, SETTLE_POLL_MS)
            }
        }
        settleRunnable = check
        motionHandler.post(check)
    }

    private val motionSensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val now = SystemClock.elapsedRealtime()
            when (event.sensor.type) {
                Sensor.TYPE_LINEAR_ACCELERATION -> {
                    linearAccelerationMagnitude = vectorMagnitude(event.values)
                    linearAccelerationAtMs = now
                    hasLinearAccelerationSample = true
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    if (!gravityInitialized) {
                        for (i in 0..2) gravityEstimate[i] = event.values[i]
                        gravityInitialized = true
                        accelerometerMagnitude = 0f
                    } else {
                        val linear = FloatArray(3)
                        for (i in 0..2) {
                            gravityEstimate[i] = 0.88f * gravityEstimate[i] + 0.12f * event.values[i]
                            linear[i] = event.values[i] - gravityEstimate[i]
                        }
                        accelerometerMagnitude = vectorMagnitude(linear)
                    }
                    accelerometerAtMs = now
                    hasAccelerometerSample = true
                }
                Sensor.TYPE_GYROSCOPE -> {
                    gyroscopeMagnitude = vectorMagnitude(event.values)
                    gyroscopeAtMs = now
                    hasGyroscopeSample = true
                }
            }
            val accelMoving = when {
                linearAccelerationSensor != null -> hasLinearAccelerationSample && linearAccelerationMagnitude > LINEAR_ACCEL_STABLE_MPS2
                accelerometerSensor != null -> hasAccelerometerSample && accelerometerMagnitude > LINEAR_ACCEL_STABLE_MPS2
                else -> false
            }
            val gyroMoving = gyroscopeSensor != null && hasGyroscopeSample && gyroscopeMagnitude > GYRO_STABLE_RAD_S
            if ((accelMoving || gyroMoving) &&
                (focusStackStep == FocusStackStep.FOCUSING_FAR || focusStackStep == FocusStackStep.FOCUSING_NEAR)) {
                settleStableSinceMs = 0L
            }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun vectorMagnitude(values: FloatArray): Float =
        if (values.size < 3) Float.MAX_VALUE else sqrt(values[0] * values[0] + values[1] * values[1] + values[2] * values[2])

    private fun registerMotionSensors() {
        if (motionSensorsRegistered) return
        val manager = sensorManager ?: return
        var registered = false
        linearAccelerationSensor?.let { registered = manager.registerListener(motionSensorListener, it, SensorManager.SENSOR_DELAY_GAME) || registered }
        accelerometerSensor?.takeIf { linearAccelerationSensor == null }?.let { registered = manager.registerListener(motionSensorListener, it, SensorManager.SENSOR_DELAY_GAME) || registered }
        gyroscopeSensor?.let { registered = manager.registerListener(motionSensorListener, it, SensorManager.SENSOR_DELAY_GAME) || registered }
        motionSensorsRegistered = registered
    }

    private fun unregisterMotionSensors() {
        if (motionSensorsRegistered) sensorManager?.unregisterListener(motionSensorListener)
        motionSensorsRegistered = false
        settleRunnable?.let(motionHandler::removeCallbacks)
        settleRunnable = null
        if (focusStackStep == FocusStackStep.FOCUSING_FAR || focusStackStep == FocusStackStep.FOCUSING_NEAR) {
            focusStackStep = if (focusStackStep == FocusStackStep.FOCUSING_FAR) FocusStackStep.WAIT_FAR else FocusStackStep.WAIT_NEAR
            if (::focusStackStatus.isInitialized) updateFocusStackUi("Pausa de cámara. Vuelve a tocar el mismo plano para continuar.")
        }
    }

    private fun captureFocusStackFrame(far: Boolean) {
        val capture = imageCapture
        if (capture == null) {
            focusStackStep = if (far) FocusStackStep.WAIT_FAR else FocusStackStep.WAIT_NEAR
            updateFocusStackUi("No se pudo iniciar la cámara; vuelve a tocar el punto.")
            return
        }
        if (far) focusStackSettings = currentColorSettings()
        flashScreen()
        capture.takePicture(cameraExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val capturedRotation = image.imageInfo.rotationDegrees
                val bytes: ByteArray? = try {
                    val buffer = image.planes[0].buffer
                    ByteArray(buffer.remaining()).also { buffer.get(it) }
                } catch (_: Exception) { null } finally { image.close() }
                runOnUiThread {
                    val expected = if (far) FocusStackStep.FOCUSING_FAR else FocusStackStep.FOCUSING_NEAR
                    if (focusStackStep != expected) return@runOnUiThread
                    if (bytes == null) {
                        focusStackStep = if (far) FocusStackStep.WAIT_FAR else FocusStackStep.WAIT_NEAR
                        updateFocusStackUi("No pude leer esa toma. Toca de nuevo el objeto.")
                        return@runOnUiThread
                    }
                    if (far) {
                        firstStackJpeg = bytes
                        firstStackRotation = capturedRotation
                        focusStackStep = FocusStackStep.WAIT_NEAR
                        updateFocusStackUi("Primer plano listo. Sin mover encuadre · toca un objeto cercano con textura.")
                    } else {
                        val first = firstStackJpeg
                        val firstRotation = firstStackRotation
                        val settings = focusStackSettings ?: currentColorSettings()
                        focusStackStep = FocusStackStep.PROCESSING
                        updateFocusStackUi()
                        if (first == null) {
                            focusStackStep = FocusStackStep.WAIT_FAR
                            updateFocusStackUi("Se perdió la primera toma; vuelve a elegir el objeto lejano.")
                        } else {
                            processFocusStack(first, firstRotation, bytes, imageRotation = capturedRotation, settings = settings)
                        }
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    val expected = if (far) FocusStackStep.FOCUSING_FAR else FocusStackStep.FOCUSING_NEAR
                    if (focusStackStep == expected) {
                        focusStackStep = if (far) FocusStackStep.WAIT_FAR else FocusStackStep.WAIT_NEAR
                        updateFocusStackUi("No se pudo tomar la foto; toca otra vez el punto.")
                    }
                }
            }
        })
    }

    private fun processFocusStack(
        farJpeg: ByteArray, farRotation: Int,
        nearJpeg: ByteArray, imageRotation: Int,
        settings: ColorSettings
    ) {
        processingExecutor.execute {
            var far: Bitmap? = null
            var near: Bitmap? = null
            var combined: Bitmap? = null
            try {
                far = decodeStackImage(farJpeg, farRotation)
                near = decodeStackImage(nearJpeg, imageRotation)
                combined = fuseBySharpness(far, near)
                enhance(combined, settings)
                val uri = saveImage(combined)
                runOnUiThread {
                    if (uri != null) {
                        lastPhoto = uri
                        thumbnail.setImageURI(uri)
                        focusStackStep = if (focusStackEnabled) FocusStackStep.WAIT_FAR else FocusStackStep.OFF
                        firstStackJpeg = null
                        focusStackSettings = null
                        updateFocusStackUi(if (focusStackEnabled)
                            "Foto combinada guardada. La nitidez depende del enfoque y la escena; puedes tomar otra o desactivar el modo."
                        else "Foto combinada guardada en Pictures/PokeCam")
                        Toast.makeText(this, "Foto combinada guardada en Pictures/PokeCam", Toast.LENGTH_LONG).show()
                    } else {
                        focusStackStep = if (focusStackEnabled) FocusStackStep.WAIT_FAR else FocusStackStep.OFF
                        firstStackJpeg = null
                        updateFocusStackUi("No se pudo guardar. Intenta de nuevo con dos puntos de enfoque.")
                    }
                }
            } catch (movement: UnsafeStackMovementException) {
                runOnUiThread {
                    focusStackStep = if (focusStackEnabled) FocusStackStep.WAIT_FAR else FocusStackStep.OFF
                    firstStackJpeg = null
                    focusStackSettings = null
                    updateFocusStackUi(movement.message ?: "La cámara se movió demasiado; apóyala e inténtalo de nuevo.")
                    Toast.makeText(this, "No combiné las tomas para evitar una foto con doble contorno.", Toast.LENGTH_LONG).show()
                }
            } catch (_: OutOfMemoryError) {
                runOnUiThread {
                    focusStackStep = if (focusStackEnabled) FocusStackStep.WAIT_FAR else FocusStackStep.OFF
                    firstStackJpeg = null
                    updateFocusStackUi("La memoria no alcanzó para combinar; intenta con otra escena o cierra apps.")
                    Toast.makeText(this, "No alcanzó la memoria para combinar las fotos.", Toast.LENGTH_LONG).show()
                }
            } catch (_: Exception) {
                runOnUiThread {
                    focusStackStep = if (focusStackEnabled) FocusStackStep.WAIT_FAR else FocusStackStep.OFF
                    firstStackJpeg = null
                    updateFocusStackUi("No se pudo combinar. Intenta de nuevo con dos puntos de enfoque.")
                    Toast.makeText(this, "No se pudo procesar la combinación.", Toast.LENGTH_LONG).show()
                }
            } finally {
                far?.recycle()
                near?.recycle()
                combined?.recycle()
            }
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

    private fun decodeStackImage(jpeg: ByteArray, rotation: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IllegalStateException("Imagen vacía")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_STACK_DIMENSION) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        }) ?: throw IllegalStateException("No se pudo decodificar la foto")
        val oriented = if (rotation % 360 == 0) decoded else {
            val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height,
                Matrix().apply { postRotate(rotation.toFloat()) }, true)
            if (rotated !== decoded) decoded.recycle()
            if (rotated.isMutable) rotated else rotated.copy(Bitmap.Config.ARGB_8888, true)
                .also { rotated.recycle() } ?: throw IllegalStateException("No se pudo orientar la foto")
        }
        return cropToPreviewFrame(oriented)
    }

    /** Robust global + tiled normalized-correlation registration. Rejects translation, low confidence,
     * and spatially inconsistent motion (parallax, focus breathing, rotation or moving subjects). */
    private fun estimateAlignment(base: Bitmap, other: Bitmap): Alignment {
        val sampleW = ALIGN_SAMPLE_WIDTH
        val sampleH = maxOf(96, (sampleW.toFloat() * base.height / base.width).toInt())
        val a = Bitmap.createScaledBitmap(base, sampleW, sampleH, true)
        val b = Bitmap.createScaledBitmap(other, sampleW, sampleH, true)
        val pa = IntArray(sampleW * sampleH)
        val pb = IntArray(sampleW * sampleH)
        try {
            a.getPixels(pa, 0, sampleW, 0, 0, sampleW, sampleH)
            b.getPixels(pb, 0, sampleW, 0, 0, sampleW, sampleH)
        } finally {
            if (a !== base) a.recycle()
            if (b !== other) b.recycle()
        }
        val radius = ALIGN_SEARCH_RADIUS
        val global = bestTranslation(pa, pb, sampleW, sampleH, radius, 2, 2, sampleW - 2, sampleH - 2, 2)
        if (global.score < MIN_ALIGNMENT_CORRELATION || global.margin < MIN_ALIGNMENT_MARGIN) {
            throw UnsafeStackMovementException("No pude encontrar suficientes detalles iguales. Fija el encuadre en una escena quieta y vuelve a tomar ambos planos.")
        }
        val minSide = min(base.width, base.height)
        val tooFar = abs(global.x.toFloat() * base.width / sampleW) > minSide * MAX_TRANSLATION_FRACTION ||
            abs(global.y.toFloat() * base.height / sampleH) > minSide * MAX_TRANSLATION_FRACTION
        if (tooFar || abs(global.x) >= radius - 1 || abs(global.y) >= radius - 1) {
            throw UnsafeStackMovementException("El encuadre cambió demasiado entre tomas. Apoya el teléfono, conserva el mismo encuadre y repite los dos enfoques.")
        }
        val cellW = sampleW / 3
        val cellH = sampleH / 3
        var goodLocalMatches = 0
        for (gy in 0..2) for (gx in 0..2) {
            val left = gx * cellW + 3
            val top = gy * cellH + 3
            val right = if (gx == 2) sampleW - 3 else (gx + 1) * cellW - 3
            val bottom = if (gy == 2) sampleH - 3 else (gy + 1) * cellH - 3
            if (right - left < 20 || bottom - top < 20) continue
            val local = bestTranslation(
                pa, pb, sampleW, sampleH, LOCAL_SEARCH_RADIUS,
                left, top, right, bottom, 3,
                global.x - LOCAL_SEARCH_RADIUS, global.x + LOCAL_SEARCH_RADIUS,
                global.y - LOCAL_SEARCH_RADIUS, global.y + LOCAL_SEARCH_RADIUS
            )
            if (local.score >= LOCAL_MIN_CORRELATION && local.margin >= LOCAL_MIN_MARGIN) {
                goodLocalMatches++
                if (abs(local.x - global.x) > LOCAL_MOTION_TOLERANCE || abs(local.y - global.y) > LOCAL_MOTION_TOLERANCE) {
                    throw UnsafeStackMovementException("Los planos no coinciden igual en toda la escena (posible paralaje o cambio de enfoque). No los combiné; fija el teléfono y vuelve a intentarlo.")
                }
            }
        }
        if (goodLocalMatches < MIN_LOCAL_MATCHES) {
            throw UnsafeStackMovementException("La escena cambió o no tiene suficientes detalles comunes para alinearla con seguridad. Repite ambas tomas sin mover el encuadre.")
        }
        return Alignment(
            (global.x.toFloat() * base.width / sampleW).toInt(),
            (global.y.toFloat() * base.height / sampleH).toInt(),
            global.score,
            goodLocalMatches
        )
    }

    private fun bestTranslation(
        a: IntArray, b: IntArray, width: Int, height: Int, radius: Int,
        left: Int, top: Int, right: Int, bottom: Int, step: Int,
        minDx: Int = -radius, maxDx: Int = radius, minDy: Int = -radius, maxDy: Int = radius
    ): Match {
        var bestScore = -2f
        var secondScore = -2f
        var bestX = 0
        var bestY = 0
        for (dy in minDy..maxDy) for (dx in minDx..maxDx) {
            var n = 0L; var sumA = 0L; var sumB = 0L
            var sumAA = 0L; var sumBB = 0L; var sumAB = 0L
            var y = maxOf(top, 1 - dy)
            val yEnd = minOf(bottom, height - 1 - dy)
            while (y < yEnd) {
                var x = maxOf(left, 1 - dx)
                val xEnd = minOf(right, width - 1 - dx)
                while (x < xEnd) {
                    val va = luma(a[y * width + x])
                    val vb = luma(b[(y + dy) * width + x + dx])
                    n++; sumA += va; sumB += vb; sumAA += va.toLong() * va; sumBB += vb.toLong() * vb; sumAB += va.toLong() * vb
                    x += step
                }
                y += step
            }
            if (n < 80) continue
            val cov = n.toDouble() * sumAB - sumA.toDouble() * sumB
            val varA = n.toDouble() * sumAA - sumA.toDouble() * sumA
            val varB = n.toDouble() * sumBB - sumB.toDouble() * sumB
            if (varA <= 1.0 || varB <= 1.0) continue
            val score = (cov / sqrt(varA * varB)).toFloat()
            if (score > bestScore) {
                if (abs(dx - bestX) > 2 || abs(dy - bestY) > 2) secondScore = maxOf(secondScore, bestScore)
                bestScore = score; bestX = dx; bestY = dy
            } else if (abs(dx - bestX) > 2 || abs(dy - bestY) > 2) {
                secondScore = maxOf(secondScore, score)
            }
        }
        return Match(bestX, bestY, bestScore, bestScore - secondScore)
    }

    private fun luma(color: Int): Int = (Color.red(color) * 77 + Color.green(color) * 150 + Color.blue(color) * 29) shr 8

    /** Choose sharp source by a neighborhood focus mask. No per-pixel minimum 8% blur blend. */
    private fun fuseBySharpness(far: Bitmap, near: Bitmap): Bitmap {
        if (far.width != near.width || far.height != near.height) {
            val resized = Bitmap.createScaledBitmap(near, far.width, far.height, true)
            val result = fuseBySharpness(far, resized)
            if (resized !== near) resized.recycle()
            return result
        }
        val width = far.width
        val height = far.height
        val alignment = estimateAlignment(far, near)
        val tile = FOCUS_TILE_SIZE
        val cols = (width + tile - 1) / tile
        val rows = (height + tile - 1) / tile
        val farFocus = focusEnergyMap(far, tile, cols, rows, 0, 0)
        val nearFocus = focusEnergyMap(near, tile, cols, rows, alignment.x, alignment.y)
        val mask = FloatArray(cols * rows)
        for (gy in 0 until rows) for (gx in 0 until cols) {
            val f = farFocus[gy * cols + gx]
            val n = nearFocus[gy * cols + gx]
            val total = f + n + FOCUS_SCORE_EPSILON
            val relative = (f - n) / total
            mask[gy * cols + gx] = when {
                f < FOCUS_MIN_TEXTURE && n < FOCUS_MIN_TEXTURE -> 1f
                relative > FOCUS_DECISION_THRESHOLD -> 1f
                relative < -FOCUS_DECISION_THRESHOLD -> 0f
                else -> 0.5f
            }
        }
        val softMask = smoothFocusMask(mask, cols, rows)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val rowOut = IntArray(width)
        val farRow = IntArray(width)
        val nearRow = IntArray(width)
        for (y in 0 until height) {
            far.getPixels(farRow, 0, width, 0, y, width, 1)
            val sourceY = y + alignment.y
            val validY = sourceY in 0 until height
            if (validY) near.getPixels(nearRow, 0, width, 0, sourceY, width, 1)
            for (x in 0 until width) {
                val sourceX = x + alignment.x
                if (!validY || sourceX !in 0 until width) {
                    rowOut[x] = farRow[x]
                    continue
                }
                val weightFar = softMask[(y / tile).coerceIn(0, rows - 1) * cols + (x / tile).coerceIn(0, cols - 1)]
                if (weightFar >= 0.995f) rowOut[x] = farRow[x]
                else if (weightFar <= 0.005f) rowOut[x] = nearRow[sourceX]
                else {
                    val fp = farRow[x]; val np = nearRow[sourceX]; val wn = 1f - weightFar
                    rowOut[x] = Color.rgb(
                        (Color.red(fp) * weightFar + Color.red(np) * wn).toInt().coerceIn(0, 255),
                        (Color.green(fp) * weightFar + Color.green(np) * wn).toInt().coerceIn(0, 255),
                        (Color.blue(fp) * weightFar + Color.blue(np) * wn).toInt().coerceIn(0, 255)
                    )
                }
            }
            output.setPixels(rowOut, 0, width, 0, y, width, 1)
        }
        return output
    }

    /** Mean Laplacian energy per tile; computed row-wise to keep peak memory bounded. */
    private fun focusEnergyMap(bitmap: Bitmap, tile: Int, cols: Int, rows: Int, offsetX: Int, offsetY: Int): FloatArray {
        val sums = FloatArray(cols * rows)
        val counts = IntArray(cols * rows)
        val width = bitmap.width
        val height = bitmap.height
        val rowA = IntArray(width); val rowB = IntArray(width); val rowC = IntArray(width)
        for (y in 1 until height - 1) {
            bitmap.getPixels(rowA, 0, width, 0, y - 1, width, 1)
            bitmap.getPixels(rowB, 0, width, 0, y, width, 1)
            bitmap.getPixels(rowC, 0, width, 0, y + 1, width, 1)
            val gy = ((y - offsetY) / tile).coerceIn(0, rows - 1)
            for (x in 1 until width - 1) {
                val lap = abs(4 * luma(rowB[x]) - luma(rowB[x - 1]) - luma(rowB[x + 1]) - luma(rowA[x]) - luma(rowC[x]))
                val gx = ((x - offsetX) / tile).coerceIn(0, cols - 1)
                val idx = gy * cols + gx
                sums[idx] += lap.toFloat()
                counts[idx]++
            }
        }
        for (i in sums.indices) if (counts[i] > 0) sums[i] /= counts[i]
        return sums
    }

    private fun smoothFocusMask(input: FloatArray, cols: Int, rows: Int): FloatArray {
        val output = FloatArray(input.size)
        for (y in 0 until rows) for (x in 0 until cols) {
            var sum = 0f; var total = 0f
            for (dy in -1..1) for (dx in -1..1) {
                val xx = x + dx; val yy = y + dy
                if (xx !in 0 until cols || yy !in 0 until rows) continue
                val weight = if (dx == 0 && dy == 0) 4f else if (dx == 0 || dy == 0) 2f else 1f
                sum += input[yy * cols + xx] * weight; total += weight
            }
            output[y * cols + x] = (sum / total).coerceIn(0f, 1f)
        }
        return output
    }

    private fun takePhoto() {
        if (focusStackEnabled) {
            Toast.makeText(this, "Toca un punto de la vista previa para enfocar y tomar cada plano.", Toast.LENGTH_LONG).show()
            return
        }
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
        const val MAX_STACK_DIMENSION = 2048
        const val SENSOR_FALLBACK_SETTLE_MS = 650L
        const val SENSOR_FRESH_MS = 300L
        const val STABLE_WINDOW_MS = 400L
        const val SETTLE_TIMEOUT_MS = 3000L
        const val SETTLE_POLL_MS = 50L
        const val LINEAR_ACCEL_STABLE_MPS2 = 0.18f
        const val GYRO_STABLE_RAD_S = 0.055f
        const val ALIGN_SAMPLE_WIDTH = 160
        const val ALIGN_SEARCH_RADIUS = 28
        const val LOCAL_SEARCH_RADIUS = 5
        const val MIN_ALIGNMENT_CORRELATION = 0.42f
        const val MIN_ALIGNMENT_MARGIN = 0.009f
        const val LOCAL_MIN_CORRELATION = 0.48f
        const val LOCAL_MIN_MARGIN = 0.010f
        const val MIN_LOCAL_MATCHES = 3
        const val LOCAL_MOTION_TOLERANCE = 3
        const val MAX_TRANSLATION_FRACTION = 0.025f
        const val FOCUS_TILE_SIZE = 24
        const val FOCUS_SCORE_EPSILON = 4f
        const val FOCUS_MIN_TEXTURE = 7f
        const val FOCUS_DECISION_THRESHOLD = 0.10f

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


    override fun onResume() {
        super.onResume()
        registerMotionSensors()
    }

    override fun onPause() {
        unregisterMotionSensors()
        super.onPause()
    }

    override fun onDestroy() {
        unregisterMotionSensors()
        super.onDestroy()
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        processingExecutor.shutdown()
    }
}
