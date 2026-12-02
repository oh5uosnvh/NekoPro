package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import io.nekohasekai.sagernet.R

/** Selection keeps the popup surface visible inside the active theme's outline. */
internal object SelectedMenuBackground {
    fun outline(context: Context, cornerRadius: Float): GradientDrawable {
        val attrs = context.obtainStyledAttributes(intArrayOf(R.attr.colorPrimary))
        val primary = try { attrs.getColor(0, Color.TRANSPARENT) } finally { attrs.recycle() }
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.TRANSPARENT)
            this.cornerRadius = cornerRadius
            setStroke(context.resources.getDimensionPixelSize(R.dimen.card_stroke_width_selected), primary)
        }
    }
}
