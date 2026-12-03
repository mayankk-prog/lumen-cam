package com.sachin.lumina.cam

import android.graphics.Bitmap
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.sachin.lumina.gl.PortraitMask
import java.util.concurrent.TimeUnit
import kotlin.math.max

/** On-device person segmentation (ML Kit selfie model, bundled, no internet needed). Call from a background thread. */
class PortraitSegmenter {
    private val segmenter by lazy {
        Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build()
        )
    }

    private val subjectSegmenter by lazy {
        SubjectSegmentation.getClient(
            SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build()
        )
    }

    /**
     * Mask of what should stay sharp: a person if there is one, otherwise the main subject (object, pet, food, plant...).
     * Returns null when neither is found, so nothing is blurred by mistake.
     */
    fun segment(src: Bitmap): PortraitMask? {
        val k = 512f / max(src.width, src.height)
        val small = try {
            Bitmap.createScaledBitmap(
                src, (src.width * k).toInt().coerceAtLeast(16), (src.height * k).toInt().coerceAtLeast(16), true,
            )
        } catch (t: Throwable) {
            return null
        }
        try {
            return segmentPerson(small) ?: segmentSubject(small)
        } finally {
            if (small !== src) small.recycle()
        }
    }

    /** Person-only mask for people-aware tone on ordinary photos (no subject fallback, so nothing else gets treated as a person). */
    fun segmentPersonOnly(src: Bitmap): PortraitMask? {
        val k = 512f / max(src.width, src.height)
        val small = try {
            Bitmap.createScaledBitmap(
                src, (src.width * k).toInt().coerceAtLeast(16), (src.height * k).toInt().coerceAtLeast(16), true,
            )
        } catch (t: Throwable) {
            return null
        }
        try {
            return segmentPerson(small)
        } finally {
            if (small !== src) small.recycle()
        }
    }

    private fun segmentPerson(small: Bitmap): PortraitMask? = try {
        val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(small, 0)), 15, TimeUnit.SECONDS)
        val w = mask.width
        val h = mask.height
        val buf = mask.buffer
        buf.rewind()
        val data = ByteArray(w * h)
        var sum = 0L
        for (i in 0 until w * h) {
            val v = (buf.getFloat().coerceIn(0f, 1f) * 255f).toInt()
            data[i] = v.toByte()
            sum += v
        }
        val coverage = sum / (255.0 * w * h)
        if (coverage < 0.03) {
            Log.i("Portrait", "no person found (coverage=$coverage)")
            null
        } else {
            PortraitMask(data, w, h)
        }
    } catch (t: Throwable) {
        Log.e("Portrait", "person segmentation failed", t)
        null
    }

    private fun segmentSubject(small: Bitmap): PortraitMask? = try {
        val res = Tasks.await(subjectSegmenter.process(InputImage.fromBitmap(small, 0)), 25, TimeUnit.SECONDS)
        val buf = res.foregroundConfidenceMask
        val w = small.width
        val h = small.height
        if (buf == null || buf.capacity() < w * h) {
            null
        } else {
            buf.rewind()
            val data = ByteArray(w * h)
            var sum = 0L
            for (i in 0 until w * h) {
                val v = (buf.get().coerceIn(0f, 1f) * 255f).toInt()
                data[i] = v.toByte()
                sum += v
            }
            val coverage = sum / (255.0 * w * h)
            if (coverage < 0.02 || coverage > 0.95) {
                Log.i("Portrait", "subject coverage unusable ($coverage)")
                null
            } else {
                PortraitMask(data, w, h)
            }
        }
    } catch (t: Throwable) {
        Log.e("Portrait", "subject segmentation failed", t)
        null
    }
}
