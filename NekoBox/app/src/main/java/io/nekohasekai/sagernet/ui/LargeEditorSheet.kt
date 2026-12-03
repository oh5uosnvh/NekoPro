package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.OverScroller
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import androidx.appcompat.widget.AppCompatEditText
import androidx.appcompat.widget.AppCompatImageButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.core.widget.TextViewCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.withDialogBackdrop
import kotlin.math.roundToInt

internal class LargeEditorSheet(
    activity: AppCompatActivity,
    @StringRes title: Int,
    private val anchor: View?,
    @DrawableRes secondaryIcon: Int? = null,
    @StringRes secondaryLabel: Int = 0,
) : AppCompatDialog(activity, R.style.ThemeOverlay_NekoPro_LargeEditorSheet) {
    private val surface = activity.editorColor(R.color.pre26_card_surface)
    private val ink = activity.editorColor(R.color.surge_text_primary)
    private val inset = activity.editorDp(16)
    private val buttonSize = activity.editorDp(48)
    private val radius = activity.resources.getDimension(R.dimen.ui_unified_card_radius)
    private val panel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = editorShape(surface, radius)
        clipToOutline = true
        isFocusableInTouchMode = true
        // Keep touches in the sheet, including its padding, out of the backdrop.
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val backdrop = FrameLayout(activity)
    val close = activity.editorIcon(R.drawable.ic_topbar_close, R.string.large_editor_close)
    val trash = activity.editorIcon(R.drawable.ic_action_delete, R.string.large_editor_clear_draft,
        tint = activity.editorColor(R.color.large_editor_trash))
    val secondary = secondaryIcon?.let { activity.editorIcon(it, secondaryLabel) }
    val save = activity.editorIcon(R.drawable.ic_action_done, R.string.save)
    val input = SheetEditText(activity).apply {
        id = R.id.large_editor_input
        isSaveEnabled = false // The caller owns draft content and rehydration.
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(false)
        setHorizontallyScrolling(false)
        isVerticalScrollBarEnabled = false // A draggable theme-colored thumb is drawn by SheetEditText.
        gravity = Gravity.TOP or Gravity.START
        textSize = 18f
        setTextColor(ink)
        val outline = MaterialColors.getColor(this, R.attr.colorOutline, ink)
        val radius = activity.editorDp(16).toFloat()
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), editorShape(Color.TRANSPARENT, radius).apply {
                setStroke(activity.editorDp(2), accent)
            })
            addState(intArrayOf(), editorShape(Color.TRANSPARENT, radius).apply {
                setStroke(activity.editorDp(1), outline)
            })
        }
        supportBackgroundTintList = null
        // The progress rail is always on the physical right, including in RTL.
        setPadding(activity.editorDp(10), activity.editorDp(12), progressGutter, activity.editorDp(12))
    }
    private var allowDismiss = true

    init {
        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.let { window ->
            window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
            WindowCompat.setDecorFitsSystemWindows(window, false)
            @Suppress("DEPRECATION") // API 21–29 infer the IME inset from adjustResize.
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                val hostBars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                isAppearanceLightStatusBars = hostBars.isAppearanceLightStatusBars
                isAppearanceLightNavigationBars = hostBars.isAppearanceLightNavigationBars
            }
        }
        backdrop.addView(panel, FrameLayout.LayoutParams(-1, -1))
        backdrop.setOnClickListener { if (allowDismiss) cancel() }
        backdrop.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        panel.addView(View(activity).apply {
            background = editorShape(activity.editorColor(R.color.surge_text_secondary), activity.editorDp(2).toFloat())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(activity.editorDp(28), activity.editorDp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = activity.editorDp(6)
            bottomMargin = activity.editorDp(2)
        })
        panel.addView(FrameLayout(activity).apply {
            val sidePadding = activity.editorDp(8)
            setPaddingRelative(sidePadding, 0, sidePadding, 0)
            val titleInset = 2 * buttonSize + activity.editorDp(4)
            addView(activity.editorTitle(title), FrameLayout.LayoutParams(-1, -1, Gravity.CENTER).apply {
                marginStart = titleInset
                marginEnd = titleInset
            })
            addView(LinearLayout(activity).apply {
                addView(close, LinearLayout.LayoutParams(buttonSize, buttonSize))
                addView(trash, LinearLayout.LayoutParams(buttonSize, buttonSize))
            }, FrameLayout.LayoutParams(-2, -1, Gravity.START))
            addView(LinearLayout(activity).apply {
                secondary?.let { addView(it, LinearLayout.LayoutParams(buttonSize, buttonSize)) }
                addView(save, LinearLayout.LayoutParams(buttonSize, buttonSize))
            }, FrameLayout.LayoutParams(-2, -1, Gravity.END))
        }, LinearLayout.LayoutParams(-1, buttonSize))
        panel.addView(input, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            val textInset = activity.editorDp(8)
            setMargins(textInset, activity.editorDp(10), textInset, activity.editorDp(8))
        })

        ViewCompat.setOnApplyWindowInsetsListener(backdrop) { _, bars ->
            applyInsets(bars)
            bars
        }
        backdrop.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            applyInsets(ViewCompat.getRootWindowInsets(backdrop) ?: return@addOnLayoutChangeListener)
        }
        close.setOnClickListener { cancel() }
        setContentView(backdrop)
        panel.requestFocus()
        withDialogBackdrop()
    }

    override fun onStart() {
        super.onStart()
        window?.setLayout(-1, -1)
        ViewCompat.requestApplyInsets(backdrop)
    }

    fun setDismissEnabled(enabled: Boolean) {
        allowDismiss = enabled
        setCancelable(enabled)
        close.isEnabled = enabled
    }

    fun endEditing() {
        if (!input.hasFocus()) return
        ViewCompat.getWindowInsetsController(input)?.hide(WindowInsetsCompat.Type.ime())
        panel.requestFocus()
    }

    fun replaceDraft(text: String, cursor: Int = 0) {
        input.setText(text)
        input.setSelection(cursor.coerceIn(0, text.length))
        input.resetScroll()
    }

    /** Allow manager controls to scroll on compact screens while leaving room for the editor. */
    fun setDetails(details: View) {
        val scroll = NestedScrollView(context).apply {
            isFillViewport = false
            addView(details)
        }
        panel.addView(scroll, panel.indexOfChild(input), LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = inset
            marginEnd = inset
            topMargin = context.editorDp(8)
        })
        // Global layout also covers detail rows changing height when tabs switch.
        scroll.viewTreeObserver.addOnGlobalLayoutListener {
            val available = panel.height - panel.paddingBottom - buttonSize
            val preferred = details.height.takeIf { it > 0 } ?: return@addOnGlobalLayoutListener
            val height = minOf(preferred, (available / 2).coerceAtLeast(0))
            if (scroll.layoutParams.height != height) {
                scroll.layoutParams = scroll.layoutParams.apply { this.height = height }
            }
        }
    }

    private val screenPosition = IntArray(2)

    private fun applyInsets(insets: WindowInsetsCompat) {
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        val fallback = bars.top + context.editorDp(56)
        val titleBottom = anchor?.takeIf { it.isVisible && it.isShown && it.height > 0 }?.let {
            backdrop.getLocationOnScreen(screenPosition)
            val windowTop = screenPosition[1]
            it.getLocationOnScreen(screenPosition)
            screenPosition[1] + it.height - windowTop
        } ?: fallback
        val bottom = maxOf(ime.bottom, bars.bottom)
        val nominalTop = maxOf(titleBottom, bars.top) + context.editorDp(8)
        // In a short window, give the editor room when the IME takes most of the viewport.
        val top = if (backdrop.height == 0) nominalTop else
            nominalTop.coerceAtMost((backdrop.height - bottom - context.editorDp(160)).coerceAtLeast(bars.top))
        backdrop.updatePadding(left = bars.left, top = top, right = bars.right)
        panel.updatePadding(bottom = bottom)
    }
}

