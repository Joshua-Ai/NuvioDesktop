package com.nuvio.app.core.ui.background

/**
 * App background image + Glass UI subset (adapted from Enhanced).
 *
 * Desktop differences: the background image can be shown without glass.
 * Glass matches its settings copy ("cards, sheets and dialogs"): card
 * surfaces take the preset card alpha and sheet/dialog/popover surfaces
 * the overlay alpha (token-level, so no per-card draw cost), while
 * navigation/dialogs additionally draw the pre-blurred slice via
 * [Modifier.appGlassBackdrop]. Performance mode keeps both (the static,
 * pre-blurred slice is one small textured quad) and instead drops the
 * expensive parts around them: live Haze blur (see [rememberLiveBlurEnabled]),
 * the global text-shadow pass, and full-size background decode. Default is
 * off (no image, no glass).
 * The manual small-bitmap blur is kept instead of the backdrop library so
 * the effect stays cheap and predictable on low-end hardware.
 */

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.nuvio.app.core.ui.LocalNuvioThemeTokens
import com.nuvio.app.core.ui.NuvioAsyncImage
import com.nuvio.app.core.ui.NuvioDesktopImageScaling
import com.nuvio.app.core.ui.NuvioThemeTokens
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.details.components.loadedBackdropImageBitmap
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

internal expect fun ImageRequest.Builder.softwareBitmap(): ImageRequest.Builder

@Immutable
internal data class GlassUiStyle(
    val cardAlpha: Float,
    val overlayAlpha: Float,
    val dim: Float,
    val hairlineAlpha: Float,
)

internal fun GlassUiPreset.style(): GlassUiStyle = when (this) {
    GlassUiPreset.DARK -> GlassUiStyle(cardAlpha = 0.72f, overlayAlpha = 0.88f, dim = 0.50f, hairlineAlpha = 0.08f)
    GlassUiPreset.BALANCED -> GlassUiStyle(cardAlpha = 0.54f, overlayAlpha = 0.80f, dim = 0.35f, hairlineAlpha = 0.12f)
    GlassUiPreset.VIVID -> GlassUiStyle(cardAlpha = 0.36f, overlayAlpha = 0.70f, dim = 0.22f, hairlineAlpha = 0.18f)
}

private const val DefaultBackgroundDim = 0.40f
private const val PerformanceExtraDim = 0.08f

@Stable
internal class AppBackgroundGeometry {
    var origin by mutableStateOf(Offset.Zero)
    var size by mutableStateOf(IntSize.Zero)
}

@Immutable
internal data class AppGlass(
    val blurred: ImageBitmap?,
    val dim: Float,
    val hairlineAlpha: Float,
    val geometry: AppBackgroundGeometry,
    val glassEnabled: Boolean,
)

internal val LocalAppGlass = staticCompositionLocalOf<AppGlass?> { null }

val LocalAppBackgroundActive = staticCompositionLocalOf { false }

