package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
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
    withReset: Boolean = false,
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
    val reset = if (withReset) activity.editorIcon(R.drawable.ic_large_editor_reset, R.string.built_in_templates_reset) else null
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
        setPaddingRelative(activity.editorDp(10), activity.editorDp(12), activity.editorDp(18), activity.editorDp(12))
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
        panel.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(activity.editorDp(8), 0, activity.editorDp(8), 0)
            addView(LinearLayout(activity).apply {
                addView(close, LinearLayout.LayoutParams(buttonSize, buttonSize))
                addView(trash, LinearLayout.LayoutParams(buttonSize, buttonSize))
            })
            addView(AppCompatTextView(activity).apply {
                setText(title)
                setTextColor(ink)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this, 12, 22, 1, android.util.TypedValue.COMPLEX_UNIT_SP,
                )
                ViewCompat.setAccessibilityHeading(this, true)
            }, LinearLayout.LayoutParams(0, -1, 1f).apply {
                marginStart = activity.editorDp(4)
                marginEnd = activity.editorDp(4)
            })
            addView(LinearLayout(activity).apply {
                reset?.let { addView(it, LinearLayout.LayoutParams(buttonSize, buttonSize)) }
                secondary?.let { addView(it, LinearLayout.LayoutParams(buttonSize, buttonSize)) }
                addView(save, LinearLayout.LayoutParams(buttonSize, buttonSize))
            })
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

/** Use the EditText for typing and selection; document scrolling never needs to take focus. */
internal class SheetEditText(context: Context) : AppCompatEditText(context) {
    val accent = MaterialColors.getColor(this, R.attr.colorPrimary)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val thumbWidth = context.editorDp(4).toFloat()
    private val thumbInset = context.editorDp(5)
    private val thumbTouchWidth = context.editorDp(24)
    private val minThumbHeight = context.editorDp(32)
    private val scroller = OverScroller(context)
    private var scrolling = false
    private var thumbPointer = MotionEvent.INVALID_POINTER_ID
    private var thumbGrabOffset = 0f
    private var dragScrollY = 0f
    private val viewport get() = (height - compoundPaddingTop - compoundPaddingBottom).coerceAtLeast(0)
    private val maxScroll get() = ((layout?.height ?: 0) - viewport).coerceAtLeast(0)
    private val trackTop get() = paddingTop.toFloat()
    private val trackHeight get() = height - paddingTop - paddingBottom
    private val thumbHeight get() = minOf(trackHeight.toFloat(), maxOf(minThumbHeight.toFloat(),
        trackHeight * viewport.toFloat() / (viewport + maxScroll)))
    private val thumbTravel get() = trackHeight - thumbHeight
    private val thumbTop get() = trackTop + thumbTravel * scrollY.coerceIn(0, maxScroll) / maxScroll

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true

        override fun onScroll(first: MotionEvent?, event: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!scrolling) {
                if (maxScroll == 0 || hasSelection() || first == null ||
                    kotlin.math.abs(event.y - first.y) <= kotlin.math.abs(event.x - first.x)) return false
                scrolling = true
                dragScrollY = scrollY.toFloat()
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                sendToEditor(cancel)
                cancel.recycle()
            }
            dragScrollY = (dragScrollY + dy).coerceIn(0f, maxScroll.toFloat())
            scrollTo(0, dragScrollY.roundToInt())
            return true
        }

        override fun onFling(first: MotionEvent?, event: MotionEvent, vx: Float, vy: Float): Boolean {
            if (!scrolling || maxScroll == 0) return false
            scroller.fling(0, scrollY.coerceIn(0, maxScroll), 0, (-vy).roundToInt(), 0, 0, 0, maxScroll)
            postInvalidateOnAnimation()
            return true
        }
    }).apply { setIsLongpressEnabled(false) }

    init {
        isCursorVisible = false
    }

    override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(focused, direction, previouslyFocusedRect)
        isCursorVisible = focused
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (maxScroll == 0 || trackHeight <= 0) return
        val left = (if (layoutDirection == View.LAYOUT_DIRECTION_RTL) thumbInset.toFloat()
            else width - thumbInset - thumbWidth) + scrollX
        val top = thumbTop + scrollY
        canvas.drawRoundRect(left, top, left + thumbWidth, top + thumbHeight,
            thumbWidth / 2, thumbWidth / 2, thumbPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            scroller.forceFinished(true)
            parent?.requestDisallowInterceptTouchEvent(true)
            scrolling = false
            val nearEdge = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) event.x <= thumbTouchWidth
                else event.x >= width - thumbTouchWidth
            if (maxScroll > 0 && trackHeight > 0 && thumbTravel > 0 && nearEdge &&
                event.y in (thumbTop - thumbInset)..(thumbTop + thumbHeight + thumbInset)) {
                thumbPointer = event.getPointerId(0)
                thumbGrabOffset = event.y - thumbTop
                return true
            }
        }
        if (thumbPointer != MotionEvent.INVALID_POINTER_ID) {
            val index = event.findPointerIndex(thumbPointer)
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (index >= 0 && maxScroll > 0 && thumbTravel > 0) {
                    val position = (event.getY(index) - thumbGrabOffset - trackTop) / thumbTravel
                    scrollTo(0, (position.coerceIn(0f, 1f) * maxScroll).roundToInt())
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> thumbPointer = MotionEvent.INVALID_POINTER_ID
                MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == index) {
                    thumbPointer = MotionEvent.INVALID_POINTER_ID
                    scrolling = true // Consume the remainder of this gesture.
                }
            }
            return true
        }
        gestures.onTouchEvent(event)
        return scrolling || sendToEditor(event)
    }

    private fun sendToEditor(event: MotionEvent) = super.onTouchEvent(event)

    override fun computeScroll() {
        super.computeScroll()
        if (!scroller.computeScrollOffset()) return
        scrollTo(0, scroller.currY.coerceIn(0, maxScroll))
        postInvalidateOnAnimation()
    }

    fun resetScroll() {
        scroller.forceFinished(true)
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

internal fun Context.editorIcon(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    capsule: Boolean = false,
    tint: Int = editorColor(R.color.vpn_bar_text),
) = AppCompatImageButton(this).apply {
    val ink = tint
    setImageResource(icon)
    supportImageTintList = ColorStateList(
        arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
        intArrayOf(ColorUtils.setAlphaComponent(ink, 97), ink),
    )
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
