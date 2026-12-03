package com.hefimer.app.data.network

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Pure-Android client-side image optimizer that shrinks large camera photos cleanly
 * (max 2048px long edge, JPEG 82% quality, Exif orientation preserved) while skipping
 * animated GIFs, SVGs, and already-small images (<120 KB).
 */
object ImageOptimizer {
    private val SKIP_EXTENSIONS = setOf("svg", "gif")

    suspend fun optimizeIfBeneficial(
        context: Context,
        picked: LocalPickedFile,
        maxDimension: Int = 2048,
        quality: Int = 82,
    ): LocalPickedFile = withContext(Dispatchers.IO) {
        val ext = picked.name.substringAfterLast('.', "").lowercase()
        val mime = picked.mimeType.lowercase()
        if (ext in SKIP_EXTENSIONS || mime.contains("svg") || mime.contains("gif")) {
            return@withContext picked
        }
        val isRasterImage = mime.startsWith("image/") ||
            ext in setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp")
        if (!isRasterImage || picked.size < 120L * 1024L) {
            return@withContext picked
        }

        val srcTemp = File(context.cacheDir, "opt_src_${System.nanoTime()}.$ext")
        val outTemp = File(context.cacheDir, "opt_out_${System.nanoTime()}.jpg")
        try {
            val opener = context.contentResolver
            val input = picked.tempFile?.inputStream()
                ?: picked.uri?.let { opener.openInputStream(it) }
                ?: return@withContext picked
            input.use { ins ->
                FileOutputStream(srcTemp).use { out -> ins.copyTo(out) }
            }

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(srcTemp.absolutePath, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) {
                outTemp.delete()
                return@withContext picked
            }

            var inSample = 1
            while ((srcW / inSample) > maxDimension * 2 || (srcH / inSample) > maxDimension * 2) {
                inSample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = inSample }
            var bmp = BitmapFactory.decodeFile(srcTemp.absolutePath, decodeOpts)
                ?: run {
                    outTemp.delete()
                    return@withContext picked
                }

            val orientation = runCatching {
                ExifInterface(srcTemp.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

            val matrix = Matrix()
            val curW = bmp.width
            val curH = bmp.height
            val longSide = maxOf(curW, curH)
            if (longSide > maxDimension) {
                val scale = maxDimension.toFloat() / longSide.toFloat()
                matrix.postScale(scale, scale)
            }
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            }
            if (!matrix.isIdentity) {
                val transformed = Bitmap.createBitmap(bmp, 0, 0, curW, curH, matrix, true)
                if (transformed != bmp) {
                    bmp.recycle()
                    bmp = transformed
                }
            }

            val hasAlpha = bmp.hasAlpha()
            val targetFormat = if (hasAlpha && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else if (hasAlpha) {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            } else {
                Bitmap.CompressFormat.JPEG
            }
            val outExt = if (hasAlpha) "webp" else "jpg"
            val finalFile = if (hasAlpha) {
                outTemp.delete()
                File(context.cacheDir, "opt_out_${System.nanoTime()}.webp")
            } else {
                outTemp
            }

            FileOutputStream(finalFile).use { fos ->
                bmp.compress(targetFormat, quality, fos)
            }
            bmp.recycle()

            if (!finalFile.exists() || finalFile.length() <= 0L || finalFile.length() >= (picked.size * 0.92).toLong()) {
                finalFile.delete()
                return@withContext picked
            }

            val baseName = picked.name.substringBeforeLast('.', picked.name).ifBlank { "image" }
            LocalPickedFile(
                uri = android.net.Uri.fromFile(finalFile),
                name = "$baseName.$outExt",
                size = finalFile.length(),
                mimeType = if (hasAlpha) "image/webp" else "image/jpeg",
                tempFile = finalFile,
            )
        } catch (_: Throwable) {
            outTemp.delete()
            picked
        } finally {
            srcTemp.delete()
        }
    }
}
