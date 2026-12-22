package com.nuvio.app.features.player.desktop

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopCache
import java.io.File

/**
 * Anime4K for desktop mpv: bundled GLSL shaders (Enhanced's iOS set)
 * extracted once, applied through mpv's `glsl-shaders` property.
 *
 * Preset chains match Enhanced's labels exactly (IosAnimeShaders):
 * 0 Off, 1 Fast, 2 Soft & Clear, 3 Sharp & Detailed. Like Enhanced, the
 * Soft/Sharp chains downgrade to Fast for sources above 1080p (their
 * settings descriptions promise "uses Fast above 1080p").
 *
 * Default off; performance mode forces off in the runtime binding.
 * Anime-only gating needs content metadata the shader layer does not have:
 * callers that know it should use [apply] with `animeContent`/`allMedia`
 * (Enhanced: active only when anime, unless the all-media toggle is on).
 * The two-argument [apply] kept for the current controller call site
 * cannot gate, so wiring the gated overload is required for parity.
 */
internal object DesktopAnimeShaders {
    private val log = Logger.withTag("DesktopAnimeShaders")

    private const val CLAMP_SHADER = "Anime4K_Clamp_Highlights.glsl"
    private const val RESTORE_S_SHADER = "Anime4K_Restore_CNN_S.glsl"
    private const val RESTORE_M_SHADER = "Anime4K_Restore_CNN_M.glsl"
    private const val DARKEN_SHADER = "Anime4K_Darken_HQ.glsl"
    private const val THIN_SHADER = "Anime4K_Thin_HQ.glsl"
    private const val UPSCALE_S_SHADER = "Anime4K_Upscale_CNN_x2_S.glsl"
    private const val UPSCALE_M_SHADER = "Anime4K_Upscale_CNN_x2_M.glsl"
    private const val DOWNSCALE_X2_SHADER = "Anime4K_AutoDownscalePre_x2.glsl"
    private const val DOWNSCALE_X4_SHADER = "Anime4K_AutoDownscalePre_x4.glsl"
    private const val FINAL_SHARPEN_SHADER = "Nuvio_Line_Sharpen.glsl"
    private const val UPSCALE_CONDITION =
        "//!WHEN OUTPUT.w MAIN.w / 1.200 > OUTPUT.h MAIN.h / 1.200 > *"

    // Enhanced thresholds: strictly above 1080p counts as high resolution.
    private const val HIGH_RESOLUTION_MIN_HEIGHT = 1081
    private const val HIGH_RESOLUTION_MIN_WIDTH = 1921

    /** Every bundled shader; extracted as one set so the versioned cache
     * directory (and therefore the paths mpv compiled) stays stable when
     * the preset changes instead of pruning the previous preset's files. */
    private val allShaderNames = listOf(
        CLAMP_SHADER,
        RESTORE_S_SHADER,
        RESTORE_M_SHADER,
        DARKEN_SHADER,
        THIN_SHADER,
        UPSCALE_S_SHADER,
        UPSCALE_M_SHADER,
        DOWNSCALE_X2_SHADER,
        DOWNSCALE_X4_SHADER,
        FINAL_SHARPEN_SHADER,
    )

    internal fun shaderNames(presetIndex: Int): List<String> = when (presetIndex) {
        // Fast
        1 -> listOf(
            RESTORE_S_SHADER,
            DARKEN_SHADER,
            THIN_SHADER,
            UPSCALE_S_SHADER,
            FINAL_SHARPEN_SHADER,
        )
        // Soft & Clear
        2 -> listOf(
            CLAMP_SHADER,
            RESTORE_M_SHADER,
            UPSCALE_M_SHADER,
            DOWNSCALE_X2_SHADER,
            DOWNSCALE_X4_SHADER,
            UPSCALE_S_SHADER,
        )
        // Sharp & Detailed
        3 -> listOf(
            CLAMP_SHADER,
            RESTORE_M_SHADER,
            UPSCALE_M_SHADER,
            DOWNSCALE_X2_SHADER,
            DOWNSCALE_X4_SHADER,
            RESTORE_S_SHADER,
            UPSCALE_S_SHADER,
            FINAL_SHARPEN_SHADER,
        )
        else -> emptyList()
    }

    internal fun isHighResolutionSource(width: Int, height: Int): Boolean =
        height >= HIGH_RESOLUTION_MIN_HEIGHT || width >= HIGH_RESOLUTION_MIN_WIDTH

    internal fun presetForSource(presetIndex: Int, highResolutionSource: Boolean): Int =
        if (highResolutionSource && presetIndex > 1) 1 else presetIndex.coerceIn(0, 3)

    // Anime/all-media/performance gating lives in the common
    // BindAnimeEnhancementEffects, which passes an already-gated preset
    // index; there is deliberately no second gate here to drift from it.

    // Last chain string successfully handed to mpv, per handle. Re-applying
    // the identical `glsl-shaders` value makes mpv recompile every shader;
    // the controller re-applies pending settings on subtitle-track changes,
    // which must not cost a recompile (or a hitch) when nothing changed.
    private val appliedChainByHandle = mutableMapOf<Long, String>()
    private val requestedPresetByHandle = mutableMapOf<Long, Int>()

