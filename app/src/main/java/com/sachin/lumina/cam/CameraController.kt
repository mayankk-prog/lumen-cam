package com.sachin.lumina.cam

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraFilter
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.sachin.lumina.gl.FilterParams
import com.sachin.lumina.gl.FilterSurfaceProcessor
import com.sachin.lumina.gl.LuminaEffect
import com.sachin.lumina.gl.PhotoGl
import com.sachin.lumina.gl.PortraitMask
import com.sachin.lumina.gl.StackMode
import com.sachin.lumina.gl.Stacker
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Mode { PHOTO, PORTRAIT, NIGHT, PRO, VIDEO }

data class Lens(val id: String, val eqFocal: Float, val megapixels: Float)

data class ZoomPill(val label: String, val lensIndex: Int, val zoom: Float)

/** What the sensor can do, used to build the Pro panel. */
data class CamCaps(
    val isoRange: IntRange?,
    val exposureNs: LongRange?,
    val minFocusDiopter: Float,
    val evMin: Int,
    val evMax: Int,
    val evStep: Float,
)

data class Manual(
    val manualExposure: Boolean = false,
    val iso: Int = 100,
    val shutterNs: Long = 16_666_666L,
    val manualFocus: Boolean = false,
    val focusDiopter: Float = 0f,
    val awbMode: Int? = null,
    val stabilize: Boolean = false,
)

class StackSpec(val frames: Int, val mode: StackMode)

class CaptureOptions(
    val params: FilterParams,
    val enhance: Boolean,
    val portrait: Boolean,
    val blur: Float,
    val mirror: Boolean,
    val stack: StackSpec? = null,
    val night: Boolean = false,
)

@OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
class CameraController(
    private val activity: ComponentActivity,
    private val previewView: PreviewView,
    private val processor: FilterSurfaceProcessor,
) {
    private val mainExecutor = ContextCompat.getMainExecutor(activity)
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val segmenter by lazy { PortraitSegmenter() }
    val steady = Steadiness(activity)

    var mode = Mode.PHOTO
    var useBack = true
    var hdrOn = false
    var ratio43 = true
    var flashMode = ImageCapture.FLASH_MODE_OFF
    var torchOn = false
    var videoQuality: Quality = Quality.FHD
    /** Burst/HDR shots use the fast capture pipeline (less per-frame processing = quicker, and stacking does its own noise reduction). */
    var lowLatency = false

    private var provider: ProcessCameraProvider? = null
    private var extMgr: ExtensionsManager? = null
    var camera: Camera? = null
        private set
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var manual = Manual()

    var lenses: List<Lens> = emptyList()
        private set
    private var lensIndex = 0
    private var pendingZoom = 1f

    var nightAvailable = false
        private set
    var hdrExtAvailable = false
        private set
    var liveFiltersActive = false
        private set

    /** True when the back camera lets apps read raw sensor data (needed for raw merging / super-resolution). */
    var rawSupported = false
        private set

    val isRecording: Boolean get() = recording != null

    var onReady: ((pills: List<ZoomPill>) -> Unit)? = null
    var onBound: ((caps: CamCaps?) -> Unit)? = null
    var onMessage: ((String) -> Unit)? = null

    // ---------------------------------------------------------------- startup

    fun start() {
        steady.start()
        val f = ProcessCameraProvider.getInstance(activity)
        f.addListener({
            val p = f.get()
            provider = p
            val ef = ExtensionsManager.getInstanceAsync(activity, p)
            ef.addListener({
                extMgr = try { ef.get() } catch (t: Throwable) { Log.w(TAG, "extensions unavailable", t); null }
                discover(p)
                onReady?.invoke(buildPills())
                bind()
            }, mainExecutor)
        }, mainExecutor)
    }

    private fun discover(p: ProcessCameraProvider) {
        try {
            val found = ArrayList<Lens>()
            for (info in p.availableCameraInfos) {
                if (info.lensFacing != CameraSelector.LENS_FACING_BACK) continue
                val c2 = Camera2CameraInfo.from(info)
                val focal = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
                val sensor = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: continue
                val px = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE) ?: continue
                val mp = px.width * px.height / 1_000_000f
                if (mp < 5f) continue   // skip 2 MP macro / depth sensors
                val eq = focal * 43.27f / hypot(sensor.width, sensor.height)
                found.add(Lens(c2.cameraId, eq, mp))
            }
            lenses = found.sortedBy { it.eqFocal }
            rawSupported = p.availableCameraInfos.any { info ->
                info.lensFacing == CameraSelector.LENS_FACING_BACK && try {
                    Camera2CameraInfo.from(info)
                        .getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                        ?.contains(android.hardware.camera2.CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true
                } catch (t: Throwable) { false }
            }
            Log.i(TAG, "raw capability: $rawSupported")
            val main = lenses.maxByOrNull { it.megapixels }
            lensIndex = lenses.indexOf(main).coerceAtLeast(0)
        } catch (t: Throwable) {
            Log.w(TAG, "lens discovery failed", t)
            lenses = emptyList()
        }
        val base = CameraSelector.DEFAULT_BACK_CAMERA
        val m = extMgr
        nightAvailable = m != null && safe { m.isExtensionAvailable(base, ExtensionMode.NIGHT) }
        hdrExtAvailable = m != null && safe { m.isExtensionAvailable(base, ExtensionMode.HDR) }
    }

    private inline fun safe(block: () -> Boolean): Boolean = try { block() } catch (t: Throwable) { false }

    private fun buildPills(): List<ZoomPill> {
        if (lenses.isEmpty()) return listOf(ZoomPill("1", 0, 1f), ZoomPill("2", 0, 2f))
        val mainEq = lenses[lensIndex].eqFocal
        val pills = ArrayList<ZoomPill>()
        lenses.forEachIndexed { i, l ->
            val ratio = l.eqFocal / mainEq
            val label = if (ratio < 0.95f) "%.1f".format(ratio).removeSuffix(".0").trimStart('0')
            else "%.0f".format(ratio)
            pills.add(ZoomPill(label.ifEmpty { "0.5" }, i, 1f))
        }
        val hasTele = lenses.any { it.eqFocal / mainEq > 1.8f }
        if (!hasTele) pills.add(ZoomPill("2", lensIndex, 2f))
        return pills.distinctBy { it.label }
    }

    // ---------------------------------------------------------------- binding

    private fun wantedExtension(): Int = when {
        !useBack -> ExtensionMode.NONE
        mode == Mode.NIGHT && nightAvailable -> ExtensionMode.NIGHT
        else -> ExtensionMode.NONE
    }

    private fun lensSelector(): CameraSelector {
        if (!useBack) return CameraSelector.DEFAULT_FRONT_CAMERA
        val l = lenses.getOrNull(lensIndex) ?: return CameraSelector.DEFAULT_BACK_CAMERA
        return CameraSelector.Builder()
            .requireLensFacing(CameraSelector.LENS_FACING_BACK)
            .addCameraFilter(CameraFilter { infos: List<CameraInfo> ->
                val hit = infos.filter { Camera2CameraInfo.from(it).cameraId == l.id }
                if (hit.isEmpty()) infos else hit
            })
            .build()
    }

    fun bind() {
        val p = provider ?: return
        if (recording != null) return
        p.unbindAll()
        val ext = wantedExtension()
        val attempts = listOf(Pair(ext, ext == ExtensionMode.NONE), Pair(ext, false), Pair(ExtensionMode.NONE, false)).distinct()
        var ok = false
        for ((e, effect) in attempts) {
            try {
                doBind(p, e, effect)
                ok = true
                break
            } catch (t: Throwable) {
                Log.w(TAG, "bind attempt failed (ext=$e effect=$effect)", t)
                try { p.unbindAll() } catch (_: Throwable) {}
            }
        }
        if (!ok) onMessage?.invoke("Couldn't start the camera")
    }

    private fun doBind(p: ProcessCameraProvider, ext: Int, withEffect: Boolean) {
        var selector = if (ext != ExtensionMode.NONE) {
            if (useBack) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        } else lensSelector()
        if (ext != ExtensionMode.NONE) {
            selector = extMgr!!.getExtensionEnabledCameraSelector(selector, ext)
        }

        val isVideo = mode == Mode.VIDEO
        val aspect = if (ratio43 && !isVideo) AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        else AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY

        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
            .build()

        val group = UseCaseGroup.Builder().addUseCase(preview)
        if (isVideo) {
            val recorder = Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.fromOrderedList(
                        listOf(videoQuality, Quality.FHD, Quality.HD),
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                    )
                )
                .build()
            val vc = VideoCapture.withOutput(recorder)
            videoCapture = vc
            imageCapture = null
            group.addUseCase(vc)
        } else {
            val target = if (ratio43) Size(4000, 3000) else Size(4000, 2250)
            val ic = ImageCapture.Builder()
                .setCaptureMode(if (lowLatency) ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(flashMode)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(aspect)
                        .setResolutionStrategy(
                            ResolutionStrategy(target, ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                        )
                        .build()
                )
                .build()
            imageCapture = ic
            videoCapture = null
            group.addUseCase(ic)
        }
        if (withEffect) {
            val targets = if (isVideo) CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE else CameraEffect.PREVIEW
            group.addEffect(LuminaEffect(targets, processor))
        }
        liveFiltersActive = withEffect

        preview.setSurfaceProvider(previewView.surfaceProvider)
        val cam = p.bindToLifecycle(activity, selector, group.build())
        camera = cam

        if (pendingZoom != 1f) cam.cameraControl.setZoomRatio(pendingZoom)
        applyManual(manual)
        if (isVideo) cam.cameraControl.enableTorch(torchOn)
        onBound?.invoke(readCaps(cam))
    }

    private fun readCaps(cam: Camera): CamCaps? = try {
        val c2 = Camera2CameraInfo.from(cam.cameraInfo)
        val iso = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val exp = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val focus = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val es = cam.cameraInfo.exposureState
        CamCaps(
            isoRange = iso?.let { it.lower..it.upper },
            exposureNs = exp?.let { it.lower..it.upper },
            minFocusDiopter = focus,
            evMin = es.exposureCompensationRange.lower,
            evMax = es.exposureCompensationRange.upper,
            evStep = es.exposureCompensationStep.toFloat(),
        )
    } catch (t: Throwable) {
        Log.w(TAG, "caps unavailable", t)
        null
    }

    // ---------------------------------------------------------------- live controls

    fun selectPill(p: ZoomPill) {
        pendingZoom = p.zoom
        if (useBack && p.lensIndex != lensIndex && p.lensIndex in lenses.indices) {
            lensIndex = p.lensIndex
            bind()
        } else {
            camera?.cameraControl?.setZoomRatio(p.zoom)
        }
    }

    fun flip() {
        useBack = !useBack
        pendingZoom = 1f
        bind()
    }

    fun setMode(m: Mode) {
        if (recording != null) return
        mode = m
        if (m != Mode.PRO) manual = Manual(awbMode = null)
        bind()
    }

    fun currentZoom(): Float = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f

    fun pinchZoom(scale: Float) {
        val c = camera ?: return
        val zs = c.cameraInfo.zoomState.value ?: return
        val z = (zs.zoomRatio * scale).coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
        pendingZoom = z
        c.cameraControl.setZoomRatio(z)
    }

    fun tapFocus(x: Float, y: Float) {
        val c = camera ?: return
        try {
            val pt = previewView.meteringPointFactory.createPoint(x, y)
            c.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(pt).build())
        } catch (t: Throwable) {
            Log.w(TAG, "focus failed", t)
        }
    }

    fun setEvIndex(i: Int) { camera?.cameraControl?.setExposureCompensationIndex(i) }

    fun setFlash(modeConst: Int) {
        flashMode = modeConst
        imageCapture?.flashMode = modeConst
    }

    fun setTorch(on: Boolean) {
        torchOn = on
        camera?.cameraControl?.enableTorch(on)
    }

    /** Pro mode: manual ISO / shutter / focus / white balance, sent straight to the camera HAL via Camera2. */
    fun applyManual(m: Manual) {
        manual = m
        val cam = camera ?: return
        try {
            val c2 = Camera2CameraControl.from(cam.cameraControl)
            val b = CaptureRequestOptions.Builder()
            if (m.manualExposure) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, m.iso)
                b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, m.shutterNs)
            }
            if (m.manualFocus) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, m.focusDiopter)
            }
            m.awbMode?.let { b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, it) }
            if (m.stabilize) {
                b.setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON,
                )
                b.setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON,
                )
            }
            c2.setCaptureRequestOptions(b.build())
        } catch (t: Throwable) {
            Log.w(TAG, "manual controls failed", t)
        }
    }

    // ---------------------------------------------------------------- photo

    var onStatus: ((String) -> Unit)? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun capturePhoto(opt: CaptureOptions, done: (Uri?, Bitmap?) -> Unit) {
        val ic = imageCapture
        if (ic == null) { done(null, null); return }
        val spec = opt.stack
        if (spec == null) captureSingle(ic, opt, done) else captureSequence(ic, opt, spec, done)
    }

    private fun takeJpeg(ic: ImageCapture, cb: (ByteArray?, Int) -> Unit) {
        ic.takePicture(ioExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                var bytes: ByteArray? = null
                var rot = 0
                try {
                    rot = image.imageInfo.rotationDegrees
                    val buf = image.planes[0].buffer
                    val arr = ByteArray(buf.remaining())
                    buf.get(arr)
                    bytes = arr
                } catch (t: Throwable) {
                    Log.e(TAG, "reading frame failed", t)
                } finally {
                    try { image.close() } catch (_: Throwable) {}
                }
                cb(bytes, rot)
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e(TAG, "capture failed", exception)
                cb(null, 0)
            }
        })
    }

    private fun captureSingle(ic: ImageCapture, opt: CaptureOptions, done: (Uri?, Bitmap?) -> Unit) {
        takeJpeg(ic) { bytes, rot ->
            var result: Pair<Uri?, Bitmap?> = Pair(null, null)
            try {
                if (bytes != null) {
                    val bmp = decode(bytes)
                    if (bmp != null) result = finishPhoto(bmp, rot, opt, false, isoOf(bytes))
                }
            } catch (t: Throwable) {
                Log.e(TAG, "photo processing failed", t)
            }
            mainExecutor.execute { done(result.first, result.second) }
        }
    }

    /**
     * Night photography, built like the flagship night modes:
     *  - frame count follows how dark it is (8-14 frames)
     *  - phone on a tripod / table -> long-exposure mode: fewer ISO, longer shutter, 10 frames stacked
     *  - lamps are protected (highlight roll-off) while shadows are lifted, and street-light colour casts are corrected harder
     */
    private fun captureNight(ic: ImageCapture, opt: CaptureOptions, done: (Uri?, Bitmap?) -> Unit) {
        val cam = camera
        val frames = ArrayList<ByteArray>()
        var rotation = 0
        var total = 8
        var tripod = false
        var manualOn = false
        mainExecutor.execute { onStatus?.invoke("Night: hold still…") }

        fun restore() {
            if (manualOn && cam != null) {
                try {
                    Camera2CameraControl.from(cam.cameraControl).clearCaptureRequestOptions()
                } catch (t: Throwable) {
                    Log.w(TAG, "restore after night failed", t)
                }
                manualOn = false
                applyManual(manual)
            }
        }

        fun complete() {
            restore()
            mainExecutor.execute { onStatus?.invoke("Processing…") }
            var result: Pair<Uri?, Bitmap?> = Pair(null, null)
            try {
                if (frames.isNotEmpty()) {
                    val merged = if (frames.size >= 2) Stacker.stack(frames, StackMode.NOISE) else null
                    val bmp = merged ?: decode(frames[frames.size / 2])
                    if (bmp != null) result = finishPhoto(bmp, rotation, opt, merged != null, isoOf(frames[0]), 0f)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "night processing failed", t)
            }
            mainExecutor.execute { done(result.first, result.second) }
        }

        /** Same amount of light, but a longer shutter and a lower ISO (cleaner). False when the camera can't do it. */
        fun enterTripod(first: ByteArray): Boolean {
            if (cam == null) return false
            val ex = try {
                android.media.ExifInterface(java.io.ByteArrayInputStream(first))
            } catch (t: Throwable) {
                return false
            }
            val tAuto = ex.getAttributeDouble(android.media.ExifInterface.TAG_EXPOSURE_TIME, 0.0)
            val isoAuto = ex.getAttributeInt(android.media.ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
            if (tAuto <= 0.0 || isoAuto <= 0) return false
            val info = Camera2CameraInfo.from(cam.cameraInfo)
            val tr = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: return false
            val ir = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: return false
            val light = isoAuto * tAuto                                   // how much light auto-exposure decided on
            val wantSec = max(tAuto, min(0.8, tr.upper / 1e9))
            val iso = (light / wantSec).roundToInt().coerceIn(ir.lower, ir.upper)
            val sec = light / iso                                         // keep the brightness the same
            if (sec < tAuto * 1.3) return false
            val ns = (sec * 1e9).toLong().coerceIn(tr.lower, tr.upper)
            val b = CaptureRequestOptions.Builder()
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, ns)
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(b.build())
            manualOn = true
            return true
        }

        fun next(i: Int) {
            if (i >= total) { complete(); return }
            whenSteady(0) {
                takeJpeg(ic) { bytes, rot ->
                    if (bytes == null) { complete(); return@takeJpeg }
                    // phone picked up or bumped during a long exposure: that frame is blurred, so stop collecting
                    if (tripod && steady.available && steady.level > 0.15f) { complete(); return@takeJpeg }
                    frames.add(bytes)
                    rotation = rot
                    if (i == 0) {
                        if (steady.available && steady.level < 0.025f && enterTripod(bytes)) {
                            tripod = true
                            total = 10
                            mainExecutor.execute { onStatus?.invoke("Night: tripod mode, long exposure…") }
                            mainHandler.postDelayed({ next(1) }, 450)   // let the new exposure take effect
                            return@takeJpeg
                        }
                        val iso0 = isoOf(bytes)
                        total = when {
                            iso0 >= 2500 -> 14
                            iso0 >= 1250 -> 12
                            iso0 >= 600 -> 10
                            else -> 8
                        }
                    }
                    next(i + 1)
                }
            }
        }
        next(0)
    }

    /** Several frames (same exposure for noise stacking, or an under/normal/over bracket for HDR), merged into one. */
    private fun captureSequence(ic: ImageCapture, opt: CaptureOptions, spec: StackSpec, done: (Uri?, Bitmap?) -> Unit) {
        if (opt.night && spec.mode == StackMode.NOISE) { captureNight(ic, opt, done); return }
        val cam = camera
        var bracket: IntArray? = null
        if (spec.mode == StackMode.HDR) {
            if (cam != null) {
                val es = cam.cameraInfo.exposureState
                val step = es.exposureCompensationStep.toFloat()
                if (es.isExposureCompensationSupported && step > 0f) {
                    val k = (2f / step).roundToInt().coerceAtLeast(1)
                    val lo = (-k).coerceAtLeast(es.exposureCompensationRange.lower)
                    val hi = k.coerceAtMost(es.exposureCompensationRange.upper)
                    if (lo < 0 && hi > 0) bracket = intArrayOf(lo, 0, hi)
                }
            }
            if (bracket == null) {            // this camera can't bracket: fall back to a normal shot
                captureSingle(ic, opt, done)
                return
            }
        }
        val ev = bracket

        // "Expose to the right" burst (the HDR+ trick): shoot noise-stack frames slightly under-exposed so highlights
        // never clip, then let the merge clean the shadows and lift them back in processing.
        var biasIdx = 0
        var biasStops = 0f
        if (spec.mode == StackMode.NOISE && !opt.night && cam != null) {
            val es = cam.cameraInfo.exposureState
            val st = es.exposureCompensationStep.toFloat()
            if (es.isExposureCompensationSupported && st > 0f) {
                val k = (0.67f / st).roundToInt().coerceAtLeast(1)
                val idx = (-k).coerceAtLeast(es.exposureCompensationRange.lower)
                if (idx < 0) { biasIdx = idx; biasStops = -idx * st }
            }
        }
        var total = if (ev != null) ev.size else if (spec.frames > 0) spec.frames else 4
        val auto = ev == null && spec.frames == 0
        val frames = ArrayList<ByteArray>()
        var rotation = 0
        mainExecutor.execute { onStatus?.invoke("Hold still…") }

        fun complete() {
            if (cam != null && (ev != null || biasIdx != 0)) cam.cameraControl.setExposureCompensationIndex(0)
            mainExecutor.execute { onStatus?.invoke("Processing…") }
            var result: Pair<Uri?, Bitmap?> = Pair(null, null)
            try {
                if (frames.isNotEmpty()) {
                    val merged = if (frames.size >= 2) Stacker.stack(frames, spec.mode) else null
                    val bmp = merged ?: decode(frames[frames.size / 2])
                    if (bmp != null) result = finishPhoto(bmp, rotation, opt, merged != null, isoOf(frames[0]), biasStops)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "stack processing failed", t)
            }
            mainExecutor.execute { done(result.first, result.second) }
        }

        fun next(i: Int) {
            if (i >= total) { complete(); return }
            val shoot = {
              whenSteady(0) {
                takeJpeg(ic) { bytes, rot ->
                    if (bytes == null) {
                        complete()
                    } else {
                        frames.add(bytes)
                        rotation = rot
                        if (auto && frames.size == 1) total = framesForScene(bytes)
                        next(i + 1)
                    }
                }
              }
            }
            if (ev != null && cam != null) {
                cam.cameraControl.setExposureCompensationIndex(ev[i])
                mainHandler.postDelayed({ shoot() }, 380)   // let auto-exposure settle on the new EV
            } else {
                shoot()
            }
        }
        if (biasIdx != 0 && cam != null) {
            cam.cameraControl.setExposureCompensationIndex(biasIdx)
            mainHandler.postDelayed({ next(0) }, 380)   // let auto-exposure settle on the lower exposure
        } else {
            next(0)
        }
    }

    /** Fire when the gyro says the phone has settled (or after at most ~0.5 s, so a shaky hand never stalls the shot). */
    private fun whenSteady(waitedMs: Int, go: () -> Unit) {
        if (!steady.available || steady.level < 0.10f || waitedMs >= 500) {
            go()
        } else {
            mainHandler.postDelayed({ whenSteady(waitedMs + 30, go) }, 30)
        }
    }

    private fun isoOf(jpeg: ByteArray): Int = try {
        android.media.ExifInterface(java.io.ByteArrayInputStream(jpeg))
            .getAttributeInt(android.media.ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
    } catch (t: Throwable) {
        0
    }

    /** Denoise strength from the shot's ISO: low ISO is clean already (keep detail), high ISO gets real noise reduction. */
    private fun denoiseFor(iso: Int, stacked: Boolean): Float {
        val base = if (iso <= 0) 0.25f else (0.08f + (iso - 100) / 1600f * 0.5f).coerceIn(0.08f, 0.6f)
        return if (stacked) (base * 0.4f).coerceAtLeast(0.04f) else base
    }

    /** Auto frame count from the first frame's ISO: bright scene -> few frames, dark scene -> many. */
    private fun framesForScene(jpeg: ByteArray): Int = try {
        val ex = android.media.ExifInterface(java.io.ByteArrayInputStream(jpeg))
        val iso = ex.getAttributeInt(android.media.ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
        when {
            iso <= 0 -> 4
            iso <= 125 -> 3
            iso <= 400 -> 4
            iso <= 1000 -> 6
            else -> 8
        }
    } catch (t: Throwable) {
        4
    }

    private fun decode(jpeg: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        var sample = 1
        while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > 17_000_000L) sample *= 2
        return BitmapFactory.decodeByteArray(
            jpeg, 0, jpeg.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 },
        )
    }

    private fun finishPhoto(raw: Bitmap, rotation: Int, opt: CaptureOptions, stacked: Boolean, iso: Int = 0, evBias: Float = 0f): Pair<Uri?, Bitmap?> {
        var bmp = raw
        if (rotation != 0 || opt.mirror) {
            val m = Matrix()
            m.postRotate(rotation.toFloat())
            if (opt.mirror) m.postScale(-1f, 1f)
            bmp = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
            if (bmp !== raw) raw.recycle()
        }

        // a merged frame is much cleaner, so denoise less and let detail through
        var params = opt.params.copy(denoise = denoiseFor(iso, stacked))
        // night: protect street lamps and windows (softer highlights) and open the shadows more
        if (opt.night) params = params.copy(highlights = params.highlights - 0.25f, localTone = params.localTone + 0.25f)
        // frames were shot under-exposed on purpose: put the brightness back (AI Enhance does it itself when on)
        if (opt.enhance) params = AutoEnhance.analyze(bmp, params, opt.night, evBias)
        else if (evBias != 0f) params = params.copy(exposure = params.exposure + evBias)
        val mask: PortraitMask? = if (opt.portrait) segmenter.segment(bmp) else if (opt.enhance) segmenter.segmentPersonOnly(bmp) else null
        if (mask != null) params = params.copy(personTone = 1f)
        if (opt.portrait && mask == null) mainExecutor.execute { onMessage?.invoke("No subject found - blur skipped") }

        val out = PhotoGl.process(bmp, params, mask, opt.blur, opt.portrait)
        if (out !== bmp) bmp.recycle()

        val uri = MediaSaver.saveJpeg(activity, out)
        val k = 192f / maxOf(out.width, out.height)
        val thumb = Bitmap.createScaledBitmap(
            out, (out.width * k).toInt().coerceAtLeast(1), (out.height * k).toInt().coerceAtLeast(1), true,
        )
        if (thumb !== out) out.recycle()
        return Pair(uri, thumb)
    }

    // ---------------------------------------------------------------- video

    @SuppressLint("MissingPermission")
    fun startRecording(onTime: (Long) -> Unit, onFinished: (Uri?) -> Unit) {
        val vc = videoCapture ?: return
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "LUM_VID_${MediaSaver.timestamp()}")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/LuminaCam")
        }
        val out = MediaStoreOutputOptions.Builder(activity.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv)
            .build()
        var pending = vc.output.prepareRecording(activity, out)
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            pending = pending.withAudioEnabled()
        }
        recording = pending.start(mainExecutor) { ev ->
            when (ev) {
                is VideoRecordEvent.Status -> onTime(ev.recordingStats.recordedDurationNanos)
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    if (ev.hasError()) {
                        Log.e(TAG, "recording error ${ev.error}", ev.cause)
                        onFinished(null)
                    } else {
                        onFinished(ev.outputResults.outputUri)
                    }
                }
                else -> {}
            }
        }
    }

    fun stopRecording() {
        recording?.stop()
    }

    fun release() {
        steady.stop()
        recording?.stop()
        recording = null
        try { provider?.unbindAll() } catch (_: Throwable) {}
        ioExecutor.shutdown()
    }

    companion object {
        private const val TAG = "CameraController"
    }
}
