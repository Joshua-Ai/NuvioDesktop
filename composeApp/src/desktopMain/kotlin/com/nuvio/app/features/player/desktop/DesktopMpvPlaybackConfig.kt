package com.nuvio.app.features.player.desktop

/**
 * mpv playback options applied from Kotlin through the native bridge
 * (`mpv_set_property_string`), on top of whatever the native bridge set as
 * pre-init options in `startMpv`.
 *
 * Why this layer exists: the Windows bridge picks its pre-init config from
 * hardware probes alone (unified-memory GPU -> `profile=fast`, low-end RAM ->
 * smaller demuxer cache). That misses two cases that matter on a Surface
 * Go 2-class machine:
 *
 *  - `profile=fast` gated on unified memory only: a low-end machine whose
 *    GPU is not unified (or whose unified probe fails) keeps the expensive
 *    spline36 + deband render path, while a powerful unified-memory desktop
 *    APU gets the fast profile's bilinear scaler and loses sharpness for
 *    nothing. The fast-profile *options* are therefore re-applied here,
 *    gated on effective performance mode instead (Auto = low-end detection,
 *    or the user's manual On/Off), which also makes a manual toggle reach
 *    the already-running player live.
 *  - `profile=fast` sets `scale=bilinear`/`cscale=bilinear`, which is
 *    visibly soft when 1080p is upscaled to the Go 2's 1920x1280 panel.
 *    Mitchell is nearly as cheap on an Intel UHD 615 and much sharper, so
 *    the performance tier overrides the scaler to mitchell and keeps the
 *    rest of the fast profile's invisible savings.
 *
 * The non-performance tier restores the bridge's beauty baseline
 * (spline36 + deband on Windows) so toggling performance mode off — or
 * running on a capable unified-memory machine — returns the exact previous
 * look. Options are ordered scaler-first so a rejected later option never
 * leaves the expensive scaler in place.
 */
internal fun desktopMpvPlaybackOptions(
    performanceEnabled: Boolean,
    hostOs: DesktopHostOs,
): List<Pair<String, String>> =
    if (performanceEnabled) {
        listOf(
            // Mitchell override of profile=fast's bilinear (see above).
            "scale" to "mitchell",
            "cscale" to "mitchell",
            // Downscaling is rare at 1080p on a 1920x1280 panel; bilinear
            // here is the one place softness is not noticeable.
            "dscale" to "bilinear",
            // Rest of profile=fast's lean vo/gpu settings.
            "deband" to "no",
            "correct-downscaling" to "no",
            "linear-downscaling" to "no",
            "sigmoid-upscaling" to "no",
            // gpu-next/libplacebo: hable is the cheap tone curve (bt.2390
            // is the beauty baseline); SDR mostly no-ops either way. The
            // Go 2 panel is 8-bit, so dither-depth=8 keeps dithering (no
            // banding) without paying for a deeper pipeline. Note
            // profile=fast's lever here is dither-depth=no; there is no
            // plain `dither` option to toggle.
            "tone-mapping" to "hable",
            "dither-depth" to "8",
            "temporal-dither" to "no",
            // Under CPU pressure, drop at the decoder as well as the VO
            // instead of producing late frames and bunching A/V sync
            // corrections into visible stutter. video-sync stays `audio`
            // (display-resample costs more than it saves on a Go 2).
            "framedrop" to "decoder+vo",
            // Software-fallback decode (codec/profile the iGPU cannot do,
            // e.g. AV1 / H.264 Hi10P on UHD 615): 2 threads leaves the
            // Go 2's other core for UI/controls, and skipping the loop
            // filter on non-keyframes is the difference between degraded
            // and non-realtime. Irrelevant when hwdec engages.
            "vd-lavc-threads" to "2",
            "vd-lavc-skiploopfilter" to "nonkey",
            // Demuxer cache sized for 4-8 GB: 64+16 MiB is still minutes of
            // a typical 1080p stream without pressuring RAM next to the JVM
            // heap and WebView2. Readahead is in seconds, so the byte cap
            // is what actually bounds memory; mpv's ~1s default idles at
            // the playhead, so any torrent/debrid hiccup stalls playback
            // despite the byte budget — 30s actually fills it ahead.
            "demuxer-max-bytes" to "64MiB",
            "demuxer-max-back-bytes" to "16MiB",
            "demuxer-readahead-secs" to "30",
            // Build a real cushion before starting/resuming instead of
            // playing the first frame and stalling on the second: pause
            // until 3s of media is cached, initially and after underruns.
            // For small well-seeded files this fills almost instantly.
            "cache-pause" to "yes",
            "cache-pause-initial" to "yes",
            "cache-pause-wait" to "3",
        )
    } else {
        listOf(
            "scale" to "spline36",
            "cscale" to "spline36",
            "dscale" to "mitchell",
            "deband" to "yes",
            "correct-downscaling" to "yes",
            "linear-downscaling" to "yes",
            "sigmoid-upscaling" to "yes",
            // Restore each bridge's pre-init tone mapping (Windows
            // bt.2390, macOS auto, Linux mpv default auto) and dither.
            "tone-mapping" to if (hostOs == DesktopHostOs.WINDOWS) "bt.2390" else "auto",
            "dither-depth" to "auto",
            "temporal-dither" to "yes",
            // mpv default; the AV1/Hi10P software-fallback path in the
            // controller re-applies decoder+vo for those codecs alone.
            "framedrop" to "vo",
            // Match each bridge's pre-init value: Windows pins 4 on
            // non-low-end, macOS/Linux use 0 (mpv auto).
            "vd-lavc-threads" to if (hostOs == DesktopHostOs.WINDOWS) "4" else "0",
            "vd-lavc-skiploopfilter" to "default",
            "demuxer-max-bytes" to "150MiB",
            "demuxer-max-back-bytes" to "50MiB",
            // Readahead stays 30s in both tiers: the byte cap bounds
            // memory, and a deep cushion is invisible when it works.
            "demuxer-readahead-secs" to "30",
            // mpv defaults: no initial pause, 1s resume cushion.
            "cache-pause" to "yes",
            "cache-pause-initial" to "no",
            "cache-pause-wait" to "1",
        )
    }

