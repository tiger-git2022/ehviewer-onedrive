package com.hippo.ehviewer.ui.legacy

import android.content.res.Resources
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.text.Html
import androidx.appcompat.content.res.AppCompatResources
import coil3.Image
import coil3.asDrawable
import coil3.imageLoader
import coil3.memory.MemoryCache
import coil3.request.Disposable
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import com.ehviewer.core.util.toIntOrDefault
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.coil.BitmapImageWithExtraInfo
import com.hippo.ehviewer.coil.hardwareThreshold
import com.hippo.ehviewer.ktbuilder.imageRequest
import kotlin.math.roundToInt
import splitties.init.appCtx

private val UrlRegex = "(?:[^-]+-){2}(\\d+)-(\\d+)-[^_]+_([^.]+)".toRegex()
private const val FALLBACK_PLACEHOLDER_DP = 120f
private const val ERROR_ICON_DP = 48f
private const val COMMENT_IMAGE_CACHE_PREFIX = "comment_image:"

internal fun normalizeCommentImageUrl(source: String, defaultDomain: () -> String = { EhUrl.domain }): String {
    val trimmed = source.trim()
    return when {
        trimmed.isEmpty() -> ""
        trimmed.startsWith("//") -> "https:$trimmed"
        trimmed.startsWith("/") -> "https://${defaultDomain()}$trimmed"
        else -> trimmed
    }
}

internal fun computeCommentImageBounds(
    srcWidth: Int,
    srcHeight: Int,
    density: Float,
    maxWidthPx: Int,
    maxHeightPx: Int,
): Pair<Int, Int> {
    val safeMaxW = maxWidthPx.coerceAtLeast(1)
    val safeMaxH = maxHeightPx.coerceAtLeast(1)
    if (srcWidth <= 0 || srcHeight <= 0) {
        val fallback = (FALLBACK_PLACEHOLDER_DP * density).roundToInt().coerceAtLeast(1)
        return fallback.coerceAtMost(safeMaxW) to fallback.coerceAtMost(safeMaxH)
    }
    val desiredW = srcWidth * density
    val desiredH = srcHeight * density
    val scale = minOf(1f, safeMaxW / desiredW, safeMaxH / desiredH)
    val targetW = (desiredW * scale).roundToInt().coerceIn(1, safeMaxW)
    val targetH = (desiredH * scale).roundToInt().coerceIn(1, safeMaxH)
    return targetW to targetH
}

internal fun computeInitialCommentImageBounds(
    url: String,
    density: Float,
    maxWidthPx: Int,
    maxHeightPx: Int,
): Pair<Int, Int> {
    UrlRegex.find(url)?.run {
        val srcWidth = groupValues[1].toIntOrNull() ?: 0
        val srcHeight = groupValues[2].toIntOrNull() ?: 0
        val dstWidth = groupValues[3].toIntOrDefault(200)
        if (srcWidth > 0 && srcHeight > 0 && dstWidth > 0) {
            val dstHeight = (dstWidth * 3) / 2
            val fitScale = minOf(dstWidth.toFloat() / srcWidth, dstHeight.toFloat() / srcHeight)
            val estWidth = (srcWidth * fitScale).roundToInt().coerceAtLeast(1)
            val estHeight = (srcHeight * fitScale).roundToInt().coerceAtLeast(1)
            return computeCommentImageBounds(estWidth, estHeight, density, maxWidthPx, maxHeightPx)
        }
    }
    val safeMaxW = maxWidthPx.coerceAtLeast(1)
    val safeMaxH = maxHeightPx.coerceAtLeast(1)
    val placeholder = (FALLBACK_PLACEHOLDER_DP * density).roundToInt().coerceAtLeast(1)
    return placeholder.coerceAtMost(safeMaxW) to placeholder.coerceAtMost(safeMaxH)
}

internal class CommentImageDrawable(
    initialWidth: Int,
    initialHeight: Int,
) : DrawableWrapper(null) {
    init {
        setBounds(0, 0, initialWidth.coerceAtLeast(1), initialHeight.coerceAtLeast(1))
    }

    fun updateDrawable(newDrawable: Drawable, width: Int, height: Int): Boolean {
        val targetW = width.coerceAtLeast(1)
        val targetH = height.coerceAtLeast(1)
        val boundsChanged = bounds.width() != targetW || bounds.height() != targetH
        if (boundsChanged) {
            setBounds(0, 0, targetW, targetH)
        }
        val previous = drawable
        if (previous is Animatable && previous !== newDrawable) {
            previous.stop()
        }
        setDrawable(newDrawable)
        if (newDrawable is Animatable) {
            newDrawable.start()
        }
        return boundsChanged
    }

    fun startAnimationIfNeeded() {
        (drawable as? Animatable)?.start()
    }

    fun stopAnimation() {
        (drawable as? Animatable)?.stop()
    }
}

