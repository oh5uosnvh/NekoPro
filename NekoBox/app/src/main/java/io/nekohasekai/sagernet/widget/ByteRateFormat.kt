package io.nekohasekai.sagernet.widget

import java.util.Locale

/** The control bar has a fixed kB/s unit. */
internal fun formatVpnRate(bytesPerSecond: Long?, locale: Locale = Locale.getDefault()): String =
    bytesPerSecond?.let { String.format(locale, "%.1f", it.coerceAtLeast(0L) / 1000.0) } ?: "--"
