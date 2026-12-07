package io.nekohasekai.sagernet.widget

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.ImageButton
import androidx.appcompat.widget.ActionMenuView
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.appbar.MaterialToolbar

/** Keep spoken button labels, but suppress the visual hints installed by Toolbar/AppCompat. */
class NoTooltipToolbar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = androidx.appcompat.R.attr.toolbarStyle,
) : MaterialToolbar(context, attrs, defStyleAttr) {
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        for (index in 0 until childCount) {
            when (val child = getChildAt(index)) {
                // The toolbar's own navigation and collapse controls.
                is ImageButton -> clearVisualTooltip(child)
                is ActionMenuView -> for (itemIndex in 0 until child.childCount) {
                    val button = child.getChildAt(itemIndex)
                    if (button.isClickable && (button is android.widget.ImageView || button is android.widget.TextView)) {
                        clearVisualTooltip(button)
                    }
                }
            }
        }
    }

    private fun clearVisualTooltip(view: View) {
        // Pre-26 TooltipCompat owns a long-click listener; limit this to standard framework
        // toolbar buttons, never custom action views or tabs with real long-press actions.
        TooltipCompat.setTooltipText(view, null)
    }
}
