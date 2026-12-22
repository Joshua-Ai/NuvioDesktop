package com.nuvio.app.core.ui

import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.NullRequestDataException
import coil3.request.maxBitmapSize
import coil3.size.Precision
import coil3.size.Scale
import coil3.size.Size
import com.nuvio.app.features.settings.PerformanceSettingsRepository

private val AlwaysPlaying: () -> Boolean = { true }
private val NeverPlaying: () -> Boolean = { false }
private val NeverHovered: State<Boolean> = mutableStateOf(false)
// Ceiling for Auto images only (see withDesktopImageOptions): layout size
// decides the decode below this, so full-screen art stays sharp without a
// 4K bitmap and small art never decodes anywhere near it.
private const val DesktopAutoMaxDecodeSizePx = 2048

// Performance mode hero cap: matches the TMDB w1280 backdrop cap, so
// non-TMDB artwork (addons, servers) cannot decode at original size either.
// Invisible under the hero gradients at low-end display resolutions, and a
// fraction of the texture memory of an unresized backdrop.
private const val PerformanceHeroMaxDecodeSizePx = 1280

// Normal-mode hero cap for the Disabled tier: full-bleed artwork keeps its
// look (invisible on a 1920x1280 Surface Go 2 panel, and at <=1440p) without
// a 3840px / ~33 MB texture per hero or details backdrop being re-sampled on
// every scroll frame. Matches the Auto tier ceiling above. Performance mode
// uses the tighter cap above.
private const val DesktopHeroMaxDecodeSizePx = 2048

@Composable
internal actual fun NuvioAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier,
    placeholder: Painter?,
    error: Painter?,
    fallback: Painter?,
    onLoading: ((AsyncImagePainter.State.Loading) -> Unit)?,
    onSuccess: ((AsyncImagePainter.State.Success) -> Unit)?,
    onError: ((AsyncImagePainter.State.Error) -> Unit)?,
    alignment: Alignment,
    contentScale: ContentScale,
    alpha: Float,
    colorFilter: ColorFilter?,
    filterQuality: FilterQuality?,
    clipToBounds: Boolean,
    desktopImageScaling: NuvioDesktopImageScaling,
    imageLoader: ImageLoader?,
    desktopAnimation: NuvioDesktopAnimation,
) {
    // Performance mode gates two things here: the unresized (hero) decode cap
    // below, and animated artwork. Only images affected by either subscribe,
    // so plain card/auto images pay nothing; toggling the setting re-requests
    // live heroes at the capped size and freezes/restores animation in place.
    val performanceModeEnabled = if (
        desktopImageScaling == NuvioDesktopImageScaling.Disabled ||
        desktopAnimation != NuvioDesktopAnimation.Off
    ) {
        val enabled by remember {
            PerformanceSettingsRepository.ensureLoaded()
            PerformanceSettingsRepository.effectiveEnabled
        }.collectAsStateWithLifecycle()
        enabled
    } else {
        false
    }

    // Animated GIF/WebP artwork is the most expensive decoration on low-end
    // hardware (frame decode threads + constant redraw for every visible
    // poster). In performance mode it renders as a static first frame: the
    // artwork and layout are unchanged, only the motion goes. Gating here,
    // at the desktop image layer, also covers the hardcoded Always sites
    // (hero, hover preview, profile, stream badges), not just posters. The
    // user's animated-artwork preference is untouched and returns when
    // performance mode is turned off.
    val effectiveAnimation = if (performanceModeEnabled) {
        NuvioDesktopAnimation.Off
    } else {
        desktopAnimation
    }

    // Hover tracking only exists for On hover, so the common case pays nothing for it.
    val hoverSource = if (effectiveAnimation == NuvioDesktopAnimation.OnHover) {
        remember { MutableInteractionSource() }
    } else {
        null
    }
    val hovered: State<Boolean> = hoverSource?.collectIsHoveredAsState() ?: NeverHovered
    val playing: () -> Boolean = when (effectiveAnimation) {
        NuvioDesktopAnimation.Always -> AlwaysPlaying
        NuvioDesktopAnimation.OnHover -> remember(hovered) { { hovered.value } }
        NuvioDesktopAnimation.Off -> NeverPlaying
    }
    val imageModifier =
        if (hoverSource != null) modifier.hoverable(hoverSource) else modifier
    val animated = effectiveAnimation != NuvioDesktopAnimation.Off

    val context = LocalPlatformContext.current
    val requestModel = remember(
        context,
        model,
        desktopImageScaling,
        animated,
        performanceModeEnabled,
    ) {
        model.withDesktopImageOptions(
            context = context,
            desktopImageScaling = desktopImageScaling,
            animated = animated,
            performanceModeEnabled = performanceModeEnabled,
        )
    }
    val transform: (AsyncImagePainter.State) -> AsyncImagePainter.State = remember(
        placeholder,
        error,
        fallback,
        playing,
    ) {
        transform@{ state ->
            when (state) {
                is AsyncImagePainter.State.Loading -> {
                    placeholder?.let { state.copy(painter = it) } ?: state
                }
                is AsyncImagePainter.State.Success -> {
                    val image = state.result.image
                    if (image is AnimatedSkiaImage) {
                        return@transform state.copy(painter = image.painter(playing))
                    }
                    state
                }
                is AsyncImagePainter.State.Error -> {
                    val fallbackPainter = if (state.result.throwable is NullRequestDataException) {
                        fallback ?: error
                    } else {
                        error
                    }
                    fallbackPainter?.let { state.copy(painter = it) } ?: state
                }
                AsyncImagePainter.State.Empty -> state
            }
        }
    }
    val onState: ((AsyncImagePainter.State) -> Unit)? = remember(onLoading, onSuccess, onError) {
        if (onLoading == null && onSuccess == null && onError == null) {
            null
        } else {
            { state ->
                when (state) {
                    is AsyncImagePainter.State.Loading -> onLoading?.invoke(state)
                    is AsyncImagePainter.State.Success -> onSuccess?.invoke(state)
                    is AsyncImagePainter.State.Error -> onError?.invoke(state)
                    AsyncImagePainter.State.Empty -> Unit
                }
            }
        }
    }

    AsyncImage(
        model = requestModel,
        imageLoader = imageLoader ?: SingletonImageLoader.get(context),
        contentDescription = contentDescription,
        modifier = imageModifier,
        transform = transform,
        onState = onState,
        alignment = alignment,
        contentScale = contentScale,
        alpha = alpha,
        colorFilter = colorFilter,
        filterQuality = filterQuality ?: FilterQuality.Medium,
        clipToBounds = clipToBounds,
    )
}

