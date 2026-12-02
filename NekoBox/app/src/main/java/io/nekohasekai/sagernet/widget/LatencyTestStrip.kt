package io.nekohasekai.sagernet.widget

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import io.nekohasekai.sagernet.R
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The actual (non-WebView) floating latency strip.  It is deliberately one View:
 * changing a counter therefore never measures or lays out the pager/list.
 */
class LatencyTestStrip @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : View(context, attrs) {
    enum class State { HIDDEN, RUNNING, RESULT, EMPTY }

    private val density = resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val spinnerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private var typeface: Typeface = Typeface.DEFAULT
    private var sizePx = 15f * resources.displayMetrics.scaledDensity
    private var barHeight = defaultHeight(density)
    private var surfaceColor = ContextCompat.getColor(context, R.color.pre26_latency_strip_surface)
    private var foregroundColor = Color.BLACK
    private var accent = resolve(R.attr.colorPrimary, Color.DKGRAY)
    private var green = ContextCompat.getColor(context, R.color.material_green_500)
    private var red = ContextCompat.getColor(context, R.color.material_red_500)
    private var current = State.HIDDEN
    private var done = 0
    private var total = 0
    private var failed = 0
    private var available = 0
    private var interrupted = false
    private var message: CharSequence = ""
    private var generation = 0L
    private var resultFraction = 1f
    private var animatedWidth = 0f
    private var targetWidth = 0f
    private var contentWidth = 0f
    private var sessionWidth = 0f
    private var maxWidth = Int.MAX_VALUE
    private var slideAnimator: ValueAnimator? = null
    /** Single scene offset; surface, glyphs and border always move together. */
    private var stripOffset = 0f
    private var stripAnimator: ValueAnimator? = null
    private var spinnerAnimator: ValueAnimator? = null
    private var retire: Runnable? = null
    private var onCancel: (() -> Unit)? = null
    private var cancelLeft = 0f
    private var counterWidth = 0f
    private var counterText = "0/0"
    private var failedText = "0"
    private var resultFailureText = ""
    private var cancelWidth = 0f
    private var textGap = 0f
    private var runningSnapshot = false
    private var cancelPressed = false

    init {
        id = R.id.latency_test_strip
        visibility = GONE
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        surfacePaint.style = Paint.Style.FILL
        refreshTheme()
        refreshMetrics()
    }

    val state: State get() = current
    val isRunning: Boolean get() = current == State.RUNNING
    val displayedDone: Int get() = done
    val displayedTotal: Int get() = total
    val displayedFailed: Int get() = failed
    val displayedAvailable: Int get() = available
    val displayedMessage: CharSequence get() = message

    fun setCancelListener(listener: (() -> Unit)?) { onCancel = listener }

    /** Copies the real group-name pill's measured text metrics and height. */
    fun copyPillStyle(pill: TextView?, measuredHeight: Int) {
        var changed = false
        pill?.let {
            val nextTypeface = it.typeface ?: Typeface.DEFAULT
            if (typeface != nextTypeface || sizePx != it.textSize || textPaint.textScaleX != it.textScaleX) changed = true
            typeface = nextTypeface
            sizePx = it.textSize
            textPaint.textScaleX = it.textScaleX
        }
        if (measuredHeight > 0 && barHeight != measuredHeight) { barHeight = measuredHeight; changed = true }
        refreshTheme()
        refreshMetrics()
        if (current == State.RUNNING) resizeRunning()
        if (changed) requestLayout()
        invalidate()
    }

    fun setAvailableWidth(width: Int) {
        maxWidth = width.coerceAtLeast(dp(48))
        if (current == State.RUNNING) resizeRunning()
        else if (current == State.HIDDEN) animatedWidth = intrinsicWidth().coerceAtMost(maxWidth).toFloat()
        invalidate()
    }

    fun showRunning(done: Int, total: Int, failed: Int) {
        stopRetire()
        generation++
        current = State.RUNNING
        this.done = done.coerceAtLeast(0)
        this.total = total.coerceAtLeast(0)
        this.failed = failed.coerceAtLeast(0)
        message = ""
        interrupted = false
        resultFraction = 0f
        runningSnapshot = true
        stopSlide()
        visibility = VISIBLE
        ViewCompat.setAccessibilityPaneTitle(this, "延迟测试进行中")
        cacheProgressText()
        resizeRunning()
        translationX = 0f
        animateStripOffset(-sessionWidth, 0f)
        startSpinner()
        invalidate()
    }

