package com.nuvio.app.core.logging

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// SimpleDateFormat is not thread-safe and allocating one per log entry is
// pure overhead while capture is on (the moment we are diagnosing lag);
// one formatter per thread, reused.
// Anonymous subclass, not ThreadLocal.withInitial: that needs API 26 and
// minSdk is 24.
private val timestampFormat = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
}

internal actual fun currentInAppLogTimestamp(): String =
    timestampFormat.get().format(Date())
