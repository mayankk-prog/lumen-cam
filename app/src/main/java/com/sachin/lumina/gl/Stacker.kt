package com.sachin.lumina.gl

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

enum class StackMode {
    /** Same exposure, N frames: align, reject motion, average -> far less noise, cleaner shadows. */
    NOISE,
    /** Under / normal / over exposures fused for dynamic range (exposure fusion). */
    HDR,
}

/**
 * Multi-frame merge. Frames are aligned on the CPU (translation), then merged on the GPU in
 * half-float precision, one frame per pass, so memory stays low and 12 MP merges take tens of ms.
 * Returns null on any problem; callers fall back to a single frame, so a shot is never lost.
 */
object Stacker {
    private const val TAG = "Stacker"

    private const val MERGE_FRAG = """#version 300 es
precision highp float;
precision highp int;
in vec2 vUv;
in vec2 vPos;
out vec4 outColor;
uniform sampler2D uRef;
uniform sampler2D uCur;
uniform sampler2D uAcc;
uniform vec2 uShift;
uniform int uMode;
uniform int uPhase;
uniform float uIsRef;
uniform float uSigma;

float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

void main() {
    if (uPhase == 1) {
        vec4 a = texture(uAcc, vUv);
        outColor = vec4(a.rgb / max(a.a, 1e-4), 1.0);
        return;
    }
    vec2 uv = vUv + uShift;
    float inside = step(0.0, uv.x) * step(uv.x, 1.0) * step(0.0, uv.y) * step(uv.y, 1.0);
    vec3 cur = texture(uCur, uv).rgb;
    float w = 1.0;
    if (uMode == 0) {
        if (uIsRef < 0.5) {
            // local motion fix-up: the global shift is exact for a pure hand-shake translation, but rotation, parallax
            // and tiny subject movement leave small residuals. Try 9 nearby positions (compared on slightly blurred
            // pixels so sensor noise doesn't look like motion), take the best match, and prefer "no change" when unsure.
            vec2 px = 1.0 / vec2(textureSize(uCur, 0));
            vec3 rf = textureLod(uRef, vUv, 1.0).rgb;
            float bestE = 1e9;
            float bestRaw = 1e9;
            vec2 bo = vec2(0.0);
            for (int j = -1; j <= 1; j++) {
                for (int i = -1; i <= 1; i++) {
                    vec2 off = vec2(float(i), float(j)) * px * 1.5;
                    vec3 d = textureLod(uCur, uv + off, 1.0).rgb - rf;
                    float raw = dot(d, d);
                    float e = raw + 0.0004 * float(i * i + j * j);
                    if (e < bestE) { bestE = e; bestRaw = raw; bo = off; }
                }
            }
            cur = texture(uCur, uv + bo).rgb;
            w = exp(-bestRaw / (6.0 * uSigma * uSigma)) * inside;
        }
    } else {
        vec3 cb = textureLod(uCur, uv, 2.0).rgb;
        float lb = luma(cb);
        float con = abs(luma(textureLod(uCur, uv, 1.0).rgb) - luma(textureLod(uCur, uv, 3.0).rgb));
        float sat = max(cb.r, max(cb.g, cb.b)) - min(cb.r, min(cb.g, cb.b));
        float well = exp(-((lb - 0.5) * (lb - 0.5)) / (2.0 * 0.2 * 0.2));
        w = 4.0 * (well + 0.01) * (con * 6.0 + 0.1) * (sat + 0.1) * inside;
    }
    vec4 prev = texture(uAcc, vUv);
    outColor = prev + vec4(w * cur, w);
}
"""

