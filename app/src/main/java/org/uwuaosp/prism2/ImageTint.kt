/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.prism2

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.ColorUtils
import kotlin.math.ceil

internal object ImageTint {
    private const val SAMPLE_EDGE = 32
    private const val HUE_BUCKETS = 18

    /** Extract a stable accent from the original image inside the committed crop, not the markup. */
    @JvmStatic
    fun pick(image: Bitmap, crop: Rect?): Int? {
        val source = crop ?: Rect(0, 0, image.width, image.height)
        if (source.isEmpty) return null
        val scale = SAMPLE_EDGE.toFloat() / maxOf(source.width(), source.height())
        val width = ceil(source.width() * scale).toInt().coerceAtLeast(1)
        val height = ceil(source.height() * scale).toInt().coerceAtLeast(1)
        val pixels = IntArray(width * height)
        val sample = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(sample).drawBitmap(image, source, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
            sample.getPixels(pixels, 0, width, 0, 0, width, height)
        } finally {
            sample.recycle()
        }
        val scores = FloatArray(HUE_BUCKETS)
        val counts = IntArray(HUE_BUCKETS)
        val hsv = FloatArray(3)
        for (pixel in pixels) {
            if (Color.alpha(pixel) < 128) continue
            Color.colorToHSV(pixel, hsv)
            if (hsv[1] < .19f || hsv[2] < .15f) continue
            val bucket = (hsv[0] * HUE_BUCKETS / 360f).toInt().coerceIn(0, HUE_BUCKETS - 1)
            scores[bucket] += hsv[1] * hsv[2]
            counts[bucket]++
        }
        fun neighbors(bucket: Int) =
            intArrayOf((bucket + HUE_BUCKETS - 1) % HUE_BUCKETS, bucket, (bucket + 1) % HUE_BUCKETS)
        val best = scores.indices.maxBy { i -> scores[i] + neighbors(i).sumOf { scores[it].toDouble() } }
        if (neighbors(best).sumOf { counts[it] } < ceil(pixels.size * .04f).toInt().coerceAtLeast(1)) {
            return null
        }
        return Color.HSVToColor(floatArrayOf((best + .5f) * 360f / HUE_BUCKETS, .55f, .85f))
    }

    /** Borrow the image hue while keeping the theme's lightness for legible controls. */
    fun harmonize(accent: Int, theme: Int): Int {
        val imageHsl = FloatArray(3)
        val themeHsl = FloatArray(3)
        ColorUtils.colorToHSL(accent, imageHsl)
        ColorUtils.colorToHSL(theme, themeHsl)
        imageHsl[1] = imageHsl[1].coerceIn(.38f, .62f)
        imageHsl[2] = themeHsl[2].coerceIn(.28f, .85f)
        return ColorUtils.HSLToColor(imageHsl)
    }
}
