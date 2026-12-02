package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.text.TextPaint
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal fun vpnLatencyBand(ms: Int?): Int = when {
    ms == null || ms < 0 -> 0
    ms <= 300 -> 1
    ms <= 800 -> 2
    else -> 3
}

class VpnControlBar @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)
    private fun shape(fill: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }

    private val statusDot = View(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val status = label(14f, R.color.vpn_bar_text, Gravity.START, bold = true).apply { id = R.id.vpn_bar_status }
    private val latency = label(14f, R.color.vpn_bar_muted, Gravity.END, bold = true).apply { id = R.id.vpn_bar_delay }
    private val down = RateRow("\u25bc", R.id.vpn_bar_down_arrow)
    private val up = RateRow("\u25b2", R.id.vpn_bar_up_arrow)
    private val toggle = VpnToggle(context)
    private val connection = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        addView(LinearLayout(context).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            addView(statusDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) })
            addView(status, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(latency, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
    }
    private val rates = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        addView(down, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(up, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5)
        })
    }
    private val panel = LinearLayout(context).apply {
        id = R.id.vpn_bar_readouts
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(76)
        setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
        background = shape(color(R.color.vpn_bar_panel), 30)
        elevation = dp(4).toFloat()
        addView(connection, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(toggle, LinearLayout.LayoutParams(dp(60), dp(60)))
        addView(rates, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }
    private var dotAnimator: ValueAnimator? = null
    private var breathe = false
    private var ready = false
    private var canTest = false
    private var layoutTextSize = 0f
    private val fitPaint = TextPaint()

    init {
        clipChildren = false
        clipToPadding = false
        setPaddingRelative(dp(14), dp(4), dp(14), dp(14))
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        ready = true
        renderState(BaseService.State.Idle)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        val panelWidth = (availableWidth - paddingStart - paddingEnd).coerceIn(0, dp(440))
        if (panel.layoutParams.width != panelWidth) panel.layoutParams.width = panelWidth
        val compact = availableWidth <= dp(320)
        val padding = (availableWidth * .05f).roundToInt().coerceIn(dp(12), dp(22))
        if (panel.paddingStart != padding) {
            panel.setPaddingRelative(padding, dp(8), padding, dp(8))
        }
        val statusSp = if (compact) 12f else 14f
        val rateSp = if (compact) 11 else 13
        val side = ((panelWidth - 2 * padding - dp(60)) / 2).coerceAtLeast(0)
        status.fit(statusSp, side - dp(8) - dp(6))
        val statusEnd = (dp(8) + dp(6) + ceil(status.paint.measureText(status.text.toString())).toInt()).coerceAtMost(side)
        latency.fit(statusSp, statusEnd)
        val delayPadding = (side - statusEnd).coerceAtLeast(0)
        if (latency.paddingEnd != delayPadding) latency.setPaddingRelative(0, 0, delayPadding, 0)
        if (layoutTextSize != statusSp || rateLayoutWidth != side) {
            layoutTextSize = statusSp
            rateLayoutWidth = side
            down.resize(rateSp, side)
            up.resize(rateSp, side)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var rateLayoutWidth = -1

    private fun TextView.fit(size: Float, width: Int, sample: String = text.toString()) {
        val nominal = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics,
        )
        if (width <= 2) return
        fitPaint.set(paint)
        fitPaint.textSize = nominal
        val budget = width - 1f
        // Hinted glyph widths do not scale linearly at small pixel sizes.
        while (fitPaint.measureText(sample) > budget && fitPaint.textSize > 1f) {
            fitPaint.textSize *= .97f
        }
        val fit = fitPaint.textSize
        if (kotlin.math.abs(textSize - fit) >= .05f) {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, fit)
        }
    }

    private fun label(sp: Float, textColor: Int, gravity: Int, bold: Boolean = false) = AppCompatTextView(context).apply {
        textSize = sp
        setTextColor(color(textColor))
        this.gravity = gravity
        includeFontPadding = false
        fontFeatureSettings = "tnum"
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    fun onToggle(listener: () -> Unit) = toggle.setOnClickListener { listener() }
    fun onTest(listener: () -> Unit) {
        panel.setOnClickListener { listener() }
        panel.isClickable = canTest
        panel.isFocusable = canTest
    }

    fun renderState(next: BaseService.State, failed: Boolean = false, pendingStart: Boolean = false) {
        val starting = next == BaseService.State.Connecting || pendingStart
        val running = starting || next.connected
        toggle.setRunning(running)
        toggle.isEnabled = !pendingStart && next != BaseService.State.Stopping
        toggle.contentDescription = context.getString(if (running) R.string.vpn_bar_stop else R.string.vpn_bar_start)
        val statusText = context.getString(when {
            failed -> R.string.vpn_bar_failed
            starting -> R.string.vpn_bar_connecting
            next.connected -> R.string.vpn_bar_connected
            next == BaseService.State.Stopping -> R.string.vpn_bar_stopping
            else -> R.string.vpn_bar_idle
        })
        if (status.text != statusText) {
            status.text = statusText
            requestLayout()
        }
        status.setTextColor(color(if (failed) R.color.vpn_bar_red else R.color.vpn_bar_text))
        statusDot.background = shape(color(when {
            failed -> R.color.vpn_bar_red
            next.connected -> R.color.vpn_bar_green
            else -> R.color.vpn_bar_idle_color
        }), 8)
        renderDotAnimation(starting)
        canTest = next.connected
        panel.isClickable = canTest && panel.hasOnClickListeners()
        panel.isFocusable = panel.isClickable
        if (!next.connected) {
            renderLatency(null)
            renderSpeed(null, null)
        }
    }

    fun renderLatency(ms: Int?, checking: Boolean = false, failed: Boolean = false) {
        val band = vpnLatencyBand(ms)
        val readout = when {
            checking -> context.getString(R.string.vpn_bar_latency_checking)
            failed -> context.getString(R.string.vpn_bar_latency_failed)
            else -> context.getString(R.string.vpn_bar_latency, if (band == 0) "--" else ms.toString())
        }
        if (latency.text != readout) {
            latency.text = readout
            // The fixed-width TextView can update its text without remeasuring the bar.
            requestLayout()
        }
        latency.setTextColor(color(when {
            failed || band == 3 -> R.color.vpn_bar_red
            band == 1 -> R.color.vpn_bar_green
            band == 2 -> R.color.vpn_bar_yellow
            else -> R.color.vpn_bar_muted
        }))
    }

    fun renderSpeed(tx: Long?, rx: Long?, direct: Boolean = false) {
        down.update(rx, if (direct) R.string.vpn_bar_direct_download else R.string.vpn_bar_download)
        up.update(tx, if (direct) R.string.vpn_bar_direct_upload else R.string.vpn_bar_upload)
    }

    private inner class RateRow(symbol: String, arrowId: Int) : LinearLayout(this@VpnControlBar.context) {
        private val arrow = label(13f, R.color.vpn_bar_text, Gravity.CENTER).apply { id = arrowId; text = symbol }
        private val value = label(13f, R.color.vpn_bar_text, Gravity.END)
        private val unit = label(12f, R.color.vpn_bar_muted, Gravity.START)

        init {
            layoutDirection = LAYOUT_DIRECTION_LTR
            addView(arrow, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT))
            addView(value, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(4) })
            addView(unit, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(4) })
            listOf(arrow, value, unit).forEach { it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        }

        fun resize(size: Int, width: Int) {
            // HTML grid: 1em triangle, 5ch right-aligned value, and max-content unit.
            // Reserve the widest unit across both rows so live updates cannot move the triangles.
            val columnGap = dp(4)
            val budget = (width - 2 * columnGap).coerceAtLeast(0)
            val widestUnit = "MB/s"
            arrow.setTextSize(size.toFloat())
            value.setTextSize(size.toFloat())
            unit.setTextSize(size * .92f)
            val arrowWidth = ceil(arrow.textSize).toInt()
            val valueWidth = ceil(value.paint.measureText("00000")).toInt()
            val unitWidth = ceil(unit.paint.measureText(widestUnit)).toInt()
            val total = arrowWidth + valueWidth + unitWidth
            val scale = (budget.toFloat() / total).coerceAtMost(1f)
            arrow.layoutParams.width = (arrowWidth * scale).toInt()
            value.layoutParams.width = (valueWidth * scale).toInt()
            unit.layoutParams.width = (unitWidth * scale).toInt()
            arrow.fit(size.toFloat(), arrow.layoutParams.width, "▼")
            value.fit(size.toFloat(), value.layoutParams.width, formatVpnRate(999_900L).value)
            unit.fit(size * .92f, unit.layoutParams.width, widestUnit)
        }

        fun update(bytes: Long?, description: Int) {
            val rate = formatVpnRate(bytes)
            if (value.text != rate.value) value.text = rate.value
            if (unit.text != rate.unit) unit.text = rate.unit
            val descriptionText = context.getString(description, rate)
            if (contentDescription != descriptionText) contentDescription = descriptionText
        }
    }

    private fun renderDotAnimation(starting: Boolean) {
        breathe = starting
        val animate = starting && isAttachedToWindow && isShown && windowVisibility == VISIBLE
        if (animate && dotAnimator != null) return
        dotAnimator?.cancel()
        dotAnimator = null
        statusDot.scaleX = 1f
        statusDot.scaleY = 1f
        statusDot.backgroundTintList = null
        if (animate) dotAnimator = ValueAnimator.ofArgb(color(R.color.vpn_bar_idle_color), color(R.color.vpn_bar_green)).apply {
            duration = 550
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener {
                statusDot.backgroundTintList = ColorStateList.valueOf(it.animatedValue as Int)
                val scale = .85f + .33f * it.animatedFraction
                statusDot.scaleX = scale
                statusDot.scaleY = scale
            }
            start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        renderDotAnimation(breathe)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (ready) renderDotAnimation(breathe)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (ready) renderDotAnimation(breathe)
    }

    override fun onDetachedFromWindow() {
        dotAnimator?.cancel()
        dotAnimator = null
        super.onDetachedFromWindow()
    }
}

private class VpnToggle(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shape = Path()
    private val fill = ContextCompat.getColor(context, R.color.vpn_bar_button)
    private val ink = ContextCompat.getColor(context, R.color.vpn_bar_button_ink)
    private val play = floatArrayOf(8.3f, 5.6f, 18.8f, 12f, 18.8f, 12f, 8.3f, 12f,
        8.3f, 12f, 18.8f, 12f, 18.8f, 12f, 8.3f, 18.4f)
    private val pause = floatArrayOf(5.9f, 6.9f, 18.1f, 6.9f, 18.1f, 9.1f, 5.9f, 9.1f,
        5.9f, 14.9f, 18.1f, 14.9f, 18.1f, 17.1f, 5.9f, 17.1f)
    private val density = resources.displayMetrics.density
    private val circleX = DoubleArray(180) { cos(it * PI / 90) }
    private val circleY = DoubleArray(180) { sin(it * PI / 90) }
    private var running = false
    private var progress = 0f
    private var spin = 0f
    private var transition: ValueAnimator? = null
    private var rotation: ValueAnimator? = null
    private var startedAt = 0L
    private var ready = false

    init {
        id = R.id.vpn_bar_toggle
        isFocusable = true
        if (Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
        ready = true
    }

    fun setRunning(next: Boolean) {
        if (running == next) return
        running = next
        isSelected = next
        if (next) startedAt = SystemClock.uptimeMillis()
        transition?.cancel()
        transition = null
        val target = if (next) 1f else 0f
        if (isShown && isAttachedToWindow && windowVisibility == VISIBLE) {
            transition = ValueAnimator.ofFloat(progress, target).apply {
                duration = 450
                interpolator = DecelerateInterpolator(1.5f)
                addUpdateListener { progress = it.animatedValue as Float; invalidate() }
                start()
            }
        } else {
            progress = target
            invalidate()
        }
        updateRotation()
    }

    private fun updateRotation() {
        if (!running || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE) {
            rotation?.cancel()
            rotation = null
        } else if (rotation == null) {
            rotation = ValueAnimator.ofFloat(spin, spin + 360f).apply {
                duration = 15000
                interpolator = LinearInterpolator()
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { spin = (it.animatedValue as Float) % 360f; invalidate() }
                start()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateRotation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (ready) updateRotation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (ready) updateRotation()
    }

    override fun onDetachedFromWindow() {
        transition?.cancel()
        transition = null
        rotation?.cancel()
        rotation = null
        progress = if (running) 1f else 0f
        super.onDetachedFromWindow()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.ToggleButton"
        info.isCheckable = true
        info.isChecked = running
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        if (isFocused && !isPressed) {
            paint.color = fill
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            canvas.drawCircle(0f, 0f, minOf(width, height) / 2f - density / 2f, paint)
        }
        val pressScale = if (isPressed) .94f else 1f
        canvas.scale(pressScale, pressScale)
        // The HTML canvas maps a 130-unit drawing to 58dp × 1.3.
        val canvasUnit = 58f * density / 100f
        val phase = (spin + 40f * progress) * PI / 180
        shape.rewind()
        for (i in circleX.indices) {
            val angle = 9 * (i * PI / 90 - phase + PI / 2)
            val wave = cos(angle) - .14 * cos(2 * angle)
            val radius = (50 + progress * (2 * wave - 2)) * canvasUnit
            val x = (radius * circleX[i]).toFloat()
            val y = (radius * circleY[i]).toFloat()
            if (i == 0) shape.moveTo(x, y) else shape.lineTo(x, y)
        }
        shape.close()
        paint.color = fill
        paint.style = Paint.Style.FILL
        canvas.drawPath(shape, paint)

        val elapsed = (SystemClock.uptimeMillis() - startedAt) % 2600L
        val blink = if (running && rotation?.isRunning == true && elapsed in 2440L..2599L) {
            val t = (elapsed - 2440f) / 160f
            1f - .94f * (if (t < .4f) t / .4f else (1f - t) / .6f)
        } else 1f
        val glyphUnit = 36f / 24f * canvasUnit
        canvas.scale(glyphUnit, glyphUnit * blink)
        canvas.rotate(progress * 90f)
        canvas.translate(-12f, -12f)
        paint.color = ink
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeWidth = 1.6f
        paint.strokeJoin = Paint.Join.ROUND
        if (progress == 0f) {
            shape.rewind()
            shape.moveTo(play[0], play[1])
            shape.lineTo(play[2], play[3])
            shape.lineTo(play[14], play[15])
            shape.close()
            canvas.drawPath(shape, paint)
        } else for (start in 0..8 step 8) {
            shape.rewind()
            for (vertex in start until start + 8 step 2) {
                val x = play[vertex] + (pause[vertex] - play[vertex]) * progress
                val y = play[vertex + 1] + (pause[vertex + 1] - play[vertex + 1]) * progress
                if (vertex == start) shape.moveTo(x, y) else shape.lineTo(x, y)
            }
            shape.close()
            canvas.drawPath(shape, paint)
        }
        canvas.restore()
    }
}