/**
 * Prepares the request. Animated playback is opt-in; the memory-cache key records it so an animated and a
 * still copy of one URL never share an entry.
 */
private fun Any?.withDesktopImageOptions(
    context: PlatformContext,
    desktopImageScaling: NuvioDesktopImageScaling,
    animated: Boolean,
    performanceModeEnabled: Boolean,
): Any? {
    if (this == null) return null

    val builder = if (this is ImageRequest) {
        newBuilder()
    } else {
        ImageRequest.Builder(context).data(this)
    }
    builder.apply {
        // Card/Disabled use Scale.FIT so the target bounds the LONG edge
        // (640px for cards, hero tier below) instead of Scale.FILL
        // exploding card RAM or uploading uncompressed 4K 33MB textures on
        // scroll. Disabled is the full-bleed hero tier: capped at 2560px,
        // or 1280px in performance mode, whatever host served the artwork.
        when (desktopImageScaling) {
            NuvioDesktopImageScaling.Card -> {
                size(DesktopCardDecodeSizePx)
                scale(Scale.FIT)
                precision(Precision.INEXACT)
            }
            NuvioDesktopImageScaling.Auto -> {
                // No size()/scale()/precision() override: Coil's AsyncImage
                // then resolves the decode size from the layout constraints
                // (density-aware, so a 40dp logo decodes at ~40dp in px, not
                // up to 2048px), derives Scale from the content scale (FILL
                // for Crop, so cropped art still fills its box sharply) and
                // defaults to Precision.INEXACT (never upscale past the
                // source). maxBitmapSize keeps the old 2048px ceiling for
                // full-screen or unbounded-constraint images, whose layout
                // size alone would decode at window/original size.
                maxBitmapSize(Size(DesktopAutoMaxDecodeSizePx, DesktopAutoMaxDecodeSizePx))
            }
            NuvioDesktopImageScaling.Disabled -> {
                size(
                    if (performanceModeEnabled) {
                        PerformanceHeroMaxDecodeSizePx
                    } else {
                        DesktopHeroMaxDecodeSizePx
                    },
                )
                scale(Scale.FIT)
                precision(Precision.INEXACT)
            }
        }
        if (animated) {
            extras[NuvioAnimatedImageKey] = true
            memoryCacheKeyExtra("nuvio.animated", "true")
        }
    }
    return builder.build()
}
