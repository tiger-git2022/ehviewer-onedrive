package com.hippo.ehviewer.coil

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.ehviewer.core.files.toUri
import com.ehviewer.core.files.write
import com.hippo.ehviewer.EhApplication.Companion.thumbCache
import com.hippo.ehviewer.restore.PandaChaikaPreviews
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.asOutputStream

/**
 * Fork: loads a PandaChika preview thumbnail (`ehv-panda-preview://<gid>/<index>.jpg`) by reading that page
 * on demand from the local archive or via HTTP Range, downsampling it to a thumbnail JPEG cached in [thumbCache],
 * and handing the cached file on to Coil's regular decode/memory-cache pipeline.
 */
object PandaChaikaPreviewInterceptor : Interceptor {
    private const val MAX_THUMB_EDGE = 480
    private const val JPEG_QUALITY = 85

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val raw = chain.request.data as? String ?: return chain.proceed()
        val ref = PandaChaikaPreviews.parsePreviewUrl(raw) ?: return chain.proceed()
        val req = chain.request
        val cacheKey = req.diskCacheKey ?: raw

        thumbCache.read(cacheKey) {
            val fileReq = req.newBuilder().data(data.toUri()).build()
            chain.withRequest(fileReq).proceed()
        }?.let { result ->
            if (result is SuccessResult) return result.copy(request = req)
        }

        val bytes = PandaChaikaPreviews.readPageBytes(ref.gid, ref.index)
            ?: return ErrorResult(req.error(), req, IllegalStateException("Failed to read PandaChika preview ${ref.gid}/${ref.index}"))

        val written = withContext(Dispatchers.Default) {
            val thumb = decodeThumbnail(bytes, MAX_THUMB_EDGE) ?: return@withContext false
            try {
                thumbCache.edit(cacheKey) {
                    data.write {
                        thumb.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, asOutputStream())
                    }
                }
            } finally {
                thumb.recycle()
            }
        }
        if (!written) {
            return ErrorResult(req.error(), req, IllegalStateException("Failed to decode PandaChika preview ${ref.gid}/${ref.index}"))
        }

        thumbCache.read(cacheKey) {
            val fileReq = req.newBuilder().data(data.toUri()).build()
            chain.withRequest(fileReq).proceed()
        }?.let { result ->
            if (result is SuccessResult) return result.copy(request = req, dataSource = DataSource.NETWORK)
        }
        return ErrorResult(req.error(), req, IllegalStateException("Failed to read cached PandaChika preview"))
    }

    private fun decodeThumbnail(bytes: ByteArray, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            var sample = 1
            var longest = max(bounds.outWidth, bounds.outHeight)
            while (longest / 2 >= maxEdge) {
                sample *= 2
                longest /= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (decoded != null) {
                return scaleDownIfNeeded(decoded, maxEdge)
            }
        }
        // Fallback for formats BitmapFactory may not decode on newer Android (e.g. AVIF / HEIF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return runCatching {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    val longest = max(w, h)
                    if (longest > maxEdge) {
                        val scale = maxEdge.toFloat() / longest
                        decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
                    }
                }
            }.getOrNull()
        }
        return null
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxEdge) return bitmap
        val scale = maxEdge.toFloat() / longest
        val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }
}
