package com.sachin.lumina.gl

import android.opengl.GLES11Ext
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Draws one full-screen quad through the grading shader. oes=true samples the camera texture, false a normal 2D texture. */
class FilterRenderer(private val oes: Boolean) {
    private val program: Int = GlUtil.buildProgram(Shaders.VERTEX, Shaders.fragment(oes))
    private val locs = HashMap<String, Int>()
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            position(0)
        }

    private fun u(name: String): Int = locs.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    class Portrait(val maskTex: Int, val blurRadiusPx: Float, val blurLod: Float, val blur: Boolean = true)

    fun draw(
        texId: Int,
        texMatrix: FloatArray,
        p: FilterParams,
        viewportW: Int,
        viewportH: Int,
        texW: Int,
        texH: Int,
        detailScale: Float,
        timeSec: Float,
        portrait: Portrait? = null,
    ) {
        GLES30.glViewport(0, 0, viewportW, viewportH)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(if (oes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D, texId)
        GLES30.glUniform1i(u("uTex"), 0)

        if (!oes) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, portrait?.maskTex ?: 0)
            GLES30.glUniform1i(u("uMask"), 1)
            GLES30.glUniform1f(u("uPortrait"), if (portrait != null && portrait.blur) 1f else 0f)
            GLES30.glUniform1f(u("uBlurRadius"), portrait?.blurRadiusPx ?: 0f)
            GLES30.glUniform1f(u("uBlurLod"), portrait?.blurLod ?: 0f)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }

        GLES30.glUniformMatrix4fv(u("uTexMatrix"), 1, false, texMatrix, 0)
        GLES30.glUniform2f(u("uTexel"), 1f / texW.coerceAtLeast(1), 1f / texH.coerceAtLeast(1))
        GLES30.glUniform1f(u("uDetail"), detailScale)
        GLES30.glUniform1f(u("uTime"), timeSec)

        GLES30.glUniform1f(u("uExposure"), p.exposure)
        GLES30.glUniform1f(u("uContrast"), p.contrast)
        GLES30.glUniform1f(u("uSaturation"), p.saturation)
        GLES30.glUniform1f(u("uVibrance"), p.vibrance)
        GLES30.glUniform1f(u("uTemp"), p.temperature)
        GLES30.glUniform1f(u("uTint"), p.tint)
        GLES30.glUniform1f(u("uShadows"), p.shadows)
        GLES30.glUniform1f(u("uHighlights"), p.highlights)
        GLES30.glUniform1f(u("uFade"), p.fade)
        GLES30.glUniform1f(u("uClarity"), p.clarity)
        GLES30.glUniform1f(u("uSharpen"), p.sharpen)
        GLES30.glUniform1f(u("uDenoise"), p.denoise)
        GLES30.glUniform1f(u("uColorBoost"), p.colorBoost)
        GLES30.glUniform1f(u("uFilmic"), p.filmic)
        if (!oes) GLES30.glUniform1f(u("uPersonTone"), if (portrait != null) p.personTone else 0f)
        if (!oes) {
            GLES30.glUniform1f(u("uLocal"), p.localTone)
            // blur radius for the tone map: ~1/40 of the image, read from the photo's mip chain
            val lod = kotlin.math.max(0f, kotlin.math.log2(kotlin.math.max(texW, texH) / 40f))
            GLES30.glUniform1f(u("uLocalLod"), lod)
            GLES30.glUniform1f(u("uTexture"), p.texture)
            GLES30.glUniform1f(u("uTextureLod"), kotlin.math.max(0f, kotlin.math.log2(kotlin.math.max(texW, texH) / 900f)))
        }
        GLES30.glUniform1f(u("uVignette"), p.vignette)
        GLES30.glUniform1f(u("uGrain"), p.grain)
        GLES30.glUniform1f(u("uMono"), p.mono)
        GLES30.glUniform1f(u("uBlack"), p.blackPoint)
        GLES30.glUniform1f(u("uWhite"), p.whitePoint)
        GLES30.glUniform3f(u("uShadowTint"), p.shadowTint.r, p.shadowTint.g, p.shadowTint.b)
        GLES30.glUniform3f(u("uHighlightTint"), p.highlightTint.r, p.highlightTint.g, p.highlightTint.b)

        quad.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
    }

    fun release() {
        GLES30.glDeleteProgram(program)
    }
}