/** Keep Android in charge of all text gestures. Only the thumb claims its own touch stream. */
internal class SheetEditText(context: Context) : AppCompatEditText(context) {
    private var logicalLines: EditorLogicalLines? = null
    private val viewport get() = (height - compoundPaddingTop - compoundPaddingBottom).coerceAtLeast(0)
    private val maxScroll get() = ((layout?.height ?: 0) - viewport).coerceAtLeast(0)
    private val thumb = EditorScrollThumb(
        host = this,
        trackTop = { compoundPaddingTop },
        viewport = { viewport },
        maxScroll = { maxScroll },
        scrollOffset = { scrollY },
        scrollTo = { scrollTo(0, it) },
        lineLabel = ::lineLabel,
    )
    val accent get() = thumb.accent
    val progressGutter get() = thumb.gutter
    private val scroller = OverScroller(context)
    private val touchConfig = ViewConfiguration.get(context)
    private var velocity: VelocityTracker? = null
    private var nativeScroll = false
    private var flingActive = false

    init {
        doAfterTextChanged { logicalLines = null }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (flingActive) stopFling()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        thumb.draw(canvas, scrollX, scrollY)
    }

    private fun lineLabel(fraction: Float): String {
        val textLayout = layout ?: return ""
        val lines = logicalLines ?: EditorLogicalLines(text ?: "").also { logicalLines = it }
        // Map the whole thumb travel onto the full document, including the last logical line.
        val documentY = (fraction * textLayout.height).roundToInt()
        val offset = textLayout.getLineStart(textLayout.getLineForVertical(documentY))
        return "${lines.lineAt(offset)}/${lines.count}"
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            stopFling()
            resetVelocity()
        }
        if (thumb.onTouchEvent(event)) return true
        if (action == MotionEvent.ACTION_DOWN && isEnabled && maxScroll > 0) {
            velocity = VelocityTracker.obtain()
        }

