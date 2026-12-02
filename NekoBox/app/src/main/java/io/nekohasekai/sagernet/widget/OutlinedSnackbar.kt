package io.nekohasekai.sagernet.widget

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import kotlin.math.roundToInt

internal fun Snackbar.useCardSurface(): Snackbar = apply {
    val context = view.context
    val resources = context.resources
    val density = resources.displayMetrics.density
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val ink = if (night) Color.WHITE else Color.BLACK
    setBackgroundTintList(null)
    view.background = GradientDrawable().apply {
        cornerRadius = 24f * density
        setColor(ContextCompat.getColor(context, R.color.pre26_card_surface))
        setStroke(density.roundToInt().coerceAtLeast(1), ink)
    }
    setTextColor(ink)
    setActionTextColor(ink)
}
