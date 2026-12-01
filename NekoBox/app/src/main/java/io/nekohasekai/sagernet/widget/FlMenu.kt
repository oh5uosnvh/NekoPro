package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import io.nekohasekai.sagernet.R
import kotlin.math.max
import kotlin.math.min

/**
 * The ONE list-menu engine behind every Neko popup entrance (spec §2/§4):
 *
 * - Single PopupWindow for the whole tree. A `▶` row never opens a second
 *   window; the submenu slides in inside THIS window (right -> left), with the
 *   surface height animating to the incoming page's measured height.
 * - Open: FlClash spring growing out of the real anchor (PopupEntrance).
 * - Close: shrink + fade, then the window is removed and the selection is
 *   delivered — a one-frame dismiss() is never used.
 * - Submenu pages carry a bold `‹ title` back row; returning re-reads the
 *   live MenuItem check states and never replays the entrance animation.
 * - Menu XML, callbacks, checkable semantics and enabling stay untouched;
 *   only presentation and motion are owned here.
 */
object FlMenu {
    /** Show one window for the whole menu tree and return it for lifecycle owners/tests. */
    fun show(anchor: View, menu: Menu, onItem: (MenuItem) -> Boolean): PopupWindow =
        showReserved(anchor, menu, onItem, null, null)

    internal fun showNavigation(anchor: View, menu: Menu, onItem: (MenuItem) -> Boolean): FlMenuPopup =
        FlMenuPopup(anchor, menu, onItem, null, null, navigation = true).also { it.show() }

    fun showReserved(anchor: View, menu: Menu, onItem: (MenuItem) -> Boolean,
        onBeforeItem: ((MenuItem) -> Boolean)?,
        onCancelled: (() -> Unit)?): PopupWindow {
        return FlMenuPopup(anchor, menu, onItem, onBeforeItem, onCancelled).also { it.show() }
    }
}