class CoilImageGetter(
    private val density: Float,
    private var maxWidthPx: Int,
    private var maxHeightPx: Int,
    private val onImageUpdated: (boundsChanged: Boolean) -> Unit,
) : Html.ImageGetter {
    private val drawables = HashMap<Pair<String, Int>, CommentImageDrawable>()
    private val urlCounts = HashMap<String, Int>()
    private val disposables = HashMap<Pair<String, Int>, Disposable>()
    private var disposed = false

    fun updateLimits(maxWidthPx: Int, maxHeightPx: Int) {
        this.maxWidthPx = maxWidthPx.coerceAtLeast(1)
        this.maxHeightPx = maxHeightPx.coerceAtLeast(1)
    }

    /** Resets per-parse occurrence counters before running [Html.fromHtml] so existing drawables are reused. */
    fun beginParse() {
        urlCounts.clear()
    }

    override fun getDrawable(source: String): Drawable {
        val normalized = normalizeCommentImageUrl(source)
        val occurrence = urlCounts[normalized] ?: 0
        urlCounts[normalized] = occurrence + 1
        val slot = normalized to occurrence

        drawables[slot]?.let { return it }

        val (initW, initH) = computeInitialCommentImageBounds(normalized, density, maxWidthPx, maxHeightPx)
        val wrapper = CommentImageDrawable(initW, initH)
        drawables[slot] = wrapper

        if (normalized.isEmpty()) {
            applyErrorDrawable(wrapper, null)
            return wrapper
        }

        val cacheKey = COMMENT_IMAGE_CACHE_PREFIX + normalized
        val cachedImage = appCtx.imageLoader.memoryCache?.get(MemoryCache.Key(cacheKey))?.image
        if (cachedImage != null) {
            applySuccessImage(wrapper, cachedImage, appCtx.resources)
            return wrapper
        }

        val disposable = with(appCtx) {
            imageLoader.enqueue(
                imageRequest {
                    data(normalized)
                    memoryCacheKey(cacheKey)
                    size(Size(maxWidthPx, maxHeightPx))
                    scale(Scale.FIT)
                    precision(Precision.INEXACT)
                    allowHardware(false)
                    hardwareThreshold(0)
                    crossfade(false)
                    target(
                        onSuccess = { image ->
                            if (!disposed) {
                                val boundsChanged = applySuccessImage(wrapper, image, resources)
                                onImageUpdated(boundsChanged)
                            }
                        },
                        onError = { error ->
                            if (!disposed) {
                                val boundsChanged = applyErrorDrawable(wrapper, error)
                                onImageUpdated(boundsChanged)
                            }
                        },
                    )
                },
            )
        }
        disposables[slot] = disposable
        return wrapper
    }

    private fun applySuccessImage(
        wrapper: CommentImageDrawable,
        image: Image,
        resources: Resources,
    ): Boolean {
        val drawable = image.unwrapDrawable(resources)
        val (targetW, targetH) = computeCommentImageBounds(
            srcWidth = image.width.takeIf { it > 0 } ?: drawable.intrinsicWidth,
            srcHeight = image.height.takeIf { it > 0 } ?: drawable.intrinsicHeight,
            density = density,
            maxWidthPx = maxWidthPx,
            maxHeightPx = maxHeightPx,
        )
        return wrapper.updateDrawable(drawable, targetW, targetH)
    }

    private fun applyErrorDrawable(wrapper: CommentImageDrawable, error: Image?): Boolean {
        val drawable = (error?.unwrapDrawable(appCtx.resources) ?: AppCompatResources.getDrawable(appCtx, R.drawable.image_failed))?.mutate()
            ?: return false
        val iconPx = (ERROR_ICON_DP * density).roundToInt().coerceIn(1, minOf(maxWidthPx, maxHeightPx).coerceAtLeast(1))
        return wrapper.updateDrawable(drawable, iconPx, iconPx)
    }

    private fun Image.unwrapDrawable(resources: Resources): Drawable {
        val unwrapped = (this as? BitmapImageWithExtraInfo)?.image ?: this
        return unwrapped.asDrawable(resources)
    }

    fun dispose() {
        disposed = true
        disposables.values.forEach { it.dispose() }
        disposables.clear()
        drawables.values.forEach { it.stopAnimation() }
        drawables.clear()
        urlCounts.clear()
    }
}
