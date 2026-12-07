package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import kotlin.math.roundToInt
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
    private var rasters: LabelRasters? = null
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val addPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    internal var selectionWeight = 0f
        private set

    private class LabelRasters(
        val text: CharSequence,
        val available: Int,
        val textSize: Float,
        val color: Int,
        val normal: Bitmap,
        val bold: Bitmap,
        val baseline: Int,
    )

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

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val displayText = transformationMethod?.getTransformation(text, this) ?: text ?: ""
        val available = width - compoundPaddingLeft - compoundPaddingRight
        if (available <= 0 || displayText.isEmpty()) {
            rasters = null
            return
        }
        val color = currentTextColor
        val cached = rasters
        if (cached != null && displayText === cached.text && available == cached.available &&
            textSize == cached.textSize && color == cached.color) return

        val normalPaint = TextPaint().apply { set(paint); typeface = regular; this.color = color }
        val boldPaint = TextPaint().apply { set(paint); typeface = bold; this.color = color }
        // If a narrow slot constrains the text further, draw the same ellipsized run at both
        // weights. Shape full runs (not individual glyphs) for fallback fonts, emoji and bidi.
        val normalText = TextUtils.ellipsize(displayText, normalPaint, available.toFloat(), TextUtils.TruncateAt.END)
        val boldText = TextUtils.ellipsize(displayText, boldPaint, available.toFloat(), TextUtils.TruncateAt.END)
        val visible = if (normalText.length <= boldText.length) normalText else boldText
        if (visible.isEmpty()) {
            rasters = null
            return
        }
        val textWidth = kotlin.math.ceil(maxOf(Layout.getDesiredWidth(visible, normalPaint),
            Layout.getDesiredWidth(visible, boldPaint))).toInt().coerceIn(1, available)
        val normalLine = textLine(visible, normalPaint, textWidth)
        val boldLine = textLine(visible, boldPaint, textWidth)
        val baseline = maxOf(normalLine.getLineBaseline(0), boldLine.getLineBaseline(0))
        val textHeight = baseline + maxOf(normalLine.height - normalLine.getLineBaseline(0),
            boldLine.height - boldLine.getLineBaseline(0))
        fun raster(line: Layout): Bitmap {
            val bitmap = Bitmap.createBitmap(textWidth, textHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.translate(0f, (baseline - line.getLineBaseline(0)).toFloat())
            line.draw(canvas)
            return bitmap
        }
        rasters = LabelRasters(displayText, available, textSize, color, raster(normalLine), raster(boldLine), baseline)
    }

    @Suppress("DEPRECATION") // StaticLayout.Builder is API 23.
    private fun textLine(text: CharSequence, paint: TextPaint, width: Int): StaticLayout =
        if (Build.VERSION.SDK_INT >= 23) {
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(includeFontPadding)
                .setMaxLines(1)
                .build()
        } else {
            StaticLayout(text, paint, width, Layout.Alignment.ALIGN_CENTER, 1f, 0f, includeFontPadding)
        }

    override fun onDraw(canvas: Canvas) {
        val layers = rasters ?: return
        val x = ((width + compoundPaddingLeft - compoundPaddingRight - layers.normal.width) / 2f).roundToInt().toFloat()
        val top = (baseline - layers.baseline).toFloat()
        val alpha = (selectionWeight * 255f).roundToInt()
        bitmapPaint.alpha = 255
        when (alpha) {
            0 -> canvas.drawBitmap(layers.normal, x, top, bitmapPaint)
            255 -> canvas.drawBitmap(layers.bold, x, top, bitmapPaint)
            else -> {
                // Blend the premultiplied endpoint images before compositing onto the moving
                // capsule. SRC_OVER for both would make overlapping strokes fade at midpoint.
                val save = canvas.saveLayer(x, top, x + layers.normal.width, top + layers.normal.height, null)
                bitmapPaint.alpha = 255 - alpha
                addPaint.alpha = alpha
                canvas.drawBitmap(layers.normal, x, top, bitmapPaint)
                canvas.drawBitmap(layers.bold, x, top, addPaint)
                canvas.restoreToCount(save)
            }
        }
    }

    internal fun renderSelectionWeight(weight: Float) {
        if (selectionWeight == weight) return
        selectionWeight = weight
        invalidate()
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