    fun updateRunning(done: Int, total: Int, failed: Int) {
        if (current != State.RUNNING) return showRunning(done, total, failed)
        if (this.done == done && this.total == total && this.failed == failed) return
        val totalChanged = this.total != total
        this.done = done.coerceAtLeast(0)
        this.total = total.coerceAtLeast(0)
        this.failed = failed.coerceAtLeast(0)
        cacheProgressText()
        if (totalChanged) resizeRunning()
        invalidate()
    }

    private fun cacheProgressText() {
        counterText = "$done/$total"
        failedText = failed.toString()
        contentDescription = "延迟测试：$counterText，失败 $failedText，可取消"
    }

    private fun resizeRunning() {
        // Reserve counter slots from the total. Progress only repaints the text.
        val maxDigit = ('0'..'9').maxOf { textPaint.measureText(it.toString()) }
        val digits = total.toString().length
        counterWidth = 2 * digits * maxDigit + textPaint.measureText("/")
        val horizontal = paddingStartPx() + paddingEndPx()
        val runningBudget = spinnerSize(barHeight.toFloat()) + counterWidth + digits * maxDigit +
            cancelWidth + 3 * textGap + horizontal
        val resultBudget = max(textPaint.measureText("测试完成"), textPaint.measureText("测试中断")) +
            textPaint.measureText("可用:$total") + textPaint.measureText(failureSummary(total)) +
            2 * textGap + horizontal
        sessionWidth = max(dp(72).toFloat(), max(runningBudget, resultBudget)).coerceAtMost(maxWidth.toFloat())
        animatedWidth = sessionWidth
        contentWidth = sessionWidth
        targetWidth = sessionWidth
    }

