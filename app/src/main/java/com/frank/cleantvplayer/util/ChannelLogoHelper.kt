package com.frank.cleantvplayer.util

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.widget.ImageView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.bumptech.glide.signature.ObjectKey
import com.frank.cleantvplayer.data.ProviderConfig
import kotlin.math.abs

/**
 * Loads channel logos with bounded decode dimensions and persistent disk/memory caching,
 * and guarantees a clean initials/nameplate fallback drawable whenever a logo URL is missing or fails.
 */
object ChannelLogoHelper {

    private val PALETTE = intArrayOf(
        0xFF1E3A5F.toInt(),
        0xFF2B3A67.toInt(),
        0xFF274C5E.toInt(),
        0xFF3B3355.toInt(),
        0xFF2C4A3E.toInt(),
        0xFF4A352C.toInt()
    )

    fun extractInitials(channelName: String): String {
        val cleaned = channelName
            .substringBefore("|")
            .replace(Regex("\\([^)]*\\)"), " ")
            .trim()
        if (cleaned.isEmpty()) return "TV"

        val words = cleaned.split(Regex("[\\s\\-_/+:]+"))
            .filter { it.isNotBlank() }
        if (words.isEmpty()) return cleaned.take(3).uppercase()

        if (words.size == 1) {
            return words[0].take(4).uppercase()
        }
        val initials = words.take(4).mapNotNull { it.firstOrNull()?.uppercaseChar() }.joinToString("")
        return initials.ifBlank { "TV" }
    }

    fun createInitialsDrawable(channelName: String): Drawable {
        val initials = extractInitials(channelName)
        val bgColor = PALETTE[abs(channelName.hashCode()) % PALETTE.size]
        return InitialsNameplateDrawable(initials, bgColor)
    }

    internal fun resolveTargetLogoSizePx(
        isTv: Boolean,
        requestedWidth: Int? = null,
        requestedHeight: Int? = null
    ): Pair<Int, Int> {
        if (requestedWidth != null && requestedHeight != null) {
            return requestedWidth.coerceAtLeast(1) to requestedHeight.coerceAtLeast(1)
        }
        return if (isTv) 626 to 352 else 480 to 320
    }

    internal fun upgradeArtworkUrl(
        url: String,
        targetWidthPx: Int,
        targetHeightPx: Int
    ): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return trimmed

        var updated = trimmed
        // Upgrade TMDB-style /t/p/w<N>/ or /t/p/h<N>/ path segments if smaller than target
        val tmdbRegex = Regex("(/t/p/)([wh])(\\d+)(/)")
        updated = tmdbRegex.replace(updated) { match ->
            val prefix = match.groupValues[1]
            val dim = match.groupValues[2]
            val existing = match.groupValues[3].toIntOrNull() ?: 0
            val suffix = match.groupValues[4]
            val desired = if (dim == "h") targetHeightPx else targetWidthPx
            if (existing in 1 until desired) {
                val upgraded = when {
                    desired > 500 -> 780
                    desired > 342 -> 500
                    else -> desired
                }
                "$prefix$dim$upgraded$suffix"
            } else {
                match.value
            }
        }

        // Upgrade common query size params (?w=, &width=, ?h=, &height=, ?size=) if smaller than target
        val queryDimRegex = Regex("([?&])(w|width|h|height|size|sz)=(\\d+)(?=&|$)")
        updated = queryDimRegex.replace(updated) { match ->
            val sep = match.groupValues[1]
            val key = match.groupValues[2]
            val existing = match.groupValues[3].toIntOrNull() ?: 0
            val desired = if (key == "h" || key == "height") targetHeightPx else targetWidthPx
            if (existing in 1 until desired) {
                "$sep$key=$desired"
            } else {
                match.value
            }
        }
        return updated
    }

    internal fun buildSizeCacheKey(upgradedUrl: String, targetW: Int, targetH: Int): ObjectKey {
        return ObjectKey("${upgradedUrl}#${targetW}x${targetH}")
    }

    fun loadChannelLogo(
        imageView: ImageView,
        logoUrl: String?,
        channelName: String,
        targetWidthPx: Int? = null,
        targetHeightPx: Int? = null
    ) {
        val fallback = createInitialsDrawable(channelName)
        val trimmed = com.frank.cleantvplayer.data.IptvOrgMetadataEnricher
            .resolveFallbackLogo(imageView.context, channelName, logoUrl)
            ?.trim()
        if (trimmed.isNullOrEmpty()) {
            Glide.with(imageView.context).clear(imageView)
            imageView.setImageDrawable(fallback)
            return
        }

        val isTv = DeviceModeManager.isTv(imageView.context)
        val (targetW, targetH) = resolveTargetLogoSizePx(isTv, targetWidthPx, targetHeightPx)
        val upgradedUrl = upgradeArtworkUrl(trimmed, targetW, targetH)

        val userAgent = ProviderConfig.load(imageView.context).userAgent
        val model: Any = if (upgradedUrl.startsWith("http://", ignoreCase = true) ||
            upgradedUrl.startsWith("https://", ignoreCase = true)
        ) {
            GlideUrl(upgradedUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
        } else {
            upgradedUrl
        }

        imageView.scaleType = ImageView.ScaleType.FIT_CENTER

        Glide.with(imageView.context)
            .load(model)
            .fitCenter()
            .override(targetW, targetH)
            .signature(buildSizeCacheKey(upgradedUrl, targetW, targetH))
            .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)
            .placeholder(fallback)
            .error(fallback)
            .into(imageView)
    }

    private class InitialsNameplateDrawable(
        private val initials: String,
        private val bgColor: Int
    ) : Drawable() {

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = bgColor
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#40FFFFFF")
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            rect.set(b.left + 1f, b.top + 1f, b.right - 1f, b.bottom - 1f)
            val radius = (minOf(b.width(), b.height()) * 0.14f).coerceAtLeast(4f)
            canvas.drawRoundRect(rect, radius, radius, bgPaint)
            canvas.drawRoundRect(rect, radius, radius, borderPaint)

            val minDim = minOf(b.width(), b.height()).toFloat()
            val factor = when {
                initials.length >= 4 -> 0.28f
                initials.length == 3 -> 0.33f
                else -> 0.38f
            }
            textPaint.textSize = (minDim * factor).coerceAtLeast(12f)
            val fm = textPaint.fontMetrics
            val y = b.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(initials, b.centerX().toFloat(), y, textPaint)
        }

        override fun setAlpha(alpha: Int) {
            bgPaint.alpha = alpha
            borderPaint.alpha = alpha
            textPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            bgPaint.colorFilter = colorFilter
            textPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