@Composable
internal fun AppBackgroundHost(content: @Composable () -> Unit) {
    val config by remember {
        AppBackgroundRepository.ensureLoaded()
        AppBackgroundRepository.config
    }.collectAsStateWithLifecycle()
    val suspendCount by AppBackgroundRepository.suspended.collectAsStateWithLifecycle()
    val performanceMode by PerformanceSettingsRepository.effectiveEnabled
        .collectAsStateWithLifecycle()
    // Config is profile-scoped; reload when the active profile changes.
    val profileState by ProfileRepository.state.collectAsStateWithLifecycle()
    LaunchedEffect(profileState.activeProfile?.profileIndex) {
        AppBackgroundRepository.reload()
    }
    // Performance mode keeps the chosen background + static glass (cheap:
    // one capped decode, one 40px pre-blurred slice); it only caps the
    // decode below and drops text shadows. Glass also works with no image:
    // surfaces fall back to a translucent static fill + sheen + hairline.
    val model = remember(config.source, config.url, config.localFile) {
        config.imageModel()
    }
    val glassStyle = if (config.glassEnabled) config.glassPreset.style() else null
    // Stronger dim in performance mode compensates for the dropped
    // text-shadow pass, keeping readability without per-glyph shadows.
    val dim = ((glassStyle?.dim ?: DefaultBackgroundDim) +
        if (performanceMode && model != null) PerformanceExtraDim else 0f).coerceAtMost(0.65f)
    val baseTokens = MaterialTheme.nuvio
    val baseScheme = MaterialTheme.colorScheme
    val geometry = remember { AppBackgroundGeometry() }
    // The blurred bitmap only feeds glass surfaces; background-only users
    // must not pay the extra decode + blur.
    // Paused while suspended (player): a config change during playback
    // must not fetch/decode/blur behind the player. Retained bitmap is
    // kept, so resume does not flash.
    val blurred = rememberBlurredBackground(
        model = if (glassStyle != null) model else null,
        paused = suspendCount > 0,
    )

    val hasImage = model != null
    val tokens = remember(baseTokens, hasImage, glassStyle) { baseTokens.withAppBackground(hasImage, glassStyle) }
    val scheme = remember(baseScheme, hasImage, glassStyle) { baseScheme.withAppBackground(hasImage, glassStyle) }
    val glass = remember(blurred, dim, glassStyle, geometry, hasImage) {
        if (glassStyle == null && !hasImage) {
            null
        } else {
            AppGlass(
                blurred = blurred,
                dim = dim,
                hairlineAlpha = glassStyle?.hairlineAlpha ?: 0.10f,
                geometry = geometry,
                glassEnabled = glassStyle != null,
            )
        }
    }
    val baseTypography = MaterialTheme.typography
    val typography = remember(baseTypography, hasImage, performanceMode) {
        if (hasImage && !performanceMode) baseTypography.withTextShadow() else baseTypography
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                val origin = it.positionOnScreen()
                if (geometry.origin != origin) geometry.origin = origin
                if (geometry.size != it.size) geometry.size = it.size
            },
    ) {
        if (model != null && suspendCount == 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(baseTokens.colors.background),
            ) {
                NuvioAsyncImage(
                    model = model,
                    contentDescription = "",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    // Auto caps decode at 2048px; the Disabled hero tier
                    // caps at 2560px, or 1280px in performance mode, on
                    // desktop (invisible under the dim + glass), so pick
                    // per mode instead of paying full-res in perf mode.
                    desktopImageScaling = if (performanceMode) {
                        NuvioDesktopImageScaling.Disabled
                    } else {
                        NuvioDesktopImageScaling.Auto
                    },
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = dim)),
                )
            }
        }
        CompositionLocalProvider(
            LocalNuvioThemeTokens provides tokens,
            LocalAppGlass provides glass,
            LocalAppBackgroundActive provides hasImage,
        ) {
            MaterialTheme(
                colorScheme = scheme,
                typography = typography,
                shapes = MaterialTheme.shapes,
                content = content,
            )
        }
    }
}

private val ReadableTextShadow = Shadow(
    color = Color.Black.copy(alpha = 0.55f),
    offset = Offset(0f, 1f),
    blurRadius = 6f,
)

private fun TextStyle.shadowed(): TextStyle = copy(shadow = ReadableTextShadow)

private fun Typography.withTextShadow(): Typography = copy(
    displayLarge = displayLarge.shadowed(),
    displayMedium = displayMedium.shadowed(),
    displaySmall = displaySmall.shadowed(),
    headlineLarge = headlineLarge.shadowed(),
    headlineMedium = headlineMedium.shadowed(),
    headlineSmall = headlineSmall.shadowed(),
    titleLarge = titleLarge.shadowed(),
    titleMedium = titleMedium.shadowed(),
    titleSmall = titleSmall.shadowed(),
    bodyLarge = bodyLarge.shadowed(),
    bodyMedium = bodyMedium.shadowed(),
    bodySmall = bodySmall.shadowed(),
    labelLarge = labelLarge.shadowed(),
    labelMedium = labelMedium.shadowed(),
    labelSmall = labelSmall.shadowed(),
)

private fun Color.glass(alpha: Float): Color = copy(alpha = this.alpha * alpha)

internal fun NuvioThemeTokens.withAppBackground(hasImage: Boolean, glass: GlassUiStyle?): NuvioThemeTokens {
    if (!hasImage && glass == null) return this
    var c = colors
    if (hasImage) {
        c = c.copy(
            background = Color.Transparent,
            backgroundAmoled = Color.Transparent,
            textSecondary = Color.White.copy(alpha = 0.88f),
            textMuted = Color.White.copy(alpha = 0.78f),
            textDisabled = Color.White.copy(alpha = 0.55f),
        )
    }
    if (glass != null) {
        // Cards/sheets/dialogs as the copy promises, at token level:
        // translucent fills over the dimmed background (or the solid
        // theme background without an image) cost nothing per card,
        // unlike a blurred slice per surface on low-end hardware.
        // Navigation/dialogs additionally draw the pre-blurred slice.
        c = c.copy(
            surface = c.surface.glass(glass.cardAlpha),
            surfaceElevated = c.surfaceElevated.glass(glass.cardAlpha),
            surfaceCard = c.surfaceCard.glass(glass.cardAlpha),
            surfaceSheet = c.surfaceSheet.glass(glass.overlayAlpha),
            surfaceDialog = c.surfaceDialog.glass(glass.overlayAlpha),
            surfacePopover = c.surfacePopover.glass(glass.overlayAlpha),
        )
    }
    return copy(colors = c)
}