    fun showResult(available: Int, failed: Int, interrupted: Boolean = false) {
        stopRetire()
        generation++
        current = State.RESULT
        stopSpinner()
        stopSlide()
        this.available = available.coerceAtLeast(0)
        this.failed = failed.coerceAtLeast(0)
        resultFailureText = failureSummary(this.failed)
        this.interrupted = interrupted
        message = ""
        resultFraction = 0f
        visibility = VISIBLE
        targetWidth = (if (sessionWidth > 0f) sessionWidth else intrinsicWidth().toFloat()).coerceAtMost(maxWidth.toFloat())
        animatedWidth = targetWidth
        contentWidth = targetWidth
        ViewCompat.setAccessibilityPaneTitle(this, if (interrupted) "测试中断" else "测试完成")
        contentDescription = "${if (interrupted) "测试中断" else "测试完成"}，可用:${this.available}，$resultFailureText"
        val token = generation
        slideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            addUpdateListener { resultFraction = it.animatedValue as Float; invalidate() }
            doOnEnd { if (token == generation && current == State.RESULT) scheduleRetire(token) }
            start()
        }
        invalidate()
    }

    fun showEmpty(message: CharSequence) {
        val wasHidden = current == State.HIDDEN || visibility != VISIBLE
        stopRetire()
        stopStripAnimation()
        translationX = 0f
        stripOffset = 0f
        runningSnapshot = false
        generation++
        current = State.EMPTY
        stopSpinner()
        stopSlide()
        this.message = message
        this.available = 0
        this.failed = 0
        this.done = 0
        this.total = 0
        interrupted = false
        resultFraction = 0f
        visibility = VISIBLE
        sessionWidth = intrinsicWidth().coerceAtMost(maxWidth).toFloat()
        targetWidth = sessionWidth
        animatedWidth = targetWidth
        contentWidth = targetWidth
        ViewCompat.setAccessibilityPaneTitle(this, message)
        contentDescription = message
        if (wasHidden) animateStripOffset(-targetWidth, 0f)
        val token = generation
        slideAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420L
            addUpdateListener { resultFraction = it.animatedValue as Float; invalidate() }
            doOnEnd { if (token == generation && current == State.EMPTY) scheduleRetire(token) }
            start()
        }
        invalidate()
    }

    fun release() {
        generation++
        stopRetire(); stopSpinner(); stopSlide(); stopStripAnimation()
        current = State.HIDDEN
        runningSnapshot = false
        translationX = 0f
        stripOffset = 0f
        onCancel = null
        visibility = GONE
    }

    override fun onDetachedFromWindow() { release(); super.onDetachedFromWindow() }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            else -> (if (maxWidth != Int.MAX_VALUE) maxWidth.toFloat() else if (animatedWidth > 0f) animatedWidth else intrinsicWidth().toFloat()).roundToInt()
        }
        val height = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            else -> barHeight
        }
        setMeasuredDimension(width.coerceAtLeast(1), height.coerceAtLeast(1))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = (if (current == State.RUNNING) contentWidth else animatedWidth).coerceIn(1f, width.toFloat()); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val scene = canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), h)
        canvas.translate(stripOffset, 0f)
        when (current) {
            State.RUNNING -> {
                drawSurface(canvas, w, h)
                drawRunning(canvas, w, h)
            }
            State.RESULT, State.EMPTY -> {
                // Keep the running snapshot underneath: the result is an opaque
                // surface that slides over it, not a replacement of the strip.
                if (runningSnapshot) {
                    drawSurface(canvas, w, h)
                    drawRunning(canvas, w, h)
                }
                canvas.save()
                canvas.clipRect(0f, 0f, w, h)
                canvas.translate(-w * (1f - resultFraction), 0f)
                // Surface, text AND perimeter are one scene. Drawing the
                // perimeter outside this translation was the source of the
                // visible frame/text desynchronization during completion.
                drawSurface(canvas, w, h)
                drawResult(canvas, w, h)
                canvas.restore()
            }
            State.HIDDEN -> Unit
        }
        canvas.restoreToCount(scene)
    }

    private fun drawSurface(canvas: Canvas, w: Float, h: Float) {
        surfacePaint.color = surfaceColor
        bounds.set(0f, 0f, w, h)
        canvas.drawRoundRect(bounds, h / 2f, h / 2f, surfacePaint)
    }

    private fun drawRunning(canvas: Canvas, w: Float, h: Float) {
        textPaint.color = foregroundColor; textPaint.textSize = sizePx; textPaint.typeface = typeface
        val cy = h / 2f
        val spinnerSize = spinnerSize(h)
        val spinnerCx = paddingStartPx() + spinnerSize / 2f
        val phase = if (current == State.RUNNING) (SystemClock.uptimeMillis() % 900L) * .4f else 0f
        val save = canvas.save()
        canvas.rotate(phase, spinnerCx, cy)
        for (i in 0 until 12) {
            val alpha = (45 + i * 18).coerceAtMost(235)
            spinnerPaint.color = green; spinnerPaint.alpha = alpha
            canvas.drawCircle(spinnerCx + spinnerX[i] * spinnerSize,
                cy + spinnerY[i] * spinnerSize, max(1f, density * 1.25f), spinnerPaint)
        }
        canvas.restoreToCount(save)
        val x = spinnerCx + spinnerSize / 2f + textGap
        paintText(canvas, counterText, x, cy, foregroundColor)
        paintText(canvas, failedText, x + counterWidth + textGap, cy, red)
        cancelLeft = w - paddingEndPx() - cancelWidth
        if (current == State.RUNNING) paintText(canvas, "取消", cancelLeft, cy, accent)
    }

    private fun drawResult(canvas: Canvas, w: Float, h: Float) {
        textPaint.textSize = sizePx; textPaint.typeface = typeface
        val cy = h / 2f; val gap = textGap; var x = paddingStartPx()
        val title = if (interrupted) "测试中断" else "测试完成"
        val needed = if (current == State.EMPTY) textPaint.measureText(message.toString())
            else textPaint.measureText(title) + gap + textPaint.measureText("可用:$available") +
                gap + textPaint.measureText(resultFailureText)
        val room = (w - paddingStartPx() - paddingEndPx()).coerceAtLeast(1f)
        val save = canvas.save()
        // Preserve the same outer surface even for large result counts. Only its
        // inner text group fits to the available room; the perimeter never jumps.
        canvas.translate(x, cy)
        canvas.scale(minOf(1f, room / needed.coerceAtLeast(1f)), 1f)
        canvas.translate(-x, -cy)
        if (current == State.EMPTY) drawText(canvas, message.toString(), x, cy, foregroundColor)
        else {
            x = drawText(canvas, title, x, cy, foregroundColor) + gap
            x = drawText(canvas, "可用:$available", x, cy, green) + gap
            paintText(canvas, resultFailureText, x, cy, red)
        }
        canvas.restoreToCount(save)
    }

    private fun drawText(canvas: Canvas, value: String, x: Float, cy: Float, color: Int): Float {
        paintText(canvas, value, x, cy, color)
        return x + textPaint.measureText(value)
    }

    private fun paintText(canvas: Canvas, value: String, x: Float, cy: Float, color: Int) {
        textPaint.color = color
        val baseline = cy - (textPaint.ascent() + textPaint.descent()) / 2f
        canvas.drawText(value, x, baseline, textPaint)
    }

    private fun intrinsicWidth(): Int {
        textPaint.textSize = sizePx; textPaint.typeface = typeface
        val gap = textGap; val horizontal = paddingStartPx() + paddingEndPx()
        val content = when (current) {
            State.RUNNING -> min(barHeight * .42f, dp(18).toFloat()) + gap +
                textPaint.measureText("$done/$total") + gap + textPaint.measureText(failed.toString()) + gap + textPaint.measureText("取消")
            State.RESULT -> textPaint.measureText(if (interrupted) "测试中断" else "测试完成") + gap +
                textPaint.measureText("可用:$available") + gap + textPaint.measureText(resultFailureText)
            State.EMPTY -> textPaint.measureText(message.toString())
            State.HIDDEN -> textPaint.measureText("测试完成")
        }
        return ceil(content + horizontal).toInt().coerceAtLeast(dp(72))
    }

    private fun refreshMetrics() {
        textPaint.textSize = sizePx
        textPaint.typeface = typeface
        textGap = max(1f, textPaint.measureText("中"))
        cancelWidth = textPaint.measureText("取消")
    }

    private fun failureSummary(count: Int) = resources.getString(R.string.connection_test_failed_count, count)
    private fun spinnerSize(height: Float) = min(height * .42f, dp(18).toFloat())
    private fun paddingStartPx(): Float = max(dp(12).toFloat(), barHeight * .42f)
    private fun paddingEndPx(): Float = max(dp(12).toFloat(), barHeight * .42f)
    private fun dp(v: Int) = (v * density + .5f).toInt()

    private fun refreshTheme() {
        surfaceColor = ContextCompat.getColor(context, R.color.pre26_latency_strip_surface)
        val lum = (Color.red(surfaceColor) * .2126f + Color.green(surfaceColor) * .7152f + Color.blue(surfaceColor) * .0722f) / 255f
        foregroundColor = if (lum > .52f) Color.rgb(25, 25, 25) else Color.WHITE
        accent = resolve(R.attr.colorPrimary, foregroundColor)
        invalidate()
    }

    companion object {
        private val spinnerX = FloatArray(12) { (kotlin.math.sin(it * Math.PI / 6) * .38).toFloat() }
        private val spinnerY = FloatArray(12) { (-kotlin.math.cos(it * Math.PI / 6) * .38).toFloat() }
        internal fun defaultHeight(density: Float): Int = (34 * density + .5f).toInt().coerceAtLeast(1)
    }

    private fun resolve(attr: Int, fallback: Int): Int {
        val value = context.obtainStyledAttributes(intArrayOf(attr))
        return try { value.getColor(0, fallback) } finally { value.recycle() }
    }

    private fun startSpinner() {
        if (spinnerAnimator?.isRunning == true) return
        spinnerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900L; repeatCount = ValueAnimator.INFINITE
            addUpdateListener { if (current == State.RUNNING) invalidate() }
            start()
        }
    }
    private fun stopSpinner() { spinnerAnimator?.cancel(); spinnerAnimator = null }
    private fun stopSlide() {
        slideAnimator?.removeAllListeners(); slideAnimator?.removeAllUpdateListeners()
        slideAnimator?.cancel(); slideAnimator = null
    }
    private fun stopRetire() { retire?.let(::removeCallbacks); retire = null }
    private fun stopStripAnimation() {
        stripAnimator?.removeAllListeners()
        stripAnimator?.removeAllUpdateListeners()
        stripAnimator?.cancel()
        stripAnimator = null
    }
    private fun animateStripOffset(from: Float, to: Float, end: (() -> Unit)? = null) {
        stopStripAnimation()
        stripOffset = from
        stripAnimator = ValueAnimator.ofFloat(from, to).apply {
            duration = 420L
            addUpdateListener { stripOffset = it.animatedValue as Float; invalidate() }
            doOnEnd { stripOffset = to; stripAnimator = null; end?.invoke() }
            start()
        }
    }

    private fun scheduleRetire(token: Long) {
        stopRetire()
        val action = Runnable { if (token == generation && current != State.RUNNING) retract(token) }
        retire = action; postDelayed(action, 2000L)
    }
    private fun retract(token: Long) {
        if (token != generation) return
        animateStripOffset(stripOffset, -width.toFloat()) {
            if (token == generation) {
                visibility = GONE
                current = State.HIDDEN
                stripOffset = 0f
                resultFraction = 1f
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (current != State.RUNNING) return false
        val paintedWidth = contentWidth.coerceAtMost(width.toFloat())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPressed = event.x >= cancelLeft - dp(8) && event.x <= paintedWidth &&
                    event.y >= 0f && event.y <= height
                return cancelPressed
            }
            MotionEvent.ACTION_UP -> {
                val activate = cancelPressed && event.x >= cancelLeft - dp(8) && event.x <= paintedWidth
                cancelPressed = false
                if (activate) { performClick(); onCancel?.invoke() }
                return activate
            }
            MotionEvent.ACTION_CANCEL -> { cancelPressed = false; return false }
        }
        return cancelPressed
    }
    override fun performClick(): Boolean { super.performClick(); return true }

    private fun ValueAnimator.doOnEnd(action: () -> Unit) { addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) { action() }
    }) }
}
