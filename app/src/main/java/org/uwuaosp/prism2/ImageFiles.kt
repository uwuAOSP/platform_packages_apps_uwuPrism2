/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.prism2

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore.Images.Media
import android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
import java.io.IOException
import kotlin.math.sqrt

internal object ImageFiles {
    fun read(resolver: ContentResolver, uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (w, h) = info.size.run { width to height }
            val factor = minOf(1.0, 8192.0 / maxOf(w, h), sqrt(12_000_000.0 / (w.toLong() * h)))
            if (factor < 1) decoder.setTargetSize(
                (w * factor).toInt().coerceAtLeast(1), (h * factor).toInt().coerceAtLeast(1)
            )
        }

    fun overwriteOrWrite(resolver: ContentResolver, target: Uri?, bitmap: Bitmap): Uri {
        if (target != null) {
            val format = when (resolver.getType(target)?.lowercase()) {
                "image/jpeg", "image/jpg" -> Bitmap.CompressFormat.JPEG
                "image/webp" -> Bitmap.CompressFormat.WEBP_LOSSY
                else -> Bitmap.CompressFormat.PNG
            }
            val quality = if (format == Bitmap.CompressFormat.PNG) 100 else 95
            val overwritten = runCatching {
                val stream = runCatching { resolver.openOutputStream(target, "wt") }.getOrNull()
                    ?: resolver.openOutputStream(target, "w")
                    ?: throw IOException("Unable to open target")
                stream.use {
                    if (!bitmap.compress(format, quality, it)) {
                        throw IOException("Unable to encode image")
                    }
                }
            }.isSuccess
            if (overwritten) return target
        }
        return write(resolver, bitmap)
    }

    fun write(resolver: ContentResolver, bitmap: Bitmap): Uri {
        val values = ContentValues().apply {
            put(Media.DISPLAY_NAME, "Prism2-${System.currentTimeMillis()}.png")
            put(Media.MIME_TYPE, "image/png")
            put(Media.RELATIVE_PATH, "Pictures/Prism2")
            put(Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(Media.getContentUri(VOLUME_EXTERNAL_PRIMARY), values)
            ?: throw IOException("Unable to create export")
        try {
            resolver.openOutputStream(uri)?.use {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                    throw IOException("Unable to encode PNG")
                }
            } ?: throw IOException("Unable to open export")
            if (resolver.update(uri, ContentValues().apply { put(Media.IS_PENDING, 0) }, null, null) == 0) {
                throw IOException("Unable to publish export")
            }
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
        return uri
    }
}