private fun ColorScheme.withAppBackground(hasImage: Boolean, glass: GlassUiStyle?): ColorScheme {
    if (!hasImage && glass == null) return this
    var s = this
    if (hasImage) {
        s = s.copy(
            background = Color.Transparent,
            onSurfaceVariant = Color.White.copy(alpha = 0.85f),
        )
    }
    if (glass != null) {
        // Mirror the token alphas for Material components (cards, menus,
        // sheets) that read the colour scheme instead of Nuvio tokens.
        s = s.copy(
            surface = surface.glass(glass.cardAlpha),
            surfaceVariant = surfaceVariant.glass(glass.cardAlpha),
            surfaceContainerLowest = surfaceContainerLowest.glass(glass.cardAlpha),
            surfaceContainerLow = surfaceContainerLow.glass(glass.cardAlpha),
            surfaceContainer = surfaceContainer.glass(glass.cardAlpha),
            surfaceContainerHigh = surfaceContainerHigh.glass(glass.overlayAlpha),
            surfaceContainerHighest = surfaceContainerHighest.glass(glass.overlayAlpha),
        )
    }
    return s
}

@Composable
internal fun Modifier.appGlassBackdrop(shape: Shape, alpha: Float = 1f): Modifier {
    // Remember before any early return: alpha animates across the
    // threshold (sidebar expansion), so slot order must not change.
    val origin = remember { mutableStateOf(Offset.Unspecified) }
    val glass = LocalAppGlass.current?.takeIf { it.glassEnabled } ?: return this
    // Surfaces that fade their fill out (collapsed sidebar over the home
    // hero) must fade the slice too, or a blurred strip stays painted
    // over the art at fill alpha 0.
    val sliceAlpha = alpha.coerceIn(0f, 1f)
    if (sliceAlpha <= 0.005f) return this
    return this
        .onGloballyPositioned {
            val position = it.positionOnScreen()
            if (origin.value != position) origin.value = position
        }
        .drawWithContent {
            val outline = shape.createOutline(size, layoutDirection, this)
            clipPath(Path().apply { addOutline(outline) }) {
                if (glass.blurred != null) {
                    drawBlurredSlice(glass, origin.value, sliceAlpha)
                } else {
                    // Static glass without a bitmap (no background image, or
                    // blur still computing): translucent fill reads as
                    // frosted over whatever is behind, at fill cost only.
                    drawRect(Color(0xFF1C1C1E).copy(alpha = 0.55f * sliceAlpha))
                    drawRect(Color.White.copy(alpha = 0.05f * sliceAlpha))
                }
            }
            drawContent()
            drawOutline(
                outline = outline,
                color = Color.White.copy(alpha = glass.hairlineAlpha * sliceAlpha),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
}

private fun DrawScope.drawBlurredSlice(glass: AppGlass, position: Offset, alpha: Float = 1f) {
    val image = glass.blurred ?: return
    val rootSize = glass.geometry.size
    if (rootSize.width <= 0 || position.isUnspecified) return
    val scale = max(rootSize.width / image.width.toFloat(), rootSize.height / image.height.toFloat())
    val drawnWidth = image.width * scale
    val drawnHeight = image.height * scale
    val left = (rootSize.width - drawnWidth) / 2f - (position.x - glass.geometry.origin.x)
    val top = (rootSize.height - drawnHeight) / 2f - (position.y - glass.geometry.origin.y)
    drawImage(
        image = image,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(image.width, image.height),
        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
        dstSize = IntSize(drawnWidth.roundToInt(), drawnHeight.roundToInt()),
        alpha = alpha,
        filterQuality = FilterQuality.Low,
    )
    drawRect(
        color = Color.Black.copy(alpha = glass.dim * alpha),
        topLeft = Offset(left, top),
        size = Size(drawnWidth, drawnHeight),
    )
}

private const val BlurWidthPx = 40
private const val BlurRadiusPx = 2
private const val BlurPasses = 3

@Composable
private fun rememberBlurredBackground(model: String?, paused: Boolean = false): ImageBitmap? {
    val context = LocalPlatformContext.current
    val density = LocalDensity.current
    var blurred by remember(model) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(model, paused) {
        if (model == null || paused) return@LaunchedEffect
        val request = ImageRequest.Builder(context)
            .data(model)
            .size(BlurWidthPx * 3, BlurWidthPx * 6)
            .softwareBitmap()
            .build()
        val result = SingletonImageLoader.get(context).execute(request) as? SuccessResult ?: return@LaunchedEffect
        // Box blur + per-pixel rebuild off the main thread; cancellation of
        // this effect (glass/model change) abandons the assignment.
        blurred = withContext(Dispatchers.Default) {
            runCatching {
                val bitmap = loadedBackdropImageBitmap(result)
                if (bitmap != null) {
                    blurBitmap(density, bitmap.width.toFloat(), bitmap.height.toFloat()) { size ->
                        drawImage(
                            image = bitmap,
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(bitmap.width, bitmap.height),
                            dstOffset = IntOffset.Zero,
                            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                            filterQuality = FilterQuality.Low,
                        )
                    }
                } else {
                    val painter: Painter = result.image.asPainter(context)
                    val intrinsic = painter.intrinsicSize
                    blurBitmap(density, intrinsic.width, intrinsic.height) { size ->
                        with(painter) { draw(size) }
                    }
                }
            }.getOrNull()
        }
    }
    return blurred
}

private fun blurBitmap(
    density: Density,
    sourceWidth: Float,
    sourceHeight: Float,
    drawSource: DrawScope.(Size) -> Unit,
): ImageBitmap {
    val aspect = if (sourceWidth > 0f && sourceHeight > 0f) sourceHeight / sourceWidth else 2f
    val width = BlurWidthPx
    val height = (width * aspect).roundToInt().coerceIn(16, BlurWidthPx * 4)
    val small = ImageBitmap(width, height)
    val size = Size(width.toFloat(), height.toFloat())
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(small), size) { drawSource(size) }

    val pixels = IntArray(width * height)
    small.readPixels(pixels)
    repeat(BlurPasses) { boxBlur(pixels, width, height, BlurRadiusPx) }

    val output = ImageBitmap(width, height)
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(output), size) {
        for (y in 0 until height) {
            for (x in 0 until width) {
                drawRect(
                    color = Color(pixels[y * width + x]).copy(alpha = 1f),
                    topLeft = Offset(x.toFloat(), y.toFloat()),
                    size = Size(1f, 1f),
                )
            }
        }
    }
    return output
}

private fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int) {
    val temp = IntArray(pixels.size)
    fun pass(src: IntArray, dst: IntArray, horizontal: Boolean) {
        val outer = if (horizontal) height else width
        val inner = if (horizontal) width else height
        for (o in 0 until outer) {
            for (i in 0 until inner) {
                var r = 0
                var g = 0
                var b = 0
                var n = 0
                for (k in -radius..radius) {
                    val j = (i + k).coerceIn(0, inner - 1)
                    val c = if (horizontal) src[o * width + j] else src[j * width + o]
                    r += (c shr 16) and 0xFF
                    g += (c shr 8) and 0xFF
                    b += c and 0xFF
                    n++
                }
                val value = (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
                if (horizontal) dst[o * width + i] = value else dst[i * width + o] = value
            }
        }
    }
    pass(pixels, temp, horizontal = true)
    pass(temp, pixels, horizontal = false)
}

@Composable
internal fun isGlassUiActive(): Boolean = LocalAppGlass.current?.glassEnabled == true

/**
 * Whether live (Haze) backdrop blur may run. Performance mode replaces it
 * with the static glass treatment above (pre-blurred slice or translucent
 * fill + sheen + hairline): same frosted look, no per-frame capture/blur
 * pass over scrolling content on low-end GPUs. Collects the effective
 * setting so toggling performance mode applies live.
 */
@Composable
internal fun rememberLiveBlurEnabled(): Boolean {
    val performanceMode by remember {
        PerformanceSettingsRepository.ensureLoaded()
        PerformanceSettingsRepository.effectiveEnabled
    }.collectAsStateWithLifecycle()
    return !performanceMode
}