        // Observe native document movement to add inertia at release. Passing the entire stream to
        // TextView lets insertion, long press, and selection take priority over document scrolling.
        if (action == MotionEvent.ACTION_POINTER_DOWN) resetVelocity()
        velocity?.addMovement(event)
        val beforeY = scrollY
        val start = selectionStart
        val end = selectionEnd
        val softInputOnFocus = showSoftInputOnFocus
        val suppressIme = action == MotionEvent.ACTION_UP && nativeScroll && softInputOnFocus
        if (suppressIme) showSoftInputOnFocus = false
        val handled = try {
            super.onTouchEvent(event)
        } finally {
            if (suppressIme) showSoftInputOnFocus = true
        }
        when (action) {
            MotionEvent.ACTION_MOVE -> if (velocity != null) {
                if (start != selectionStart || end != selectionEnd || hasSelection()) resetVelocity()
                else if (beforeY != scrollY) nativeScroll = true
            }
            MotionEvent.ACTION_UP -> {
                velocity?.takeIf { nativeScroll }?.let {
                    it.computeCurrentVelocity(1000, touchConfig.scaledMaximumFlingVelocity.toFloat())
                    val speed = -it.yVelocity
                    if (kotlin.math.abs(speed) >= touchConfig.scaledMinimumFlingVelocity) {
                        scroller.fling(0, scrollY, 0, speed.roundToInt(), 0, 0, 0, maxScroll)
                        flingActive = true
                        postInvalidateOnAnimation()
                    }
                }
                resetVelocity()
            }
            MotionEvent.ACTION_CANCEL -> resetVelocity()
        }
        return handled
    }


    override fun computeScroll() {
        super.computeScroll()
        if (!flingActive) return
        if (!scroller.computeScrollOffset()) {
            flingActive = false
            return
        }
        scrollTo(0, scroller.currY.coerceIn(0, maxScroll))
        postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        resetVelocity()
        stopFling()
        thumb.reset()
        super.onDetachedFromWindow()
    }

    private fun resetVelocity() {
        velocity?.recycle()
        velocity = null
        nativeScroll = false
    }

    private fun stopFling() {
        scroller.forceFinished(true)
        flingActive = false
    }

    fun resetScroll() {
        stopFling()
        scrollTo(0, 0)
    }
}

internal fun Context.editorDp(dp: Int): Int = (dp * resources.displayMetrics.density).roundToInt()

internal fun Context.editorColor(id: Int): Int = ContextCompat.getColor(this, id)

internal fun editorShape(color: Int, radius: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
}

internal fun Context.editorCapsule() = editorShape(editorColor(R.color.vpn_bar_panel), editorDp(30).toFloat())

internal fun Context.editorTitle(@StringRes title: Int) = AppCompatTextView(this).apply {
    setText(title)
    setTextColor(context.editorColor(R.color.surge_text_primary))
    setTypeface(typeface, Typeface.BOLD)
    maxLines = 2
    ellipsize = TextUtils.TruncateAt.END
    gravity = Gravity.CENTER
    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
        this, 12, 22, 1, android.util.TypedValue.COMPLEX_UNIT_SP,
    )
    ViewCompat.setAccessibilityHeading(this, true)
}

internal fun Context.editorActionTint(ink: Int = editorColor(R.color.large_editor_action_text)) = ColorStateList(
    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
    intArrayOf(ColorUtils.setAlphaComponent(ink, 97), ink),
)

internal fun Context.editorIcon(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    capsule: Boolean = false,
    tint: Int = editorColor(R.color.large_editor_action_text),
) = AppCompatImageButton(this).apply {
    val ink = tint
    setImageResource(icon)
    supportImageTintList = context.editorActionTint(ink)
    contentDescription = getString(label)
    TooltipCompat.setTooltipText(this, getText(label))
    setPadding(editorDp(12), editorDp(12), editorDp(12), editorDp(12))
    background = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 30)),
        if (capsule) editorCapsule() else null,
        editorShape(Color.WHITE, editorDp(30).toFloat()),
    )
    isFocusable = true
}