    fun stack(jpegs: List<ByteArray>, mode: StackMode): Bitmap? {
        if (jpegs.size < 2) return null
        try {
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpegs[0], 0, jpegs[0].size, b)
            val fw = b.outWidth
            val fh = b.outHeight
            if (fw <= 0 || fh <= 0) return null
            var gs = 2
            while ((fw / gs).toLong() * (fh / gs) > 4_500_000L) gs *= 2
            var fs = 1
            while ((fw / fs).toLong() * (fh / fs) > 17_000_000L) fs *= 2

            val preps = ArrayList<Prep>()
            for (j in jpegs) {
                val g = Align.decodeGray(j, gs) ?: return null
                preps.add(Align.prepare(g))
            }
            val scores = Align.sharpnessScores(preps)
            var best = 0
            for (i in scores.indices) if (scores[i] > scores[best]) best = i
            // noise stacking: throw away frames that are clearly motion-blurred (hand shake) instead of averaging them in
            var keep: List<Int> = if (mode == StackMode.HDR) preps.indices.toList()
            else preps.indices.filter { scores[it] >= scores[best] * 0.55 }
            if (keep.size < 2) keep = scores.indices.sortedByDescending { scores[it] }.take(2)
            val refOrig = if (mode == StackMode.HDR) jpegs.size / 2 else best
            val useJpegs = keep.map { jpegs[it] }
            val usePreps = keep.map { preps[it] }
            val refIdx = keep.indexOf(refOrig).coerceAtLeast(0)
            Log.i(TAG, "kept ${keep.size}/${jpegs.size} frames, scores=" + scores.joinToString { "%.0f".format(it / 1000) })
            val shifts = ArrayList<FloatArray>()
            for ((i, p) in usePreps.withIndex()) {
                if (i == refIdx) {
                    shifts.add(floatArrayOf(0f, 0f))
                } else {
                    val sft = Align.estimate(usePreps[refIdx], p)
                    shifts.add(floatArrayOf(sft[0] / p.gray.w, sft[1] / p.gray.h))
                }
            }
            Log.i(TAG, "ref=$refIdx shifts=" + shifts.joinToString { "(%.4f,%.4f)".format(it[0], it[1]) })
            return mergeGl(useJpegs, refIdx, shifts, mode, fs)
        } catch (t: Throwable) {
            Log.e(TAG, "stacking failed", t)
            return null
        }
    }

    private fun decodeFull(jpeg: ByteArray, sample: Int): Bitmap? =
        BitmapFactory.decodeByteArray(
            jpeg, 0, jpeg.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 },
        )

    private fun upload(tex: Int, bmp: Bitmap) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun allocTarget(tex: Int, fbo: Int, w: Int, h: Int, half: Boolean): Boolean {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        if (half) {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null,
            )
        } else {
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
        }
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0,
        )
        return GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
    }

    private fun mergeGl(
        jpegs: List<ByteArray>, refIdx: Int, uvShifts: List<FloatArray>, mode: StackMode, fullSample: Int,
    ): Bitmap? {
        val egl = EglCore()
        var prog = 0
        val tex = IntArray(5)   // 0 ref, 1 cur, 2 accA, 3 accB, 4 output
        val fbo = IntArray(3)   // accA, accB, output
        try {
            val pb = egl.createPbuffer(1, 1)
            egl.makeCurrent(pb)

            val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
            if (!ext.contains("GL_EXT_color_buffer_float") && !ext.contains("GL_EXT_color_buffer_half_float")) {
                Log.w(TAG, "no float render targets, skipping stack")
                return null
            }

            val refBmp = decodeFull(jpegs[refIdx], fullSample) ?: return null
            val w = refBmp.width
            val h = refBmp.height
            val maxTex = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            if (max(w, h) > maxTex[0]) {
                refBmp.recycle()
                return null
            }

            prog = GlUtil.buildProgram(Shaders.VERTEX, MERGE_FRAG)
            GLES30.glGenTextures(5, tex, 0)
            GLES30.glGenFramebuffers(3, fbo, 0)

            upload(tex[0], refBmp)
            refBmp.recycle()
            if (!allocTarget(tex[2], fbo[0], w, h, true)) return null
            if (!allocTarget(tex[3], fbo[1], w, h, true)) return null
            if (!allocTarget(tex[4], fbo[2], w, h, false)) return null

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
            GLES30.glViewport(0, 0, w, h)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glUseProgram(prog)

            val quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            quad.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            quad.position(0)
            val identity = FloatArray(16)
            Matrix.setIdentityM(identity, 0)

            val uRef = GLES30.glGetUniformLocation(prog, "uRef")
            val uCur = GLES30.glGetUniformLocation(prog, "uCur")
            val uAcc = GLES30.glGetUniformLocation(prog, "uAcc")
            val uShift = GLES30.glGetUniformLocation(prog, "uShift")
            val uMode = GLES30.glGetUniformLocation(prog, "uMode")
            val uPhase = GLES30.glGetUniformLocation(prog, "uPhase")
            val uIsRef = GLES30.glGetUniformLocation(prog, "uIsRef")
            val uSigma = GLES30.glGetUniformLocation(prog, "uSigma")
            val uTexMatrix = GLES30.glGetUniformLocation(prog, "uTexMatrix")

            var accTex = tex[2]       // texture holding the running sum
            var accFbo = fbo[0]
            var otherTex = tex[3]
            var otherFbo = fbo[1]

            fun draw(target: Int, phase: Int, frameTex: Int, shift: FloatArray, isRef: Boolean) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target)
                GLES30.glViewport(0, 0, w, h)
                GLES30.glUseProgram(prog)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, frameTex)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, accTex)
                GLES30.glUniform1i(uRef, 0)
                GLES30.glUniform1i(uCur, 1)
                GLES30.glUniform1i(uAcc, 2)
                GLES30.glUniform2f(uShift, shift[0], shift[1])
                GLES30.glUniform1i(uMode, if (mode == StackMode.NOISE) 0 else 1)
                GLES30.glUniform1i(uPhase, phase)
                GLES30.glUniform1f(uIsRef, if (isRef) 1f else 0f)
                GLES30.glUniform1f(uSigma, 0.05f)
                GLES30.glUniformMatrix4fv(uTexMatrix, 1, false, identity, 0)
                quad.position(0)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 8, quad)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
                GLES30.glDisableVertexAttribArray(0)
            }

            fun accumulate(frameTex: Int, shift: FloatArray, isRef: Boolean) {
                draw(otherFbo, 0, frameTex, shift, isRef)
                val t = accTex; accTex = otherTex; otherTex = t
                val f = accFbo; accFbo = otherFbo; otherFbo = f
            }

            // reference first, then every other frame
            accumulate(tex[0], uvShifts[refIdx], true)
            for (i in jpegs.indices) {
                if (i == refIdx) continue
                val bmp = decodeFull(jpegs[i], fullSample) ?: continue
                if (bmp.width != w || bmp.height != h) {
                    bmp.recycle()
                    continue
                }
                upload(tex[1], bmp)
                bmp.recycle()
                accumulate(tex[1], uvShifts[i], false)
            }

            // normalise (sum / weight) into the 8-bit output target
            draw(fbo[2], 1, tex[1], floatArrayOf(0f, 0f), false)

            val buf = ByteBuffer.allocateDirect(w * h * 4)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            buf.position(0)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            out.copyPixelsFromBuffer(buf)
            return out
        } catch (t: Throwable) {
            Log.e(TAG, "GPU merge failed", t)
            return null
        } finally {
            try {
                if (prog != 0) GLES30.glDeleteProgram(prog)
                GLES30.glDeleteFramebuffers(3, fbo, 0)
                GLES30.glDeleteTextures(5, tex, 0)
            } catch (_: Throwable) {
            }
            egl.release()
        }
    }
}
