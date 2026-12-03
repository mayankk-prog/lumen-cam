package com.sachin.lumina.gl

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Log
import java.nio.ByteBuffer
import kotlin.math.log2
import kotlin.math.max

/** Person mask from the segmenter: one byte per pixel, 255 = person. */
class PortraitMask(val data: ByteArray, val width: Int, val height: Int)

/** Runs the same shader as the live preview, but on a full-resolution photo, offscreen. */
object PhotoGl {
    private const val TAG = "PhotoGl"

    /** Returns a new graded bitmap. If anything goes wrong on the GPU, returns [src] untouched so the shot is never lost. */
    fun process(src: Bitmap, p: FilterParams, mask: PortraitMask?, blurStrength: Float, blurBackground: Boolean = true): Bitmap {
        var egl: EglCore? = null
        val tex = IntArray(3)       // 0 = photo, 1 = mask, 2 = output
        var fbo = IntArray(1)
        var renderer: FilterRenderer? = null
        try {
            egl = EglCore()
            val pb = egl.createPbuffer(1, 1)
            egl.makeCurrent(pb)

            val maxTex = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            var bmp = src
            var scaled = false
            if (max(src.width, src.height) > maxTex[0]) {
                val k = maxTex[0].toFloat() / max(src.width, src.height)
                bmp = Bitmap.createScaledBitmap(src, (src.width * k).toInt(), (src.height * k).toInt(), true)
                scaled = true
            }
            val w = bmp.width
            val h = bmp.height

            GLES30.glGenTextures(3, tex, 0)

            // photo (mipmapped: the portrait blur samples coarse mip levels for a smooth, cheap bokeh)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

            var portrait: FilterRenderer.Portrait? = null
            if (mask != null) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[1])
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
                val mb = ByteBuffer.allocateDirect(mask.data.size)
                mb.put(mask.data)
                mb.position(0)
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, mask.width, mask.height, 0,
                    GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, mb,
                )
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                val radius = blurStrength.coerceIn(0.05f, 1f) * 0.035f * max(w, h)
                // 40 spiral taps cover the disc; choose the mip level whose texels roughly match the tap spacing.
                val lod = max(0f, log2(radius * 1.6f / 6.3f))
                portrait = FilterRenderer.Portrait(tex[1], radius, lod, blurBackground)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            }

            // output target
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[2])
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            fbo = IntArray(1)
            GLES30.glGenFramebuffers(1, fbo, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex[2], 0,
            )
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) {
                "Framebuffer incomplete"
            }

            renderer = FilterRenderer(oes = false)
            val identity = FloatArray(16)
            Matrix.setIdentityM(identity, 0)
            val detail = max(1f, max(w, h) / 2000f)
            renderer.draw(
                texId = tex[0], texMatrix = identity, p = p,
                viewportW = w, viewportH = h, texW = w, texH = h,
                detailScale = detail, timeSec = 1.7f, portrait = portrait,
            )

            val buf = ByteBuffer.allocateDirect(w * h * 4)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            buf.position(0)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            out.copyPixelsFromBuffer(buf)
            if (scaled) bmp.recycle()
            return out
        } catch (t: Throwable) {
            Log.e(TAG, "GPU photo processing failed, saving unprocessed photo", t)
            return src
        } finally {
            try {
                renderer?.release()
                if (fbo[0] != 0) GLES30.glDeleteFramebuffers(1, fbo, 0)
                GLES30.glDeleteTextures(3, tex, 0)
            } catch (_: Throwable) {
            }
            egl?.release()
        }
    }
}