internal class FlMenuPopup(
    private val anchor: View,
    private val menu: Menu,
    private val onItem: (MenuItem) -> Boolean,
    private val onBeforeItem: ((MenuItem) -> Boolean)?,
    private val onCancelled: (() -> Unit)?,
    private val navigation: Boolean = false,
) : PopupWindow(anchor.context) {
    private val density = anchor.context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density + .5f).toInt()

    private val surfaceColor = MenuAppearance.surfaceColor(anchor.context)
    private val titleColor = themeColor(android.R.attr.textColorPrimary)
    private val hintColor = themeColor(android.R.attr.textColorSecondary)
    private val accentColor = themeColor(androidx.appcompat.R.attr.colorPrimary)
    private val pressedColor = ColorUtils.blendARGB(surfaceColor, accentColor, .16f)
    private val selectedColor = ColorUtils.blendARGB(surfaceColor, accentColor, .10f)
    
    private val surface = FrameLayout(anchor.context).apply {
        background = MenuAppearance.background(context)
        clipToOutline = true
        outlineProvider = ViewOutlineProvider.BACKGROUND
        setPadding(dp(6), dp(6), dp(6), dp(6))
        layoutDirection = anchor.layoutDirection
    }
    private val pager = FrameLayout(anchor.context)
    private var current: Page? = null
    private val pageStack = ArrayDeque<Page>()
    private var transitioning = false
    private var exiting = false
    private var pendingItem: MenuItem? = null
    private var reservationActive = false
    private fun cancelReservation() {
        if (!reservationActive) return
        reservationActive = false
        onCancelled?.invoke()
    }
    private var exitCompleted = false
    private var lastX = 0
    private var lastY = 0
    private var aboveAnchor = false
    private var pageAnimator: ValueAnimator? = null
    private var removed = false
    private val anchorAttach = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = cancelImmediately()
    }

    private class Page(
        val view: ScrollView,
        val contentHeight: Int,
        val title: CharSequence?,
        val menu: Menu,
    )

    init {
        contentView = surface
        isFocusable = true
        isOutsideTouchable = true
        inputMethodMode = INPUT_METHOD_NOT_NEEDED
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        elevation = dp(8).toFloat()
        animationStyle = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            enterTransition = null
            exitTransition = null
        }
        setOnDismissListener {
            // Only our animated exit owns a pending selection. A window can also
            // be dismissed by PopupWindow itself (outside touch, anchor detach,
            // lifecycle); those paths must cancel rather than invoke business
            // callbacks on a stale card/fragment.
            val item = if (exitCompleted) pendingItem else null
            removed = true
            pendingItem = null
            exitCompleted = false
            stopPageAnimation()
            PopupEntrance.cancel(surface)
            anchor.removeOnAttachStateChangeListener(anchorAttach)
            if (item != null) {
                reservationActive = false
                dispatchItem(item)
            } else cancelReservation()
        }
    }

    private fun themeColor(attr: Int, fallback: Int = titleColor): Int {
        val value = TypedValue()
        return if (anchor.context.theme.resolveAttribute(attr, value, true)) {
            if (value.resourceId != 0) ContextCompat.getColor(anchor.context, value.resourceId) else value.data
        } else fallback
    }

    fun show() {
        check(anchor.isAttachedToWindow && anchor.windowToken != null) {
            "FlMenu anchor must be attached to a window before showing"
        }
        val page = buildPage(menu, null)
        current = page
        surface.addView(pager, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        pager.addView(page.view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val screen = visibleFrame()
        val width = measureWidth(page, screen)
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)

        // Measure against the real anchor room. At this point the popup has no
        // y yet, so using lastY here makes the first page height depend on 0.
        page.view.measure(
            View.MeasureSpec.makeMeasureSpec((width - surface.paddingLeft - surface.paddingRight).coerceAtLeast(1), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val contentHeight = max(page.view.measuredHeight, dp(48))
        val below = screen.bottom - location[1] - anchor.height
        val above = location[1] - screen.top
        val room = max(below, above) - dp(16)
        // contentHeight is the page's inner height. Include both surface
        // paddings in the PopupWindow height; omitting the bottom padding clips
        // the last row against the rounded border (especially on submenu pages).
        val surfacePadding = surface.paddingTop + surface.paddingBottom
        val viewportHeight = (screen.height() - dp(16)).coerceAtLeast(1)
        val height = (contentHeight + surfacePadding)
            .coerceAtMost(room.coerceAtLeast(dp(96)).coerceAtMost(viewportHeight))
        val x = popupX(width, screen)
        val y: Int
        if (below >= height + dp(8) || below >= above) {
            y = min(location[1] + anchor.height + dp(2), screen.bottom - height - dp(8))
            aboveAnchor = false
        } else {
            y = max(location[1] - dp(2) - height, screen.top + dp(8))
            aboveAnchor = true
        }
        lastX = x
        lastY = y

        setWindowSize(width, height)
        anchor.addOnAttachStateChangeListener(anchorAttach)
        try {
            showAtLocation(anchor.rootView, Gravity.TOP or Gravity.LEFT, x, y)
        } catch (e: RuntimeException) {
            anchor.removeOnAttachStateChangeListener(anchorAttach)
            throw e
        }
        surface.isFocusableInTouchMode = true
        surface.requestFocus()
        PopupEntrance.animate(surface, aboveAnchor, anchor)
    }

    private fun visibleFrame() = Rect().also {
        anchor.getWindowVisibleDisplayFrame(it)
        if (it.width() <= 0 || it.height() <= 0) it.set(0, 0,
            anchor.resources.displayMetrics.widthPixels, anchor.resources.displayMetrics.heightPixels)
    }

    private fun popupX(width: Int, screen: Rect): Int {
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val alignLeft = if (navigation) !rtl else rtl
        val desired = if (alignLeft) location[0] else location[0] + anchor.width - width
        return CompactMenuGeometry.x(desired, screen.left, screen.right, width, dp(8))
    }

    /** Measure ONLY this page, without weights or MATCH_PARENT inflating the probe.
     * Descendant titles cannot force a short root overflow menu to screen width.
     */
    private fun measureWidth(page: Page, screen: Rect): Int {
        val rows = page.view.getChildAt(0) as ViewGroup
        var natural = 0
        for (i in 0 until rows.childCount) {
            val row = rows.getChildAt(i)
            row.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            natural = max(natural, row.measuredWidth)
        }
        return CompactMenuGeometry.width(natural, surface.paddingLeft + surface.paddingRight,
            dp(144), dp(360), screen.width(), dp(8))
    }

    private fun pageHeight(page: Page, width: Int, screen: Rect): Int {
        page.view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val content = max(page.view.measuredHeight, dp(48))
        val available = if (aboveAnchor) lastY + height - screen.top - dp(8)
            else screen.bottom - lastY - dp(8)
        return (content + surface.paddingTop + surface.paddingBottom)
            .coerceAtMost(available.coerceAtLeast(1))
    }

    private fun setWindowSize(width: Int, height: Int) {
        val pad = surface.paddingTop + surface.paddingBottom
        val childParams = pager.layoutParams
        val contentHeight = (height - pad).coerceAtLeast(1)
        if (childParams != null) childParams.height = contentHeight
        else pager.layoutParams = FrameLayout.LayoutParams(width, contentHeight)
        pager.requestLayout()
        if (isShowing) update(lastX, lastY, width, height) else {
            this.width = width
            this.height = height
        }
    }

    private fun surfaceWidth(): Int = width.takeIf { it > 0 } ?: surface.width

    /** One menu level as a scrollable page of rows. */
    private fun buildPage(level: Menu, title: CharSequence?): Page {
        val context = anchor.context
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        if (title != null) rows.addView(backRow(title))
        var any = false
        for (i in 0 until level.size()) {
            val item = level.getItem(i)
            if (!item.isVisible) continue
            any = true
            rows.addView(row(item), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(2)
                bottomMargin = dp(2)
            })
        }
        if (!any) rows.addView(rowPlaceholder())
        val scroll = object : ScrollView(context) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                val closeDirection = if (layoutDirection == View.LAYOUT_DIRECTION_RTL)
                    KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
                if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE ||
                    (navigation && event.keyCode == closeDirection)) {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                        if (current?.title != null && current?.view === this) popPage() else dismiss()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = false
            clipToPadding = false
            setPadding(0, 0, 0, 0)
            addView(rows, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // ScrollView has no useful layoutParams until attached to a parent.
        // Keep the page height derived from an actual measurement instead of
        // dereferencing its (normally null) pre-attachment params.
        scroll.measure(
            View.MeasureSpec.makeMeasureSpec(anchor.resources.displayMetrics.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return Page(scroll, scroll.measuredHeight, title, level)
    }

    private fun rowPlaceholder(): View = TextView(anchor.context).apply {
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setTextColor(hintColor)
        textSize = 14f
        text = ""
    }

    private fun backRow(title: CharSequence): View {
        val context = anchor.context
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPaddingRelative(dp(12), dp(10), dp(12), dp(10))
            isClickable = true
            isFocusable = true
            contentDescription = title
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), round(pressedColor))
                addState(intArrayOf(), round(Color.TRANSPARENT))
            }
            addView(SubmenuBackIcon(context, titleColor), LinearLayout.LayoutParams(dp(20), dp(24)))
            addView(TextView(context).apply {
                text = title
                setTextColor(titleColor)
                textSize = 15f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
            setOnClickListener { if (!transitioning && !exiting) popPage() }
        }
    }

    private fun row(item: MenuItem): View {
        val context = anchor.context
        val hasChildren = item.hasSubMenu()
        return LinearLayout(context).apply {
            id = item.itemId
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44)
            setPaddingRelative(dp(12), dp(10), dp(12), dp(10))
            isEnabled = item.isEnabled
            isFocusable = item.isEnabled
            isSelected = item.isChecked
            contentDescription = item.title
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            alpha = if (item.isEnabled) 1f else .45f
            background = StateListDrawable().apply {
                if (item.isChecked) {
                    addState(intArrayOf(android.R.attr.state_selected, android.R.attr.state_pressed),
                        SelectedMenuBackground.fromColor(context, pressedColor, dp(12).toFloat()))
                    addState(intArrayOf(android.R.attr.state_selected, android.R.attr.state_focused),
                        SelectedMenuBackground.fromColor(context, pressedColor, dp(12).toFloat()))
                    addState(intArrayOf(android.R.attr.state_selected),
                        SelectedMenuBackground.fromSurface(context, surfaceColor, dp(12).toFloat(), .10f))
                }
                addState(intArrayOf(android.R.attr.state_pressed), round(pressedColor))
                addState(intArrayOf(android.R.attr.state_focused), round(pressedColor))
                addState(intArrayOf(), round(Color.TRANSPARENT))
            }

            fun addIcon() {
                item.icon?.let { original ->
                    val drawable = original.constantState?.newDrawable()?.mutate() ?: original.mutate()
                    DrawableCompat.setTint(drawable, if (item.isChecked) accentColor else titleColor)
                    addView(ImageView(context).apply {
                        setImageDrawable(drawable)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                        marginEnd = dp(12)
                    })
                }
            }
            addIcon()

            val color = when {
                !item.isEnabled -> hintColor
                item.isChecked -> accentColor
                else -> titleColor
            }
            addView(TextView(context).apply {
                text = item.title
                setTextColor(color)
                textSize = 15f
                // Wrap only when the safe maximum is reached; never ellipsize Chinese labels.
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            if (hasChildren) addView(TextView(context).apply {
                text = "▶"
                setTextColor(hintColor)
                textSize = 11f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })

            setOnClickListener {
                if (transitioning || exiting || !item.isEnabled || !item.isVisible) return@setOnClickListener
                when {
                    hasChildren -> pushPage(item)
                    else -> {
                        // Reserve test requests NOW, before the visible 200ms exit,
                        // so a second popup cannot launch another test in that gap.
                        if (onBeforeItem?.invoke(item) == false) return@setOnClickListener
                        reservationActive = onBeforeItem != null
                        pendingItem = item
                        dismissAnimated()
                    }
                }
            }
        }
    }

    private fun round(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(12).toFloat()
    }

    // ------------------------------------------------------------- page paging

    private fun pushPage(item: MenuItem) {
        if (transitioning || exiting) return
        val sub = item.subMenu ?: return
        pageStack.addLast(current ?: return)
        switchPages(buildPage(sub, item.title), forward = true)
    }

    private fun popPage() {
        if (transitioning || exiting) return
        // Only submenu pages carry a title; the root page never slides back.
        val current = current ?: return
        if (current.title == null) return
        // Return to the actual parent, not always the root. Rebuilding the
        // parent page also re-reads live checked/enabled/visible states.
        val parent = pageStack.removeLastOrNull() ?: return
        switchPages(buildPage(parent.menu, parent.title), forward = false)
    }

    private fun switchPages(next: Page, forward: Boolean) {
        val from = current ?: return
        if (transitioning) return
        transitioning = true
        current = next
        val startWidth = surfaceWidth()
        val rtl = anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val direction = if (rtl) -1f else 1f
        val screen = visibleFrame()
        val width = startWidth // One stable width: wrapped submenu labels never reflow per frame.
        val targetHeight = pageHeight(next, (width - surface.paddingLeft - surface.paddingRight).coerceAtLeast(1), screen)
        val startHeight = height
        val startX = lastX
        val targetX = popupX(width, screen)
        val startY = lastY
        val targetY = if (aboveAnchor) (startY + startHeight - targetHeight)
            .coerceAtLeast(screen.top + dp(8)) else startY
        // Freeze each page at its OWN viewport height. A growing MATCH_PARENT outgoing
        // ScrollView reveals previously clipped bottom rows for a frame during back/forward.
        val innerWidth = (width - surface.paddingLeft - surface.paddingRight).coerceAtLeast(1)
        val pad = surface.paddingTop + surface.paddingBottom
        from.view.layoutParams = FrameLayout.LayoutParams(innerWidth, (startHeight - pad).coerceAtLeast(1))
        from.view.setBackgroundColor(surfaceColor)
        next.view.setBackgroundColor(surfaceColor)
        val params = FrameLayout.LayoutParams(innerWidth, (targetHeight - pad).coerceAtLeast(1))
        next.view.measure(View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(params.height, View.MeasureSpec.EXACTLY))
        next.view.layout(0, 0, innerWidth, params.height)
        if (forward) {
            next.view.translationX = direction * width
            pager.addView(next.view, params)
        } else {
            // Parent stays stationary under the departing child, exactly as in
            // the manual. Only the child page ever moves horizontally.
            pager.addView(next.view, 0, params)
        }
        pageAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = PAGE_DURATION_MS
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                val f = it.animatedValue as Float
                if (forward) next.view.translationX = direction * width * (1f - f)
                else from.view.translationX = direction * width * f
                val h = (startHeight + (targetHeight - startHeight) * f).toInt()
                val w = (startWidth + (width - startWidth) * f).toInt()
                lastX = CompactMenuGeometry.x((startX + (targetX - startX) * f).toInt(),
                    screen.left, screen.right, w, dp(8))
                lastY = (startY + (targetY - startY) * f).toInt()
                setWindowSize(w, h)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    pageAnimator = null
                    pager.removeView(from.view)
                    next.view.translationX = 0f
                    setWindowSize(width, targetHeight)
                    transitioning = false
                }
            })
            start()
        }
    }

    private fun stopPageAnimation() {
        pageAnimator?.removeAllListeners()
        pageAnimator?.removeAllUpdateListeners()
        pageAnimator?.cancel()
        pageAnimator = null
        transitioning = false
    }

    // Selection closes after the visible exit; platform Back/outside cancellation
    // clears a staged choice instead of executing a stale action.
    fun dismissAnimated() = beginClose(true)

    override fun dismiss() {
        if (exiting) {
            pendingItem = null
            cancelReservation()
            return
        }
        beginClose(false)
    }

    private fun beginClose(deliverSelection: Boolean) {
        if (removed || exiting) return
        if (!deliverSelection) {
            pendingItem = null
            cancelReservation()
        }
        exiting = true
        stopPageAnimation()
        if (!isShowing) {
            cancelImmediately()
            return
        }
        PopupEntrance.exit(surface, aboveAnchor, anchor) {
            exitCompleted = deliverSelection
            super.dismiss()
        }
    }

    fun cancelImmediately() {
        pendingItem = null
        cancelReservation()
        exitCompleted = false
        exiting = true
        stopPageAnimation()
        PopupEntrance.cancel(surface)
        anchor.removeOnAttachStateChangeListener(anchorAttach)
        super.dismiss()
        removed = true
    }

    private fun dispatchItem(item: MenuItem) {
        // MenuBuilder's normal dispatch preserves item listeners, menu-level
        // callbacks, intents and checked/exclusive-group semantics. Only when
        // that dispatch is unhandled do we invoke this popup's business hook.
        val handled = current?.menu?.performIdentifierAction(item.itemId, 0) == true
        if (!handled) onItem(item)
    }

    companion object {
        const val PAGE_DURATION_MS = 300L
    }
}
