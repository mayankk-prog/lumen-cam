package com.sachin.lumina

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.video.Quality
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.sachin.lumina.cam.CamCaps
import com.sachin.lumina.cam.CameraController
import com.sachin.lumina.cam.CaptureOptions
import com.sachin.lumina.cam.Manual
import com.sachin.lumina.cam.Mode
import com.sachin.lumina.cam.StackSpec
import com.sachin.lumina.cam.ZoomPill
import com.sachin.lumina.gl.FilterSurfaceProcessor
import com.sachin.lumina.gl.Look
import com.sachin.lumina.gl.Looks
import com.sachin.lumina.gl.Pipeline
import com.sachin.lumina.gl.StackMode
import com.sachin.lumina.gl.Tweaks
import com.sachin.lumina.ui.ACCENT
import com.sachin.lumina.ui.GridView
import com.sachin.lumina.ui.LevelView
import com.sachin.lumina.ui.ShutterView
import com.sachin.lumina.ui.SliderPanel
import com.sachin.lumina.ui.chip
import com.sachin.lumina.ui.dp
import com.sachin.lumina.ui.hScroll
import com.sachin.lumina.ui.lp
import com.sachin.lumina.ui.roundBg
import com.sachin.lumina.ui.row
import com.sachin.lumina.ui.styleChip
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private enum class Panel { NONE, FILTERS, TUNE, PRO }
    private enum class Burst { OFF, X4, X8, AUTO }

    private lateinit var processor: FilterSurfaceProcessor
    private lateinit var cam: CameraController

    private lateinit var root: FrameLayout
    private lateinit var previewBox: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var grid: GridView
    private lateinit var level: LevelView
    private lateinit var topScroll: View
    private lateinit var bottomStack: LinearLayout
    private lateinit var zoomRow: LinearLayout
    private lateinit var tabRow: LinearLayout
    private lateinit var panelHost: FrameLayout
    private lateinit var modeRow: LinearLayout
    private lateinit var shutter: ShutterView
    private lateinit var thumb: ImageView
    private lateinit var recText: TextView
    private lateinit var countdownText: TextView
    private lateinit var statusText: TextView
    private lateinit var focusRing: View
    private lateinit var flashOverlay: View

    private lateinit var flashChip: TextView
    private lateinit var hdrChip: TextView
    private lateinit var aiChip: TextView
    private lateinit var qualChip: TextView
    private lateinit var timerChip: TextView
    private lateinit var gridChip: TextView
    private lateinit var ratioChip: TextView

    private lateinit var filterPanel: LinearLayout
    private lateinit var tunePanel: SliderPanel
    private lateinit var proPanel: SliderPanel
    private lateinit var intensityText: TextView
    private val lookSwatches = ArrayList<View>()

    private var lookIndex = 1
    private var intensity = 1f
    private var tweaks = Tweaks()
    private var aiOn = true
    private var burst = Burst.AUTO
    private var timerSec = 0
    private var gridOn = false
    private var panel = Panel.FILTERS
    private var lastUri: Uri? = null
    private var processing = false
    private var lastCaps: CamCaps? = null
    private var isoVals: List<Int> = listOf(100)
    private var shutterVals: List<Pair<String, Long>> = listOf(Pair("1/60", 16_666_666L))
    private var minFocus = 0f
    private val ui = Handler(Looper.getMainLooper())
    private val sound = MediaActionSound()
    private var topInset = 0
    private val prefs by lazy { getSharedPreferences("lumina", MODE_PRIVATE) }
    private var bottomInset = 0

    private val awbModes = intArrayOf(
        android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_AUTO,
        android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,
        android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
        android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT,
        android.hardware.camera2.CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT,
    )

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.CAMERA] == true || cameraGranted()) startCamera()
        else Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
    }

    private fun cameraGranted() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        processor = FilterSurfaceProcessor()
        loadPrefs()
        buildUi()
        setContentView(root)
        updateProcessor()
        if (cameraGranted()) startCamera()
        else permLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
    }

    override fun onResume() {
        super.onResume()
        if (::cam.isInitialized) cam.steady.start()
    }

    override fun onPause() {
        super.onPause()
        if (::cam.isInitialized) cam.steady.stop()
        savePrefs()
    }

    private fun loadPrefs() {
        lookIndex = prefs.getInt("look_v2", 1).coerceIn(0, Looks.all.size - 1)
        intensity = prefs.getFloat("intensity", 1f).coerceIn(0f, 1f)
        burst = Burst.values()[prefs.getInt("burst", Burst.AUTO.ordinal).coerceIn(0, Burst.values().size - 1)]
        aiOn = prefs.getBoolean("ai", true)
        gridOn = prefs.getBoolean("grid", false)
    }

    private fun savePrefs() {
        prefs.edit()
            .putInt("look_v2", lookIndex).putFloat("intensity", intensity)
            .putInt("burst", burst.ordinal).putBoolean("ai", aiOn).putBoolean("grid", gridOn)
            .apply()
    }

    // volume keys act as the shutter
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event?.repeatCount == 0) onShutterClick()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacksAndMessages(null)
        if (::cam.isInitialized) cam.release()
        processor.release()
        sound.release()
    }

    private fun startCamera() {
        cam = CameraController(this, previewView, processor)
        cam.onMessage = { toast(it) }
        cam.lowLatency = stackSpec(Mode.PHOTO) != null
        cam.onStatus = { statusText.text = it }
        cam.onReady = { pills ->
            buildZoomPills(pills)
            rebuildModes()
            if (!prefs.getBoolean("raw_checked", false)) {
                prefs.edit().putBoolean("raw_checked", true).apply()
                Toast.makeText(
                    this,
                    if (cam.rawSupported) "Raw sensor access: YES on this phone - ask Claude to build the raw pipeline"
                    else "Raw sensor access: NO on this phone (Samsung doesn't give apps raw here) - JPEG pipeline is the maximum",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        cam.onBound = { caps -> onCameraBound(caps) }
        cam.start()
        pollSensors()
    }

    /** 10x/second: level line follows the tilt, shutter ring turns orange while the phone is shaking. */
    private fun pollSensors() {
        if (!::cam.isInitialized) return
        level.roll = cam.steady.rollDeg
        shutter.shaky = cam.steady.available && cam.steady.level > 0.12f
        ui.postDelayed({ pollSensors() }, 100)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ processing params

    private fun hdrShader(): Boolean {
        return ::cam.isInitialized && cam.hdrOn
    }

    private fun currentParams() = Pipeline.compose(Looks.all[lookIndex], intensity, tweaks, hdrShader())

    private fun updateProcessor() {
        var p = currentParams()
        // Night mode: brighten the LIVE preview so you can see and frame the scene (the saved photo is processed separately)
        if (::cam.isInitialized && cam.mode == Mode.NIGHT) {
            p = p.copy(exposure = p.exposure + 0.7f, shadows = p.shadows + 0.3f, denoise = maxOf(p.denoise, 0.35f))
        }
        processor.params = p
    }

    // ------------------------------------------------------------------ UI construction

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        // preview box (sized to the capture aspect ratio, so grid & focus ring line up exactly)
        previewBox = FrameLayout(this)
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            setBackgroundColor(Color.BLACK)
        }
        grid = GridView(this).apply { visibility = View.GONE }
        previewBox.addView(previewView, FrameLayout.LayoutParams(-1, -1))
        previewBox.addView(grid, FrameLayout.LayoutParams(-1, -1))
        level = LevelView(this).apply { visibility = View.GONE }
        previewBox.addView(level, FrameLayout.LayoutParams(-1, -1))
        root.addView(previewBox, FrameLayout.LayoutParams(-1, -1, Gravity.TOP))
        layoutPreview()
        setupTouch()

        focusRing = View(this).apply {
            background = roundBg(Color.TRANSPARENT, dp(32).toFloat(), ACCENT, dp(2))
            alpha = 0f
        }
        root.addView(focusRing, FrameLayout.LayoutParams(dp(64), dp(64)))

        flashOverlay = View(this).apply { setBackgroundColor(Color.WHITE); alpha = 0f; isClickable = false }
        root.addView(flashOverlay, FrameLayout.LayoutParams(-1, -1))

        // ---- top bar
        val top = row()
        flashChip = chip("⚡ Off")
        hdrChip = chip("HDR")
        aiChip = chip("AI")
        qualChip = chip("✦ Auto")
        timerChip = chip("⏱ Off")
        gridChip = chip("▦ Grid")
        ratioChip = chip("4:3")
        for (c in listOf(flashChip, hdrChip, qualChip, aiChip, timerChip, gridChip, ratioChip)) {
            top.addView(c, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.marginEnd = dp(6) })
        }
        flashChip.setOnClickListener { cycleFlash() }
        hdrChip.setOnClickListener { toggleHdr() }
        qualChip.setOnClickListener {
            burst = when (burst) { Burst.AUTO -> Burst.X4; Burst.X4 -> Burst.X8; Burst.X8 -> Burst.OFF; Burst.OFF -> Burst.AUTO }
            refreshTopBar()
            syncCaptureMode()
            toast(when (burst) {
                Burst.OFF -> "Fast: single shot"
                Burst.AUTO -> "Auto: 3-8 frames depending on how dark it is"
                Burst.X4 -> "HQ: 4 frames stacked (less noise, cleaner shadows)"
                Burst.X8 -> "Max: 8 frames stacked (best in low light, hold steady)"
            })
        }
        aiChip.setOnClickListener { aiOn = !aiOn; refreshTopBar(); toast(if (aiOn) "AI Enhance on (applied to photos)" else "AI Enhance off") }
        timerChip.setOnClickListener { timerSec = when (timerSec) { 0 -> 3; 3 -> 10; else -> 0 }; refreshTopBar() }
        gridChip.setOnClickListener {
            gridOn = !gridOn
            grid.visibility = if (gridOn) View.VISIBLE else View.GONE
            level.visibility = if (gridOn) View.VISIBLE else View.GONE
            refreshTopBar()
        }
        ratioChip.setOnClickListener { cycleRatioOrQuality() }
        top.setPadding(dp(12), 0, dp(12), 0)
        topScroll = hScroll(top)
        root.addView(topScroll, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        recText = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = roundBg(0xCCE53935.toInt(), dp(14).toFloat())
            setPadding(dp(12), dp(4), dp(12), dp(4)); visibility = View.GONE; text = "● 00:00"
        }
        root.addView(recText, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        countdownText = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 96f)
            gravity = Gravity.CENTER; visibility = View.GONE
        }
        root.addView(countdownText, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))

        statusText = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            background = roundBg(0xAA000000.toInt(), dp(14).toFloat())
            setPadding(dp(12), dp(4), dp(12), dp(4)); visibility = View.GONE; text = "Processing…"
        }
        root.addView(statusText, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        // ---- bottom stack
        bottomStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xB3000000.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        zoomRow = row().apply { gravity = Gravity.CENTER }
        bottomStack.addView(zoomRow, lp(-1, -2))

        tabRow = row().apply { gravity = Gravity.CENTER }
        bottomStack.addView(tabRow, lp(-1, -2).also { it.topMargin = dp(6) })

        panelHost = FrameLayout(this)
        buildFilterPanel()
        buildTunePanel()
        proPanel = SliderPanel(this).apply { onChange = { p -> onProChanged(p) } }
        panelHost.addView(filterPanel)
        panelHost.addView(tunePanel)
        panelHost.addView(proPanel)
        bottomStack.addView(panelHost, lp(-1, -2).also { it.topMargin = dp(6) })

        modeRow = row().apply { gravity = Gravity.CENTER }
        bottomStack.addView(hScrollCentered(modeRow), lp(-1, -2).also { it.topMargin = dp(8) })

        val controls = row().apply { gravity = Gravity.CENTER_VERTICAL }
        thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundBg(0x66FFFFFF, dp(26).toFloat())
            clipToOutline = true
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            setOnClickListener { openLast() }
        }
        shutter = ShutterView(this).apply { setOnClickListener { onShutterClick() } }
        val flip = chip("⟲", false, 22f).apply { setOnClickListener { if (::cam.isInitialized) cam.flip() } }
        controls.addView(wrapCenter(thumb, dp(52)), lp(0, dp(80), 1f))
        controls.addView(shutter, lp(dp(80), dp(80)))
        controls.addView(wrapCenter(flip, -2), lp(0, dp(80), 1f))
        bottomStack.addView(controls, lp(-1, -2).also { it.topMargin = dp(6) })
        root.addView(bottomStack, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topInset = bars.top
            bottomInset = bars.bottom
            (topScroll.layoutParams as FrameLayout.LayoutParams).topMargin = bars.top + dp(6)
            topScroll.requestLayout()
            (recText.layoutParams as FrameLayout.LayoutParams).topMargin = bars.top + dp(52)
            (statusText.layoutParams as FrameLayout.LayoutParams).topMargin = bars.top + dp(52)
            bottomStack.setPadding(dp(12), dp(8), dp(12), bars.bottom + dp(8))
            layoutPreview()
            insets
        }

        refreshTopBar()
        grid.visibility = if (gridOn) View.VISIBLE else View.GONE
        level.visibility = if (gridOn) View.VISIBLE else View.GONE
        showPanel(Panel.FILTERS)
        shutter.video = false
    }

    private fun hScrollCentered(content: LinearLayout): View {
        // modes row: centred when it fits, scrollable when not
        content.minimumWidth = resources.displayMetrics.widthPixels - dp(24)
        content.gravity = Gravity.CENTER
        return hScroll(content)
    }

    private fun wrapCenter(v: View, sizePx: Int): FrameLayout {
        val f = FrameLayout(this)
        val w = if (sizePx > 0) sizePx else FrameLayout.LayoutParams.WRAP_CONTENT
        val h = if (sizePx > 0) sizePx else FrameLayout.LayoutParams.WRAP_CONTENT
        f.addView(v, FrameLayout.LayoutParams(w, h, Gravity.CENTER))
        return f
    }

    private fun layoutPreview() {
        val w = resources.displayMetrics.widthPixels
        val video = ::cam.isInitialized && cam.mode == Mode.VIDEO
        val ratio43 = !::cam.isInitialized || cam.ratio43
        val h = if (ratio43 && !video) w * 4 / 3 else w * 16 / 9
        val lpar = previewBox.layoutParams as FrameLayout.LayoutParams
        lpar.width = w
        lpar.height = h
        lpar.topMargin = topInset + dp(52)
        previewBox.layoutParams = lpar
    }

    private fun setupTouch() {
        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                if (::cam.isInitialized) cam.pinchZoom(d.scaleFactor)
                return true
            }
        })
        val tap = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (::cam.isInitialized) {
                    cam.tapFocus(e.x, e.y)
                    showFocusRing(e.x + previewBox.left, e.y + previewBox.top)
                }
                return true
            }
        })
        previewView.setOnTouchListener { _, ev ->
            scale.onTouchEvent(ev)
            if (!scale.isInProgress) tap.onTouchEvent(ev)
            true
        }
    }

    private fun showFocusRing(x: Float, y: Float) {
        focusRing.animate().cancel()
        focusRing.x = x - dp(32)
        focusRing.y = y - dp(32)
        focusRing.scaleX = 1.4f
        focusRing.scaleY = 1.4f
        focusRing.alpha = 1f
        focusRing.animate().scaleX(1f).scaleY(1f).setDuration(180).withEndAction {
            focusRing.animate().alpha(0f).setStartDelay(700).setDuration(300).start()
        }.start()
    }

    // ---- filter panel

    private fun buildFilterPanel() {
        filterPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val strip = row()
        lookSwatches.clear()
        Looks.all.forEachIndexed { i, look -> strip.addView(lookItem(i, look)) }
        filterPanel.addView(hScroll(strip), lp(-1, -2))

        val line = row()
        intensityText = TextView(this).apply {
            setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minWidth = dp(96); text = "Intensity ${(intensity * 100).roundToInt()}%"
        }
        val sb = SeekBar(this).apply {
            max = 100; progress = (intensity * 100).roundToInt()
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    intensity = p / 100f
                    intensityText.text = "Intensity $p%"
                    updateProcessor()
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        line.addView(intensityText, lp(-2, -2))
        line.addView(sb, lp(0, -2, 1f))
        filterPanel.addView(line, lp(-1, -2).also { it.topMargin = dp(4) })
        refreshLooks()
    }

    private fun lookItem(i: Int, look: Look): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }
        val sw = View(this)
        lookSwatches.add(sw)
        col.addView(sw, lp(dp(46), dp(46)))
        val t = TextView(this).apply {
            text = look.name; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER; maxLines = 1
        }
        col.addView(t, lp(dp(66), -2).also { it.topMargin = dp(2) })
        col.setOnClickListener { lookIndex = i; refreshLooks(); updateProcessor() }
        return col
    }

    private fun refreshLooks() {
        Looks.all.forEachIndexed { i, look ->
            val d = GradientDrawable()
            d.shape = GradientDrawable.OVAL
            d.setColor(look.swatch)
            if (i == lookIndex) d.setStroke(dp(3), Color.WHITE) else d.setStroke(dp(1), 0x55FFFFFF)
            lookSwatches[i].background = d
        }
    }

    // ---- tune panel

    private fun buildTunePanel() {
        tunePanel = SliderPanel(this)
        tunePanel.onChange = { p ->
            tweaks = when (p.key) {
                "brightness" -> tweaks.copy(brightness = p.value)
                "contrast" -> tweaks.copy(contrast = p.value)
                "saturation" -> tweaks.copy(saturation = p.value)
                "warmth" -> tweaks.copy(warmth = p.value)
                "sharpness" -> tweaks.copy(sharpness = p.value)
                "vignette" -> tweaks.copy(vignette = p.value)
                "grain" -> tweaks.copy(grain = p.value)
                "blur" -> tweaks.copy(blur = p.value)
                else -> tweaks
            }
            updateProcessor()
        }
        rebuildTune()
    }

    private fun rebuildTune() {
        val list = ArrayList<SliderPanel.Param>()
        if (::cam.isInitialized && cam.mode == Mode.PORTRAIT) {
            list.add(SliderPanel.Param("blur", "Blur", 0f, 1f, 0.7f, tweaks.blur, fmt = { "${(it * 100).roundToInt()}%" }))
        }
        list.add(SliderPanel.Param("brightness", "Brightness", -1f, 1f, 0f, tweaks.brightness, fmt = { "%+.2f".format(it) }))
        list.add(SliderPanel.Param("contrast", "Contrast", 0.6f, 1.4f, 1f, tweaks.contrast, fmt = { "%.2f".format(it) }))
        list.add(SliderPanel.Param("saturation", "Color", 0f, 2f, 1f, tweaks.saturation, fmt = { "%.2f".format(it) }))
        list.add(SliderPanel.Param("warmth", "Warmth", -1f, 1f, 0f, tweaks.warmth, fmt = { "%+.2f".format(it) }))
        list.add(SliderPanel.Param("sharpness", "Sharpness", 0f, 1f, 0f, tweaks.sharpness, fmt = { "${(it * 100).roundToInt()}%" }))
        list.add(SliderPanel.Param("vignette", "Vignette", 0f, 1f, 0f, tweaks.vignette, fmt = { "${(it * 100).roundToInt()}%" }))
        list.add(SliderPanel.Param("grain", "Grain", 0f, 1f, 0f, tweaks.grain, fmt = { "${(it * 100).roundToInt()}%" }))
        tunePanel.setParams(list)
    }

    // ---- pro panel

    private fun onCameraBound(caps: CamCaps?) {
        if (caps != lastCaps) {
            lastCaps = caps
            buildPro(caps)
        }
        refreshTopBar()
        if (::cam.isInitialized) cam.applyManual(currentManual())
    }

    private fun buildPro(caps: CamCaps?) {
        val allIso = listOf(50, 100, 200, 400, 800, 1600, 3200, 6400)
        isoVals = allIso.filter { caps?.isoRange?.contains(it) ?: true }.ifEmpty { listOf(100) }
        val allShutter = listOf(
            Pair("1/4000", 250_000L), Pair("1/2000", 500_000L), Pair("1/1000", 1_000_000L),
            Pair("1/500", 2_000_000L), Pair("1/250", 4_000_000L), Pair("1/125", 8_000_000L),
            Pair("1/60", 16_666_666L), Pair("1/30", 33_333_333L), Pair("1/15", 66_666_666L),
            Pair("1/8", 125_000_000L), Pair("1/4", 250_000_000L), Pair("1/2", 500_000_000L),
            Pair("1s", 1_000_000_000L),
        )
        shutterVals = allShutter.filter { caps?.exposureNs?.contains(it.second) ?: true }
            .ifEmpty { listOf(Pair("1/60", 16_666_666L)) }
        minFocus = caps?.minFocusDiopter ?: 0f

        val isoDef = isoVals.indexOfFirst { it >= 100 }.coerceAtLeast(0)
        val shDef = shutterVals.indexOfFirst { it.second >= 16_000_000L }.coerceAtLeast(0)
        val list = ArrayList<SliderPanel.Param>()
        list.add(SliderPanel.Param(
            "iso", "ISO", 0f, (isoVals.size - 1).toFloat(), isoDef.toFloat(), isoDef.toFloat(),
            steps = isoVals.size - 1, fmt = { isoVals[it.roundToInt().coerceIn(0, isoVals.size - 1)].toString() },
            supportsAuto = true,
        ))
        list.add(SliderPanel.Param(
            "shutter", "Shutter", 0f, (shutterVals.size - 1).toFloat(), shDef.toFloat(), shDef.toFloat(),
            steps = shutterVals.size - 1, fmt = { shutterVals[it.roundToInt().coerceIn(0, shutterVals.size - 1)].first },
            supportsAuto = true,
        ))
        if (minFocus > 0f) {
            list.add(SliderPanel.Param(
                "focus", "Focus", 0f, 1f, 0.2f, 0.2f,
                fmt = { if (it < 0.03f) "∞" else "${(it * 100).roundToInt()}%" }, supportsAuto = true,
            ))
        }
        if (caps != null && caps.evMax > caps.evMin) {
            list.add(SliderPanel.Param(
                "ev", "EV", caps.evMin.toFloat(), caps.evMax.toFloat(), 0f, 0f,
                steps = caps.evMax - caps.evMin, fmt = { "%+.1f".format(it * caps.evStep) },
            ))
        }
        list.add(SliderPanel.Param("wb", "White bal.", 0f, 4f, 0f, 0f,
            choices = listOf("Auto", "Daylight", "Cloudy", "Tungsten", "Fluorescent")))
        proPanel.setParams(list)
    }

    private fun currentManual(): Manual {
        val video = ::cam.isInitialized && cam.mode == Mode.VIDEO
        if (!::cam.isInitialized || cam.mode != Mode.PRO) return Manual(stabilize = video)
        val iso = proPanel.find("iso")
        val sh = proPanel.find("shutter")
        val f = proPanel.find("focus")
        val wb = proPanel.find("wb")
        return Manual(
            manualExposure = iso != null && !iso.auto,
            iso = isoVals[(iso?.value ?: 0f).roundToInt().coerceIn(0, isoVals.size - 1)],
            shutterNs = shutterVals[(sh?.value ?: 0f).roundToInt().coerceIn(0, shutterVals.size - 1)].second,
            manualFocus = f != null && !f.auto,
            focusDiopter = (f?.value ?: 0f) * minFocus,
            awbMode = wb?.let { awbModes[it.value.roundToInt().coerceIn(0, awbModes.size - 1)] },
        )
    }

    private fun onProChanged(p: SliderPanel.Param) {
        when (p.key) {
            "iso", "shutter" -> {
                // ISO and shutter switch to manual together (camera AE is either fully on or fully off)
                proPanel.find("iso")?.auto = p.auto
                proPanel.find("shutter")?.auto = p.auto
                proPanel.refresh()
            }
            "ev" -> cam.setEvIndex(p.value.roundToInt())
        }
        cam.applyManual(currentManual())
    }

    // ------------------------------------------------------------------ panels, modes, chips

    private fun showPanel(p: Panel) {
        panel = p
        filterPanel.visibility = if (p == Panel.FILTERS) View.VISIBLE else View.GONE
        tunePanel.visibility = if (p == Panel.TUNE) View.VISIBLE else View.GONE
        proPanel.visibility = if (p == Panel.PRO) View.VISIBLE else View.GONE
        panelHost.visibility = if (p == Panel.NONE) View.GONE else View.VISIBLE
        rebuildTabs()
    }

    private fun rebuildTabs() {
        tabRow.removeAllViews()
        val pro = ::cam.isInitialized && cam.mode == Mode.PRO
        val tabs = ArrayList<Pair<String, Panel>>()
        tabs.add(Pair("FILTERS", Panel.FILTERS))
        tabs.add(Pair("TUNE", Panel.TUNE))
        if (pro) tabs.add(Pair("MANUAL", Panel.PRO))
        for ((name, p) in tabs) {
            val c = chip(name, panel == p, 12f)
            c.setOnClickListener { showPanel(if (panel == p) Panel.NONE else p) }
            tabRow.addView(c, lp(-2, -2).also { it.marginEnd = dp(6) })
        }
    }

    private fun rebuildModes() {
        modeRow.removeAllViews()
        val modes = ArrayList<Pair<String, Mode>>()
        modes.add(Pair("PHOTO", Mode.PHOTO))
        modes.add(Pair("PORTRAIT", Mode.PORTRAIT))
        modes.add(Pair("NIGHT", Mode.NIGHT))
        modes.add(Pair("PRO", Mode.PRO))
        modes.add(Pair("VIDEO", Mode.VIDEO))
        for ((name, m) in modes) {
            val c = chip(name, ::cam.isInitialized && cam.mode == m, 12f)
            c.setOnClickListener { changeMode(m) }
            modeRow.addView(c, lp(-2, -2).also { it.marginEnd = dp(6) })
        }
    }

    private fun changeMode(m: Mode) {
        if (!::cam.isInitialized || cam.isRecording || cam.mode == m) return
        cam.lowLatency = stackSpec(m) != null
        cam.switchMode(m)
        shutter.video = m == Mode.VIDEO
        if (m == Mode.PRO) showPanel(Panel.PRO)
        else if (panel == Panel.PRO) showPanel(Panel.FILTERS)
        else rebuildTabs()
        rebuildModes()
        rebuildTune()
        layoutPreview()
        refreshTopBar()
        updateProcessor()
        cam.applyManual(currentManual())
    }

    private fun buildZoomPills(pills: List<ZoomPill>) {
        zoomRow.removeAllViews()
        for (p in pills) {
            val c = chip(p.label + "x", false, 12f)
            c.setOnClickListener {
                cam.selectPill(p)
                for (i in 0 until zoomRow.childCount) styleChip(zoomRow.getChildAt(i) as TextView, zoomRow.getChildAt(i) === c)
            }
            zoomRow.addView(c, lp(-2, -2).also { it.marginEnd = dp(6) })
        }
        if (zoomRow.childCount > 0) {
            val idx = pills.indexOfFirst { it.label == "1" }.coerceAtLeast(0)
            styleChip(zoomRow.getChildAt(idx) as TextView, true)
        }
    }

    private fun refreshTopBar() {
        val video = ::cam.isInitialized && cam.mode == Mode.VIDEO
        val flashText = if (video) {
            if (::cam.isInitialized && cam.torchOn) "🔦 On" else "🔦 Off"
        } else when (if (::cam.isInitialized) cam.flashMode else ImageCapture.FLASH_MODE_OFF) {
            ImageCapture.FLASH_MODE_AUTO -> "⚡ Auto"
            ImageCapture.FLASH_MODE_ON -> "⚡ On"
            else -> "⚡ Off"
        }
        flashChip.text = flashText
        hdrChip.visibility = if (video) View.GONE else View.VISIBLE
        aiChip.visibility = if (video) View.GONE else View.VISIBLE
        qualChip.visibility = if (video) View.GONE else View.VISIBLE
        qualChip.text = when (burst) { Burst.OFF -> "✦ Fast"; Burst.AUTO -> "✦ Auto"; Burst.X4 -> "✦ HQ ×4"; Burst.X8 -> "✦ Max ×8" }
        styleChip(qualChip, burst != Burst.OFF)
        timerChip.visibility = if (video) View.GONE else View.VISIBLE
        styleChip(hdrChip, ::cam.isInitialized && cam.hdrOn)
        styleChip(aiChip, aiOn)
        aiChip.text = if (aiOn) "AI ✦" else "AI"
        timerChip.text = if (timerSec == 0) "⏱ Off" else "⏱ ${timerSec}s"
        styleChip(timerChip, timerSec != 0)
        styleChip(gridChip, gridOn)
        if (video) {
            ratioChip.text = when (cam.videoQuality) {
                Quality.UHD -> "4K"
                Quality.HD -> "720p"
                else -> "1080p"
            }
        } else {
            ratioChip.text = if (::cam.isInitialized && !cam.ratio43) "16:9" else "4:3"
        }
    }

    private fun cycleFlash() {
        if (!::cam.isInitialized) return
        if (cam.mode == Mode.VIDEO) {
            cam.setTorch(!cam.torchOn)
        } else {
            val next = when (cam.flashMode) {
                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                else -> ImageCapture.FLASH_MODE_OFF
            }
            cam.setFlash(next)
            syncCaptureMode()
        }
        refreshTopBar()
    }

    private fun toggleHdr() {
        if (!::cam.isInitialized) return
        cam.hdrOn = !cam.hdrOn
        toast(if (cam.hdrOn) "HDR: 3 exposures fused (under / normal / over)" else "HDR off")
        syncCaptureMode()
        refreshTopBar()
        updateProcessor()
    }

    private fun cycleRatioOrQuality() {
        if (!::cam.isInitialized || cam.isRecording) return
        if (cam.mode == Mode.VIDEO) {
            cam.videoQuality = when (cam.videoQuality) {
                Quality.FHD -> Quality.UHD
                Quality.UHD -> Quality.HD
                else -> Quality.FHD
            }
        } else {
            cam.ratio43 = !cam.ratio43
        }
        layoutPreview()
        cam.bind()
        refreshTopBar()
    }

    // ------------------------------------------------------------------ shooting

    private fun onShutterClick() {
        if (!::cam.isInitialized || processing) return
        shutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (cam.mode == Mode.VIDEO) {
            toggleRecording()
            return
        }
        if (timerSec > 0) {
            processing = true   // blocks a second tap while the countdown runs
            countdown(timerSec) { doCapture() }
        } else doCapture()
    }

    private fun countdown(n: Int, done: () -> Unit) {
        if (n <= 0) {
            countdownText.visibility = View.GONE
            done()
            return
        }
        countdownText.visibility = View.VISIBLE
        countdownText.text = n.toString()
        ui.postDelayed({ countdown(n - 1, done) }, 1000)
    }

    private fun doCapture() {
        processing = true
        shutter.busy = true
        val spec = stackSpec()
        statusText.text = if (spec != null) "Hold still…" else "Processing…"
        statusText.visibility = View.VISIBLE
        sound.play(MediaActionSound.SHUTTER_CLICK)
        flashOverlay.alpha = 0.6f
        flashOverlay.animate().alpha(0f).setDuration(180).start()

        val opt = CaptureOptions(
            params = Pipeline.compose(Looks.all[lookIndex], intensity, tweaks, cam.hdrOn && spec?.mode != StackMode.HDR),
            enhance = aiOn && cam.mode != Mode.PRO,
            portrait = cam.mode == Mode.PORTRAIT,
            blur = tweaks.blur,
            mirror = !cam.useBack,
            stack = spec,
            night = cam.mode == Mode.NIGHT,
        )
        cam.capturePhoto(opt) { uri, bmp ->
            processing = false
            shutter.busy = false
            statusText.visibility = View.GONE
            if (uri != null) {
                lastUri = uri
                if (bmp != null) thumb.setImageBitmap(bmp)
            } else {
                toast("Couldn't save the photo")
            }
        }
    }

    /** Which multi-frame technique (if any) this shot should use. */
    private fun stackSpec(m: Mode = cam.mode): StackSpec? {
        if (m == Mode.PRO || m == Mode.VIDEO) return null
        if (cam.useBack && cam.flashMode != ImageCapture.FLASH_MODE_OFF) return null   // flash + burst = bad
        if (m == Mode.NIGHT) return if (cam.nightAvailable) null else StackSpec(8, StackMode.NOISE)
        if (cam.hdrOn) return StackSpec(3, StackMode.HDR)
        return when (burst) {
            Burst.OFF -> null
            Burst.X4 -> StackSpec(4, StackMode.NOISE)
            Burst.X8 -> StackSpec(8, StackMode.NOISE)
            Burst.AUTO -> StackSpec(0, StackMode.NOISE)
        }
    }

    /** Rebind with the fast capture pipeline only when the next shot will be a burst. */
    private fun syncCaptureMode() {
        if (!::cam.isInitialized || cam.isRecording || cam.mode == Mode.VIDEO) return
        val want = stackSpec() != null
        if (want != cam.lowLatency) {
            cam.lowLatency = want
            cam.bind()
        }
    }

    private fun toggleRecording() {
        if (cam.isRecording) {
            cam.stopRecording()
            return
        }
        shutter.recording = true
        recText.visibility = View.VISIBLE
        recText.text = "● 00:00"
        cam.startRecording(
            onTime = { ns ->
                val s = (ns / 1_000_000_000L).toInt()
                recText.text = "● %02d:%02d".format(s / 60, s % 60)
            },
            onFinished = { uri ->
                shutter.recording = false
                recText.visibility = View.GONE
                if (uri != null) {
                    lastUri = uri
                    toast("Video saved")
                    if (Build.VERSION.SDK_INT >= 29) {
                        try {
                            thumb.setImageBitmap(contentResolver.loadThumbnail(uri, Size(192, 192), null))
                        } catch (_: Throwable) {
                        }
                    }
                } else {
                    toast("Recording failed")
                }
            },
        )
    }

    private fun openLast() {
        val u = lastUri
        if (u == null) {
            toast("Nothing captured yet")
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(u, contentResolver.getType(u) ?: "image/*")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (t: Throwable) {
            toast("No gallery app found")
        }
    }
}
