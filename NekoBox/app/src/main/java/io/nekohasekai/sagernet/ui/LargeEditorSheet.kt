package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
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
    private val controls = LinearLayout(activity).apply {
        background = activity.editorCapsule()
        clipToOutline = true
    }
    val close = activity.editorIcon(R.drawable.ic_topbar_close, R.string.large_editor_close, capsule = true)
    val secondary = secondaryIcon?.let { activity.editorIcon(it, secondaryLabel) }
    val save = activity.editorIcon(R.drawable.ic_action_done, R.string.save)
    val input = AppCompatEditText(activity).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setSingleLine(false)
        setHorizontallyScrolling(false)
        isVerticalScrollBarEnabled = true
        gravity = Gravity.TOP or Gravity.START
        textSize = 18f
        setTextColor(ink)
        val outline = MaterialColors.getColor(this, R.attr.colorOutline, ink)
        background = editorShape(Color.TRANSPARENT, activity.editorDp(16).toFloat()).apply {
            setStroke(activity.editorDp(1), outline)
        }
        supportBackgroundTintList = null
        setPadding(inset, inset, inset, inset)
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
        val buttonGroupWidth = buttonSize * if (secondary == null) 1 else 2
        panel.addView(FrameLayout(activity).apply {
            setPaddingRelative(inset, 0, inset, 0)
            addView(close, FrameLayout.LayoutParams(buttonSize, buttonSize, Gravity.START))
            secondary?.let { controls.addView(it, LinearLayout.LayoutParams(buttonSize, buttonSize)) }
            controls.addView(save, LinearLayout.LayoutParams(buttonSize, buttonSize))
            addView(controls, FrameLayout.LayoutParams(buttonGroupWidth, buttonSize, Gravity.END))
            addView(AppCompatTextView(activity).apply {
                setText(title)
                setTextColor(ink)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(
                    this, 14, 22, 1, android.util.TypedValue.COMPLEX_UNIT_SP,
                )
                ViewCompat.setAccessibilityHeading(this, true)
            }, FrameLayout.LayoutParams(-1, -1).apply {
                val titleMargin = buttonGroupWidth + activity.editorDp(4)
                marginStart = titleMargin
                marginEnd = titleMargin
            })
        }, LinearLayout.LayoutParams(-1, buttonSize))
        panel.addView(input, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            setMargins(inset, activity.editorDp(18), inset, activity.editorDp(8))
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

    /** Allow manager controls to scroll on compact screens while leaving room for the editor. */
    fun setDetails(details: View) {
        val scroll = ScrollView(context).apply {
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
) = AppCompatImageButton(this).apply {
    val ink = editorColor(R.color.vpn_bar_text)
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
