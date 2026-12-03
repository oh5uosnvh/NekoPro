package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import io.nekohasekai.sagernet.R
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A static pill surface with an independently rotating child. Counter updates
 * only invalidate the surface, and do not remeasure the row.
 */
class LatencyTestStrip @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    enum class State { HIDDEN, RUNNING, RESULT, EMPTY }

    private val density = resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val spinner = LatencySpinnerView(context, R.drawable.latency_spinner_strip)
    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val typeface: Typeface = Typeface.DEFAULT
    private val sizePx = 15f * resources.displayMetrics.scaledDensity
    private val barHeight = defaultHeight(density)
    private val surfaceColor = ContextCompat.getColor(context, R.color.pre26_latency_strip_surface)
    private var foregroundColor = Color.BLACK
    private var accent = Color.DKGRAY
    private val green = ContextCompat.getColor(context, R.color.material_green_500)
    private val red = ContextCompat.getColor(context, R.color.material_red_500)
    private var current = State.HIDDEN
    private var done = 0
    private var total = 0
    private var failed = 0
    private var available = 0
    private var interrupted = false
    private var message: CharSequence = ""
    private var generation = 0L
    private var animatedWidth = 0f
    private var contentWidth = 0f
    private var sessionWidth = 0f
    private var maxWidth = Int.MAX_VALUE
    private var retire: Runnable? = null
    private var onCancel: (() -> Unit)? = null
    private var onRowVisibility: ((Boolean) -> Unit)? = null
    private var counterWidth = 0f
    private var counterText = "0/0"
    private var failedText = "0"
    private var resultFailureText = ""
    private var cancelWidth = 0f
    private var textGap = 0f
    private var cancelPressed = false

    init {
        id = R.id.latency_test_strip
        visibility = GONE
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setWillNotDraw(false)
        spinner.setActive(false)
        addView(spinner, LayoutParams(1, 1))
        surfacePaint.style = Paint.Style.FILL
        refreshTheme()
        refreshMetrics()
        updateSpinnerGeometry()
    }

    val state: State get() = current
    val isRunning: Boolean get() = current == State.RUNNING
    val displayedDone: Int get() = done
    val displayedTotal: Int get() = total
    val displayedFailed: Int get() = failed
    val displayedAvailable: Int get() = available
    val displayedMessage: CharSequence get() = message

    fun setCancelListener(listener: (() -> Unit)?) { onCancel = listener }

    fun setRowVisibilityListener(listener: (Boolean) -> Unit) { onRowVisibility = listener }

    private fun showRow(): Boolean {
        if (visibility == VISIBLE) return false
        visibility = VISIBLE
        onRowVisibility?.invoke(true)
        return true
    }

    private fun enterStrip() {
        stopStripAnimation()
        // The entire pill, including its cancel affordance, appears together.
        translationX = 0f
        translationY = dp(4).toFloat()
        alpha = 0f
        animate().alpha(1f).translationY(0f).setDuration(220L).start()
    }

    fun setAvailableWidth(width: Int) {
        maxWidth = width.coerceAtLeast(dp(48))
        if (current == State.RUNNING) resizeRunning()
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
        ViewCompat.setAccessibilityPaneTitle(this, "延迟测试进行中")
        cacheProgressText()
        resizeRunning()
        spinner.setTint(green)
        showRow()
        enterStrip()
        spinner.setActive(true)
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
    }

    fun showResult(available: Int, failed: Int, interrupted: Boolean = false) {
        stopRetire()
        generation++
        current = State.RESULT
        spinner.setActive(false)
        cancelPressed = false
        this.available = available.coerceAtLeast(0)
        this.failed = failed.coerceAtLeast(0)
        resultFailureText = failureSummary(this.failed)
        this.interrupted = interrupted
        message = ""
        val title = if (interrupted) "测试中断" else "测试完成"
        animatedWidth = (if (sessionWidth > 0f) sessionWidth else intrinsicWidth().toFloat())
            .coerceAtMost(maxWidth.toFloat())
        cacheResultText(title, "可用:${this.available}", resultFailureText)
        if (showRow()) enterStrip()
        ViewCompat.setAccessibilityPaneTitle(this, title)
        contentDescription = "$title，可用:${this.available}，$resultFailureText"
        scheduleRetire(generation)
        invalidate()
    }

    fun showEmpty(message: CharSequence) {
        stopRetire()
        generation++
        current = State.EMPTY
        spinner.setActive(false)
        cancelPressed = false
        sessionWidth = 0f
        this.message = message
        available = 0
        failed = 0
        done = 0
        total = 0
        interrupted = false
        animatedWidth = intrinsicWidth().coerceAtMost(maxWidth).toFloat()
        cacheResultText(message.toString(), "", "")
        if (showRow()) enterStrip()
        ViewCompat.setAccessibilityPaneTitle(this, message)
        contentDescription = message
        scheduleRetire(generation)
        invalidate()
    }

    fun release() {
        generation++
        stopRetire()
        stopStripAnimation()
        spinner.setActive(false)
        current = State.HIDDEN
        translationX = 0f
        onCancel = null
        onRowVisibility = null
        visibility = GONE
    }

    private fun updateSpinnerGeometry() {
        val lp = spinner.layoutParams as LayoutParams
        val size = spinnerSize(barHeight.toFloat()).roundToInt().coerceAtLeast(1)
        val left = paddingStartPx().roundToInt()
        if (lp.width == size && lp.height == size && lp.leftMargin == left) return
        lp.width = size
        lp.height = size
        lp.leftMargin = left
        lp.gravity = android.view.Gravity.LEFT or android.view.Gravity.CENTER_VERTICAL
        spinner.layoutParams = lp
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            else -> (if (maxWidth != Int.MAX_VALUE) maxWidth.toFloat() else if (animatedWidth > 0f) animatedWidth else intrinsicWidth().toFloat()).roundToInt()
        }
        val height = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            else -> barHeight
        }
        super.onMeasure(MeasureSpec.makeMeasureSpec(width.coerceAtLeast(1), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height.coerceAtLeast(1), MeasureSpec.EXACTLY))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (current == State.HIDDEN || width == 0 || height == 0) return
        val w = (if (current == State.RUNNING) contentWidth else animatedWidth).coerceIn(1f, width.toFloat())
        val h = height.toFloat()
        drawSurface(canvas, w, h)
        if (current == State.RUNNING) drawRunning(canvas, w, h) else drawResult(canvas, w, h)
    }

    private fun drawSurface(canvas: Canvas, w: Float, h: Float) {
        surfacePaint.color = surfaceColor
        bounds.set(0f, 0f, w, h)
        canvas.drawRoundRect(bounds, h / 2f, h / 2f, surfacePaint)
    }

    private fun drawRunning(canvas: Canvas, w: Float, h: Float) {
        textPaint.color = foregroundColor; textPaint.textSize = sizePx; textPaint.typeface = typeface
        val cy = h / 2f
        val x = paddingStartPx() + spinnerSize(h) + textGap
        paintText(canvas, counterText, x, cy, foregroundColor)
        paintText(canvas, failedText, x + counterWidth + textGap, cy, red)
        paintText(canvas, "取消", cancelPosition(w), cy, accent)
    }

    private var resultTitle = ""
    private var resultAvailable = ""
    private var resultNeeded = 0f
    private var resultAvailableX = 0f
    private var resultFailedX = 0f

    private fun cacheResultText(title: String, available: String, failed: String) {
        resultTitle = title
        resultAvailable = available
        resultAvailableX = textPaint.measureText(title) + textGap
        resultFailedX = resultAvailableX + textPaint.measureText(available) + textGap
        resultNeeded = if (failed.isEmpty()) textPaint.measureText(title)
            else resultFailedX + textPaint.measureText(failed)
    }

    private fun drawResult(canvas: Canvas, w: Float, h: Float) {
        val cy = h / 2f
        val x = paddingStartPx()
        val room = (w - x - paddingEndPx()).coerceAtLeast(1f)
        val save = canvas.save()
        canvas.scale(minOf(1f, room / resultNeeded.coerceAtLeast(1f)), 1f, x, cy)
        paintText(canvas, resultTitle, x, cy, foregroundColor)
        if (current == State.RESULT) {
            paintText(canvas, resultAvailable, x + resultAvailableX, cy, green)
            paintText(canvas, resultFailureText, x + resultFailedX, cy, red)
        }
        canvas.restoreToCount(save)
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
        val lum = (Color.red(surfaceColor) * .2126f + Color.green(surfaceColor) * .7152f + Color.blue(surfaceColor) * .0722f) / 255f
        foregroundColor = if (lum > .52f) Color.rgb(25, 25, 25) else Color.WHITE
        accent = resolve(R.attr.colorPrimary, foregroundColor)
        invalidate()
    }

    companion object {
        internal fun defaultHeight(density: Float): Int = (34 * density + .5f).toInt().coerceAtLeast(1)
    }

    private fun resolve(attr: Int, fallback: Int): Int {
        val value = context.obtainStyledAttributes(intArrayOf(attr))
        return try { value.getColor(0, fallback) } finally { value.recycle() }
    }

    private fun stopRetire() { retire?.let(::removeCallbacks); retire = null }

    private fun stopStripAnimation() {
        animate().withEndAction(null).cancel()
    }

    // Animate the whole recorded scene via a view property. The label and pill
    // surface stay in the same position relative to one another throughout.
    private fun moveStrip(from: Float, to: Float, end: (() -> Unit)? = null) {
        stopStripAnimation()
        translationX = from
        animate().translationX(to).setDuration(320L).withEndAction(end?.let { Runnable(it) }).start()
    }

    private fun scheduleRetire(token: Long) {
        stopRetire()
        val action = Runnable { if (token == generation && current != State.RUNNING) retract(token) }
        retire = action; postDelayed(action, 2000L)
    }
    private fun retract(token: Long) {
        if (token != generation) return
        moveStrip(translationX, -animatedWidth) {
            if (token == generation) {
                visibility = GONE
                onRowVisibility?.invoke(false)
                current = State.HIDDEN
                translationX = 0f
            }
        }
    }

    private fun cancelPosition(w: Float) = w - paddingEndPx() - cancelWidth

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (current != State.RUNNING) return false
        val paintedWidth = contentWidth.coerceAtMost(width.toFloat())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPressed = event.x >= cancelPosition(paintedWidth) - dp(8) && event.x <= paintedWidth &&
                    event.y >= 0f && event.y <= height
                return cancelPressed
            }
            MotionEvent.ACTION_UP -> {
                val activate = cancelPressed && event.x >= cancelPosition(paintedWidth) - dp(8) && event.x <= paintedWidth
                cancelPressed = false
                if (activate) performClick()
                return activate
            }
            MotionEvent.ACTION_CANCEL -> { cancelPressed = false; return false }
        }
        return cancelPressed
    }
    override fun performClick(): Boolean {
        if (current != State.RUNNING) return super.performClick()
        super.performClick()
        onCancel?.invoke()
        return true
    }

}
