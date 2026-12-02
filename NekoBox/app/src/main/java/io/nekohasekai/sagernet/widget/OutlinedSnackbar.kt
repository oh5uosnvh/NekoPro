package io.nekohasekai.sagernet.widget

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.core.content.ContextCompat
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R

internal fun Snackbar.useCardSurface(): Snackbar = apply {
    val context = view.context
    val resources = context.resources
    val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    val ink = if (night) Color.WHITE else Color.BLACK
    setBackgroundTintList(null)
    view.background = GradientDrawable().apply {
        cornerRadius = resources.getDimension(R.dimen.ui_unified_snackbar_radius)
        setColor(ContextCompat.getColor(context, R.color.pre26_card_surface))
    }
    setTextColor(ink)
    setActionTextColor(ink)
}