/**
 * Whether a live `hwdec-current` value means mpv negotiated a copy-back (or
 * legacy DXVA2) decode path on Windows that should be pinned to zero-copy
 * `d3d11va`. Only D3D11-family values qualify: they prove the D3D11 GPU API
 * is already active, so the pin cannot strand decode on the wrong adapter
 * the way pinning over e.g. `nvdec-copy` could. Plain `d3d11va` is already
 * zero-copy; `no`/blank is software decode, where the codec may simply be
 * unsupported by the iGPU and a pin would only force a decoder re-init.
 */
internal fun desktopMpvHwdecNeedsZeroCopyPin(hwdecCurrent: String): Boolean =
    hwdecCurrent.trim().lowercase() in setOf("d3d11va-copy", "dxva2", "dxva2-copy")

/** True only for a confirmed software decode (`no`); blank is "not up yet". */
internal fun desktopMpvIsSoftwareDecode(hwdecCurrent: String): Boolean =
    hwdecCurrent.trim().lowercase() == "no"

/**
 * Whether a confirmed software decode is one of the codecs a Go 2-class
 * iGPU cannot hardware-decode at all — AV1 (no UHD 615 support) or H.264
 * Hi10P (10-bit) — and therefore needs the graceful-degradation fallback
 * (`vd-lavc-skiploopfilter=nonkey` + `framedrop=decoder+vo`) even outside
 * performance mode. 1080p software AV1/HEVC on a 4425Y will not hold
 * realtime at full loop filtering; this degrades instead of drifting.
 * Hi10P is detected via codec profile ("High 10") or a 10-bit pixel
 * format, whichever mpv reports.
 */
internal fun desktopMpvNeedsSoftwareFallbackTuning(
    codec: String,
    codecProfile: String,
    pixelFormat: String,
    hwdecCurrent: String,
): Boolean {
    if (!desktopMpvIsSoftwareDecode(hwdecCurrent)) return false
    return when (codec.trim().lowercase()) {
        "av1" -> true
        "h264" -> codecProfile.contains("high 10", ignoreCase = true) ||
            pixelFormat.contains("10")
        else -> false
    }
}

/** Applies [desktopMpvPlaybackOptions]; returns the names mpv rejected. */
internal fun applyDesktopMpvPlaybackOptions(
    handle: Long,
    performanceEnabled: Boolean,
    hostOs: DesktopHostOs,
    setProperty: (Long, String, String) -> Boolean,
): List<String> =
    desktopMpvPlaybackOptions(performanceEnabled, hostOs)
        .filterNot { (name, value) -> runCatching { setProperty(handle, name, value) }.getOrDefault(false) }
        .map { (name, _) -> name }
