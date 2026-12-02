package io.nekohasekai.sagernet.widget

import java.util.Locale

internal data class VpnRate(val value: String, val unit: String) {
    override fun toString() = "$value $unit"
}

private val rateUnits = arrayOf("kB/s", "MB/s", "GB/s", "TB/s", "PB/s", "EB/s")

internal fun formatVpnRate(bytesPerSecond: Long?, locale: Locale = Locale.getDefault()): VpnRate {
    if (bytesPerSecond == null) return VpnRate("--", rateUnits[0])
    var value = bytesPerSecond.coerceAtLeast(0L) / 1000.0
    var unit = 0
    // Promote at the point where rounding to one decimal would display 1000.0.
    while (value >= 999.95 && unit < rateUnits.lastIndex) {
        value /= 1000.0
        unit++
    }
    return VpnRate(String.format(locale, "%.1f", value), rateUnits[unit])
}
