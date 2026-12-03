package com.sachin.lumina.gl

import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.util.concurrent.Executor

/**
 * Receives every camera frame on the GPU, grades it with the shader, and writes the result to
 * CameraX's outputs (the on-screen preview and, in video mode, the video encoder). Because the
 * grading happens in the same pass, filters cost almost nothing and recorded video has them baked in.
 */
class FilterSurfaceProcessor : SurfaceProcessor, SurfaceTexture.OnFrameAvailableListener {

    private class OutputHolder(val surface: Surface, val size: Size) {
        var eglSurface: EGLSurface? = null
    }

    private val thread = HandlerThread("Lumina-GL").also { it.start() }
    private val handler = Handler(thread.looper)
    val executor: Executor = Executor { r -> handler.post(r) }

    @Volatile var params: FilterParams = FilterParams()
    @Volatile private var released = false

    private var egl: EglCore? = null
    private var dummy: EGLSurface? = null
    private var renderer: FilterRenderer? = null
    private var oesTex = 0

    private var inputTexture: SurfaceTexture? = null
    private var inputW = 1
    private var inputH = 1
    private val outputs = LinkedHashMap<SurfaceOutput, OutputHolder>()

    private val texMatrix = FloatArray(16)
    private val outMatrix = FloatArray(16)
    private val startNs = System.nanoTime()

    init {
        handler.post {
            try {
                val e = EglCore()
                egl = e
                dummy = e.createPbuffer(1, 1).also { e.makeCurrent(it) }
                val t = IntArray(1)
                GLES30.glGenTextures(1, t, 0)
                oesTex = t[0]
                GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                renderer = FilterRenderer(oes = true)
            } catch (t: Throwable) {
                Log.e(TAG, "GL init failed", t)
            }
        }
    }

    override fun onInputSurface(request: SurfaceRequest) {
        handler.post {
            if (released || egl == null) {
                request.willNotProvideSurface()
                return@post
            }
            inputW = request.resolution.width
            inputH = request.resolution.height
            val st = SurfaceTexture(oesTex)
            st.setDefaultBufferSize(inputW, inputH)
            st.setOnFrameAvailableListener(this, handler)
            val surface = Surface(st)
            inputTexture = st
            request.provideSurface(surface, executor) {
                if (inputTexture === st) inputTexture = null
                st.setOnFrameAvailableListener(null)
                st.release()
                surface.release()
            }
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        handler.post {
            if (released) {
                surfaceOutput.close()
                return@post
            }
            val surface = surfaceOutput.getSurface(executor) {
                val h = outputs.remove(surfaceOutput)
                try {
                    h?.eglSurface?.let { egl?.destroySurface(it) }
                } catch (_: Throwable) {
                }
                surfaceOutput.close()
            }
            outputs[surfaceOutput] = OutputHolder(surface, surfaceOutput.size)
        }
    }

    override fun onFrameAvailable(st: SurfaceTexture) {
        if (released || st !== inputTexture) return
        val e = egl ?: return
        val r = renderer ?: return
        try {
            dummy?.let { e.makeCurrent(it) }
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            val ts = st.timestamp
            val p = params
            val t = ((System.nanoTime() - startNs) / 1_000_000L % 100_000L) / 1000f
            for ((output, h) in outputs) {
                val es = h.eglSurface ?: e.createWindowSurface(h.surface).also { h.eglSurface = it }
                e.makeCurrent(es)
                output.updateTransformMatrix(outMatrix, texMatrix)
                r.draw(
                    texId = oesTex,
                    texMatrix = outMatrix,
                    p = p,
                    viewportW = h.size.width,
                    viewportH = h.size.height,
                    texW = inputW,
                    texH = inputH,
                    detailScale = 1f,
                    timeSec = t,
                )
                e.setPresentationTime(es, ts)
                e.swap(es)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "frame render failed", t)
        }
    }

    fun release() {
        released = true
        handler.post {
            try {
                for ((o, h) in outputs) {
                    h.eglSurface?.let { egl?.destroySurface(it) }
                    o.close()
                }
                outputs.clear()
                inputTexture?.release()
                inputTexture = null
                renderer?.release()
                dummy?.let { egl?.destroySurface(it) }
                egl?.release()
            } catch (t: Throwable) {
                Log.e(TAG, "release failed", t)
            }
            thread.quitSafely()
        }
    }

    companion object {
        private const val TAG = "FilterProcessor"
    }
}

/** Applies the processor to the on-screen preview (and recorded video when VIDEO_CAPTURE is in [targets]). */
class LuminaEffect(targets: Int, processor: FilterSurfaceProcessor) :
    CameraEffect(targets, processor.executor, processor, { t -> Log.e("LuminaEffect", "effect error", t) })
