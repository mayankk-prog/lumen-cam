package com.sachin.lumina.cam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object MediaSaver {
    /** Date + software tags so gallery apps sort and label the photo properly. Best effort: a failure never loses the photo. */
    private fun writeExif(resolver: android.content.ContentResolver, uri: Uri) {
        try {
            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val ex = android.media.ExifInterface(pfd.fileDescriptor)
                val now = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())
                ex.setAttribute(android.media.ExifInterface.TAG_DATETIME, now)
                ex.setAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL, now)
                ex.setAttribute(android.media.ExifInterface.TAG_SOFTWARE, "LuminaCam")
                ex.setAttribute(android.media.ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                ex.setAttribute(android.media.ExifInterface.TAG_MODEL, Build.MODEL)
                ex.saveAttributes()
            }
        } catch (_: Throwable) {
        }
    }

    fun timestamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun saveJpeg(ctx: Context, bmp: Bitmap, quality: Int = 96): Uri? {
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "LUM_${timestamp()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/LuminaCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }
            writeExif(resolver, uri)
            if (Build.VERSION.SDK_INT >= 29) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            uri
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            null
        }
    }
}