    /**
     * Applies [presetIndex] to [handle], downgrading to Fast when the
     * loaded source is above 1080p. Returns false when mpv rejects it.
     * A no-op (returns true) when the effective chain is already applied.
     */
    @Synchronized
    fun apply(handle: Long, presetIndex: Int): Boolean {
        val requested = presetIndex.coerceIn(0, 3)
        requestedPresetByHandle[handle] = requested
        val (width, height) = sourceSize(handle)
        val effective = presetForSource(requested, isHighResolutionSource(width, height))
        val applied = applyChain(handle, effective)
        if (applied && requested > 1 && width <= 0 && height <= 0) {
            // Source size not known yet (apply raced the load): the full
            // chain is on for now, so re-check once mpv knows the size and
            // downgrade then if this turns out to be a >1080p source.
            scheduleHighResolutionDowngrade(handle, requested)
        }
        return applied
    }

    @Synchronized
    private fun applyChain(handle: Long, effectivePreset: Int): Boolean {
        val names = shaderNames(effectivePreset)
        val chain = if (names.isEmpty()) {
            ""
        } else {
            val paths = runCatching { extract(names) }.onFailure { error ->
                log.w(error) { "failed to extract Anime4K shaders" }
            }.getOrNull() ?: return false
            // mpv list separator: ';' on Windows (drive letters contain ':'), ':' elsewhere.
            val separator = if (DesktopHostOs.current == DesktopHostOs.WINDOWS) ";" else ":"
            paths.joinToString(separator)
        }
        if (appliedChainByHandle[handle] == chain && chainStillApplied(handle, names)) return true
        val ok = NativePlayerBridge.setStringProperty(handle, "glsl-shaders", chain)
        if (ok) {
            appliedChainByHandle[handle] = chain
        } else {
            appliedChainByHandle.remove(handle)
            log.w { "mpv rejected glsl-shaders preset=$effectivePreset" }
        }
        return ok
    }

    /**
     * Guards the applied-chain cache against handle reuse: a disposed
     * player's handle value can be recycled by a new player that has no
     * shaders, and trusting the cache alone would skip applying them.
     */
    private fun chainStillApplied(handle: Long, names: List<String>): Boolean {
        val current = runCatching { NativePlayerBridge.stringProperty(handle, "glsl-shaders") }
            .getOrNull() ?: return true
        return if (names.isEmpty()) {
            names.none { it in current } && !current.contains(".glsl")
        } else {
            names.all { it in current }
        }
    }

    private fun sourceSize(handle: Long): Pair<Int, Int> {
        fun property(name: String): Int =
            runCatching { NativePlayerBridge.stringProperty(handle, name) }
                .getOrDefault("")
                .toIntOrNull()
                ?.takeIf { it > 0 }
                ?: 0
        return property("video-params/w") to property("video-params/h")
    }

    private fun scheduleHighResolutionDowngrade(handle: Long, requestedPreset: Int) {
        Thread({
            repeat(HIGH_RESOLUTION_POLL_ATTEMPTS) {
                Thread.sleep(HIGH_RESOLUTION_POLL_INTERVAL_MS)
                val stillRequested = synchronized(this) {
                    requestedPresetByHandle[handle] == requestedPreset
                }
                if (!stillRequested) return@Thread
                val (width, height) = sourceSize(handle)
                if (width > 0 || height > 0) {
                    if (isHighResolutionSource(width, height)) {
                        synchronized(this) {
                            if (requestedPresetByHandle[handle] == requestedPreset) {
                                applyChain(handle, 1)
                            }
                        }
                    }
                    return@Thread
                }
            }
        }, "nuvio-anime4k-hires-check").apply { isDaemon = true }.start()
    }

    private fun extract(names: List<String>): List<String> {
        val resources = allShaderNames.associateWith { name ->
            val bytes = DesktopAnimeShaders::class.java.getResourceAsStream("/anime4k/$name")
                ?.use { it.readBytes() }
                ?: error("Missing Anime4K shader resource: $name")
            // Enhanced rewrites the upscale passes so they also run when the
            // output is below the 2560x1440 minimum target (e.g. a 1080p
            // window still gets the 2x upscale instead of a plain scale).
            if (name == UPSCALE_S_SHADER || name == UPSCALE_M_SHADER) {
                withMinimumUpscaleTarget(bytes.decodeToString()).toByteArray()
            } else {
                bytes
            }
        }
        val directory = DesktopCache.installVersionedFiles("anime4k", resources).toFile()
        return names.map { name -> File(directory, name).absolutePath }
    }

    internal fun withMinimumUpscaleTarget(source: String): String {
        val condition = "$UPSCALE_CONDITION " +
            "2560 MAIN.w / 1.200 > 1440 MAIN.h / 1.200 > * + " +
            "1440 MAIN.w / 1.200 > 2560 MAIN.h / 1.200 > * + 0 >"
        return source.replace(UPSCALE_CONDITION + "\n", condition + "\n")
    }

    private const val HIGH_RESOLUTION_POLL_ATTEMPTS = 60
    private const val HIGH_RESOLUTION_POLL_INTERVAL_MS = 500L
}
