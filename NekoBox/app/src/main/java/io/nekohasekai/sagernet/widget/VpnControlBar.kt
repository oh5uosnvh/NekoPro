package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.bg.BaseService
import kotlin.math.PI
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
    private val status = label(14f, R.color.vpn_bar_text, Gravity.START, bold = true)
    private val latency = label(14f, R.color.vpn_bar_muted, Gravity.CENTER_HORIZONTAL, bold = true)
    private val down = label(13f, R.color.vpn_bar_text, Gravity.END)
    private val up = label(13f, R.color.vpn_bar_text, Gravity.END)
    private val toggle = VpnToggle(context)
    private val connection = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        background = RippleDrawable(ColorStateList.valueOf(0x227f7f7f), null, shape(-1, 12))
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
        addView(down, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(up, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
    }
    private val panel = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(76)
        setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
        background = shape(color(R.color.vpn_bar_panel), 30)
        elevation = dp(4).toFloat()
        addView(connection, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(toggle, LinearLayout.LayoutParams(dp(76), dp(60)))
        addView(rates, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }
    private var dotAnimator: ValueAnimator? = null
    private var breathe = false
    private var compactLayout: Boolean? = null
    private var ready = false

    init {
        clipChildren = false
        clipToPadding = false
        setPaddingRelative(dp(14), dp(4), dp(14), dp(14))
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        ready = true
        renderState(BaseService.State.Idle)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec) - paddingStart - paddingEnd
        val panelWidth = width.coerceIn(0, dp(440))
        if (panel.layoutParams.width != panelWidth) panel.layoutParams.width = panelWidth
        val compact = panelWidth <= dp(332)
        if (compactLayout != compact) {
            compactLayout = compact
            val padding = dp(if (compact) 12 else 18)
            panel.setPaddingRelative(padding, dp(8), padding, dp(8))
            status.textSize = if (compact) 12f else 14f
            latency.textSize = if (compact) 12f else 14f
            down.textSize = if (compact) 11f else 13f
            up.textSize = if (compact) 11f else 13f
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun label(sp: Float, textColor: Int, gravity: Int, bold: Boolean = false) = TextView(context).apply {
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
    fun onTest(listener: () -> Unit) = connection.setOnClickListener { listener() }

    fun renderState(next: BaseService.State, failed: Boolean = false, pendingStart: Boolean = false) {
        val starting = next == BaseService.State.Connecting || pendingStart
        val running = starting || next.connected
        toggle.setRunning(running)
        toggle.isEnabled = !pendingStart && next != BaseService.State.Stopping
        toggle.contentDescription = context.getString(if (running) R.string.vpn_bar_stop else R.string.vpn_bar_start)
        status.setText(when {
            failed -> R.string.vpn_bar_failed
            starting -> R.string.vpn_bar_connecting
            next.connected -> R.string.vpn_bar_connected
            next == BaseService.State.Stopping -> R.string.vpn_bar_stopping
            else -> R.string.vpn_bar_idle
        })
        status.setTextColor(color(if (failed) R.color.vpn_bar_red else R.color.vpn_bar_text))
        statusDot.background = shape(color(when {
            failed -> R.color.vpn_bar_red
            next.connected -> R.color.vpn_bar_green
            else -> R.color.vpn_bar_idle_color
        }), 8)
        renderDotAnimation(starting)
        connection.isClickable = next.connected
        if (!next.connected) {
            renderLatency(null)
            renderSpeed(null, null)
        }
    }

    fun renderLatency(ms: Int?, checking: Boolean = false, failed: Boolean = false) {
        val band = vpnLatencyBand(ms)
        latency.text = when {
            checking -> context.getString(R.string.vpn_bar_latency_checking)
            failed -> context.getString(R.string.vpn_bar_latency_failed)
            else -> context.getString(R.string.vpn_bar_latency, if (band == 0) "--" else ms.toString())
        }
        latency.setTextColor(color(when {
            failed || band == 3 -> R.color.vpn_bar_red
            band == 1 -> R.color.vpn_bar_green
            band == 2 -> R.color.vpn_bar_yellow
            else -> R.color.vpn_bar_muted
        }))
    }

    fun renderSpeed(tx: Long?, rx: Long?, direct: Boolean = false) {
        val download = formatVpnRate(rx)
        val upload = formatVpnRate(tx)
        down.text = context.getString(R.string.vpn_bar_rate_down, download)
        up.text = context.getString(R.string.vpn_bar_rate_up, upload)
        down.contentDescription = context.getString(if (direct) R.string.vpn_bar_direct_download else R.string.vpn_bar_download, download)
        up.contentDescription = context.getString(if (direct) R.string.vpn_bar_direct_upload else R.string.vpn_bar_upload, upload)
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
        isFocusable = true
        val focusMask = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(-1) }
        background = RippleDrawable(ColorStateList.valueOf(0x227f7f7f), null, focusMask)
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
        val pressScale = if (isPressed) .94f else 1f
        canvas.scale(pressScale, pressScale)
        val unit = 58 * density / 100
        val phase = (spin + 40f * progress) * PI / 180
        shape.rewind()
        for (i in circleX.indices) {
            val angle = 9 * (i * PI / 90 - phase + PI / 2)
            val wave = cos(angle) - .14 * cos(2 * angle)
            val radius = (50 + progress * (2 * wave - 2)) * unit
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
        canvas.scale(1.5f * density, 1.5f * density * blink)
        canvas.rotate(progress * 90f)
        canvas.translate(-12f, -12f)
        paint.color = ink
        paint.style = Paint.Style.FILL_AND_STROKE
        paint.strokeWidth = 1.6f
        paint.strokeJoin = Paint.Join.ROUND
        for (start in 0..8 step 8) {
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
