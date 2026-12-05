package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.TextPaint
import android.text.TextUtils
import android.view.ViewGroup
import android.util.TypedValue
import android.view.View
import androidx.appcompat.widget.AppCompatTextView
import com.google.android.material.tabs.TabLayout

internal object GroupPillText {
    private const val WIDTH_REFERENCE = "\u897f\u897f\u897f\u897f\u897f\u897f\u897f"

    fun limit(name: CharSequence, paint: TextPaint, available: Float = Float.MAX_VALUE): CharSequence =
        TextUtils.ellipsize(name, paint, minOf(kotlin.math.ceil(paint.measureText(WIDTH_REFERENCE)), available.coerceAtLeast(0f)),
            TextUtils.TruncateAt.END)
}

/** Text only. The scrolling strip draws the shared background and selection. */
class GroupTabPill(context: Context) : AppCompatTextView(context) {
    private val regular = Typeface.create(typeface, Typeface.NORMAL)
    private val bold = Typeface.create(typeface, Typeface.BOLD)
    private val measuringPaint = TextPaint()
    private var boldWidth = 0

    init {
        val night = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        setTextColor(if (night) Color.WHITE else Color.BLACK)
        typeface = regular
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(dp(14), dp(6), dp(14), dp(6))
        minHeight = dp(34)
        setSingleLine(true)
        ellipsize = TextUtils.TruncateAt.END
        gravity = android.view.Gravity.CENTER
        isClickable = false; isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Reserve the larger text width in both states so switching weight cannot
        // move the surrounding names or change the horizontal scroll range.
        boldWidth = labelWidth(bold) + paddingLeft + paddingRight
        val width = maxOf(labelWidth(regular) + paddingLeft + paddingRight, boldWidth)
        val measured = resolveSize(width, widthMeasureSpec)
        super.onMeasure(View.MeasureSpec.makeMeasureSpec(measured, View.MeasureSpec.EXACTLY), heightMeasureSpec)
    }

    internal fun selectionWidth(): Int = minOf(width, boldWidth)

    private fun labelWidth(face: Typeface): Int {
        measuringPaint.set(paint)
        measuringPaint.typeface = face
        val displayText = transformationMethod?.getTransformation(text, this) ?: text
        return kotlin.math.ceil(Layout.getDesiredWidth(displayText ?: "", measuringPaint).toDouble()).toInt()
    }

    internal fun showSelected(selected: Boolean) {
        val face = if (selected) bold else regular
        if (typeface != face) typeface = face
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()
    companion object {
        fun bindTab(tab: TabLayout.Tab, label: CharSequence?, limitGroupName: Boolean = false) {
            tab.text = label; tab.contentDescription = label
            val existing = tab.customView as? GroupTabPill
            val pill = existing ?: GroupTabPill(tab.view.context).also { tab.customView = it }
            pill.text = if (limitGroupName && label != null) {
                // Use the same visible text for both weights so selection does not shift the strip.
                val normal = GroupPillText.limit(label, TextPaint(pill.paint).apply { typeface = pill.regular })
                val selected = GroupPillText.limit(label, TextPaint(pill.paint).apply { typeface = pill.bold })
                if (normal.length <= selected.length) normal else selected
            } else label
            pill.minimumWidth = 0
            pill.layoutParams = (pill.layoutParams ?: ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )).apply { width = ViewGroup.LayoutParams.WRAP_CONTENT }
            pill.forceLayout()
            pill.requestLayout()
            // Material's TabView/indicator also cache measure specs. Invalidate the
            // existing chain, keeping the selected tab and scroll position intact.
            var parent: android.view.ViewParent? = pill.parent
            while (parent is View) {
                parent.forceLayout()
                parent.requestLayout()
                if (parent is TabLayout) break
                parent = parent.parent
            }
        }
    }
}
