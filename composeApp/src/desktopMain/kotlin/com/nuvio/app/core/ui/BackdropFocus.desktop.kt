package com.nuvio.app.core.ui

import coil3.BitmapImage
import coil3.Image
import coil3.toBitmap
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Pixmap
import org.jetbrains.skia.SamplingMode
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Desktop backdrop sampling for smart hero framing.
 *
 * The hero image itself is already decoded at display size (often the
 * original-size TMDB backdrop), so this must never materialize its full
 * pixel array: a 3840x2160 backdrop would be a ~33 MB IntArray plus the
 * box-filter pass over every pixel, on exactly the low-end machines the
 * framing has to stay cheap on. Instead the Skia bitmap is halved in
 * stages (bilinear at 2:1 is a good area average, unlike a single
 * bilinear jump from 3840 to 96 px, which aliases fine detail into
 * saliency noise) down to about twice the sample width, read back at
 * that small size, and finished with the exact area-average
 * [downsampleArgb] the other platforms use. Peak extra memory is the
 * first halved bitmap (~1/4 of the source, freed immediately), and the
 * result is capped at [MaxSamplePixels] however extreme the aspect
 * ratio, so [analyzeBackdropFocus] always runs on a tiny image. The
 * resulting profile is cached by URL in [BackdropFocusCache], so this
 * runs at most once per backdrop per session.
 *
 * Returns null (caller keeps the fallback alignment and reveals the
 * image immediately) for anything we cannot sample cheaply: unknown
 * Coil image types at large sizes, absurd source dimensions, or a
 * bitmap Skia cannot expose pixels for (e.g. GPU-backed).
 */

// A backdrop larger than this is not worth touching for framing; the
// fallback alignment is used instead of risking a huge allocation.
private const val MaxSourcePixels = 50_000_000L

// 96x128: a 16:9 backdrop samples to 96x54, a portrait poster used as a
// banner keeps ~90 columns, and a pathological tall/wide image is
// scaled down further instead of producing a huge sample.
private const val MaxSamplePixels = 12_288

// Unknown Coil image types are rasterized via toBitmap(), which draws
// at full size, so only allow that when the image is already small.
private const val MaxRasterizedPixels = 2_000_000L

private const val MaxTargetWidth = 256

internal actual fun sampleBackdropPixels(image: Image, targetWidth: Int): SampledPixels? {
    if (image.width <= 0 || image.height <= 0 || targetWidth <= 0) return null
    if (image.width.toLong() * image.height > MaxSourcePixels) return null

    var pixmap: Pixmap? = sourcePixmap(image) ?: return null
    var owned: Bitmap? = null
    try {
        val source = pixmap ?: return null
        var width = source.info.width
        var height = source.info.height
        if (width <= 0 || height <= 0) return null
        if (width.toLong() * height > MaxSourcePixels) return null

        // Final sample size: target width, never upscaled, pixel-capped.
        val scale = min(
            1.0,
            min(
                targetWidth.coerceAtMost(MaxTargetWidth).toDouble() / width,
                sqrt(MaxSamplePixels.toDouble() / (width.toLong() * height)),
            ),
        )
        val sampleWidth = max(1, (width * scale).toInt())
        val sampleHeight = max(1, (height * scale).toInt())

        // Stage-halve to ~2x the sample size; the last step to the
        // sample size is the exact box filter in downsampleArgb. When
        // the source is already that small this still makes one small
        // owned copy so the read-back below is uniform.
        while (owned == null || width > sampleWidth * 2 || height > sampleHeight * 2) {
            // Halve a dimension only while it is >2x its sample size, on
            // EVERY iteration: keeping it only on the first pass squashed
            // tall/poster artwork (500x750 -> ~90x94 instead of 90x135).
            val nextWidth = if (width <= sampleWidth * 2) {
                width
            } else {
                max(sampleWidth, ceil(width / 2.0).toInt())
            }
            val nextHeight = if (height <= sampleHeight * 2) {
                height
            } else {
                max(sampleHeight, ceil(height / 2.0).toInt())
            }
            val next = Bitmap()
            if (!next.allocPixels(ImageInfo.makeN32Premul(nextWidth, nextHeight))) {
                next.close()
                return null
            }
            val scaled = next.peekPixels()?.use { target ->
                pixmap?.scalePixels(target, SamplingMode.LINEAR) == true
            } ?: false
            pixmap?.close()
            pixmap = null
            owned?.close()
            owned = next
            if (!scaled) return null
            width = nextWidth
            height = nextHeight
            if (width > sampleWidth * 2 || height > sampleHeight * 2) {
                pixmap = next.peekPixels() ?: return null
            }
        }

        val bitmap = owned ?: return null
        val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.UNPREMUL)
        val bytes = bitmap.readPixels(info, width * 4) ?: return null
        val pixels = IntArray(width * height) { index ->
            val offset = index * 4
            (0xFF shl 24) or
                ((bytes[offset].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                (bytes[offset + 2].toInt() and 0xFF)
        }
        // Exact final size whenever either dimension is above sample size
        // (downsampleArgb preserves aspect from the target width).
        return if (width > sampleWidth || height > sampleHeight) {
            downsampleArgb(pixels, width, height, sampleWidth)
        } else {
            SampledPixels(pixels, width, height)
        }
    } finally {
        pixmap?.close()
        owned?.close()
    }
}

/**
 * Pixels of the already-decoded image without copying it at full size.
 * The returned [Pixmap] is a view the caller must close; closing it
 * does not free the underlying image, which Coil owns.
 */
private fun sourcePixmap(image: Image): Pixmap? = when (image) {
    // The normal desktop hero path: HighQualitySkiaImageDecoder and
    // Coil's own decoder both produce BitmapImage.
    is BitmapImage -> image.bitmap.peekPixels()
    // Animated backdrop (GIF / animated WebP): frame the first frame.
    is AnimatedSkiaImage -> image.firstFrame.peekPixels()
    // Anything else (e.g. a vector) only if rasterizing it is cheap.
    else -> if (image.width.toLong() * image.height <= MaxRasterizedPixels) {
        image.toBitmap().peekPixels()
    } else {
        null
    }
}
