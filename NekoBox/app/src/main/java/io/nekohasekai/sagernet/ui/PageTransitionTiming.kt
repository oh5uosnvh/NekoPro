package io.nekohasekai.sagernet.ui

import kotlin.math.roundToInt

/** More time, not a duration multiplier: each tenth adds 1 ms (255–345 ms). */
internal object PageTransitionTiming {
    const val KEY = "pageTransitionSpeed"
    const val DEFAULT = 5.5f
    private val decimal = Regex("[0-9]+(?:[.,][0-9])?")

    fun parse(input: String): Float? = input.trim().takeIf(decimal::matches)
        ?.replace(',', '.')?.toFloatOrNull()?.takeIf { it in 1f..10f }

    fun normalize(value: Float): Float = if (value.isFinite()) {
        (value.coerceIn(1f, 10f) * 10).roundToInt() / 10f
    } else DEFAULT

    fun durationMs(value: Float): Long = 245L + (normalize(value) * 10).roundToInt()
}
