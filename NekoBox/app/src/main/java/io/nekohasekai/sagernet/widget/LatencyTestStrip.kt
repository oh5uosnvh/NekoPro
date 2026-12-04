package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.animation.LinearInterpolator
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import io.nekohasekai.sagernet.R
import kotlin.math.roundToInt

/** Fixed notification surface. The spinner remains a RenderThread-animated child. */
class LatencyTestStrip @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    enum class State { HIDDEN, RUNNING, RESULT, EMPTY }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val spinner = LatencySpinnerView(context, R.drawable.latency_spinner_strip)
    private val ink = TransientBarSurface.foreground(context)
    private val green = ContextCompat.getColor(context, R.color.vpn_bar_green)
    private val red = ContextCompat.getColor(context, R.color.vpn_bar_red)
    private var reference: View? = null
    private var textInset = dp(16)
    private var textGap = 0f
    private var cancelWidth = 0f
    private var counterWidth = 0f
    private var failedWidth = 0f
    private var counterText = "0/0"
    private var failedText = "0"
    private var resultText = emptyList<Pair<String, Int>>()
    private var resultWidth = 0f
    private var cancelPressed = false
    private var onCancel: (() -> Unit)? = null
    private var retire: Runnable? = null
    private var travelAnimator: ValueAnimator? = null
    private var contentAnimator: ValueAnimator? = null
    private var counterAnimator: ValueAnimator? = null
    private var counterOpacity = 1f
    private var drawnCounter = counterText
    private var drawnFailed = failedText
    private var travel = 1f
    private var exiting = false
    private var entering = false
    private var contentProgress = 1f
    private var restingY = 0
    private var collapseRunning = false

    var state = State.HIDDEN
        private set
    var displayedDone = 0
        private set
    var displayedTotal = 0
        private set
    var displayedFailed = 0
        private set
    var displayedAvailable = 0
        private set
    var displayedMessage: CharSequence = ""
        private set

    init {
        id = R.id.latency_test_strip
        visibility = GONE
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        background = TransientBarSurface.background(context)
        clipToOutline = true
        textPaint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics)
        refreshTextMetrics()
        spinner.setTint(green)
        addView(spinner, LayoutParams(dp(18), dp(18), Gravity.LEFT or Gravity.CENTER_VERTICAL).apply {
            leftMargin = textInset
        })
    }

    internal fun setSizeReference(reference: View) {
        this.reference = reference
        elevation = reference.elevation
        val label = reference.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        textPaint.textSize = label.textSize
        textPaint.typeface = label.typeface
        textInset = reference.paddingLeft + label.paddingLeft +
            (label.layoutParams as MarginLayoutParams).leftMargin
        (spinner.layoutParams as LayoutParams).leftMargin = textInset
        refreshTextMetrics()
    }

    fun setCancelListener(listener: (() -> Unit)?) { onCancel = listener }

    internal fun positionAtBaseline(offsetY: Int) {
        restingY = offsetY
        applyTravel()
        if (entering) {
            entering = false
            revealFromBaseline()
        }
    }

    fun updateRunning(done: Int, total: Int, failed: Int) {
        val starting = state != State.RUNNING
        if (starting) {
            stopPendingWork()
            state = State.RUNNING
            isClickable = true
            displayedMessage = ""
            displayedAvailable = 0
            ViewCompat.setAccessibilityPaneTitle(this, "延迟测试进行中")
            showStrip()
            spinner.setActive(true)
        }
        if (!starting && displayedDone == done && displayedTotal == total && displayedFailed == failed) return
        if (starting || displayedTotal != total) {
            val digit = ('0'..'9').maxOf { textPaint.measureText(it.toString()) }
            failedWidth = digit * total.coerceAtLeast(0).toString().length
            counterWidth = 2 * failedWidth + textPaint.measureText("/")
        }
        displayedDone = done.coerceAtLeast(0)
        displayedTotal = total.coerceAtLeast(0)
        displayedFailed = failed.coerceAtLeast(0)
        counterText = "$displayedDone/$displayedTotal"
        failedText = displayedFailed.toString()
        contentDescription = "延迟测试：$counterText，失败 $failedText，可取消"
        if (starting || !canAnimateContent()) settleCounter()
        else animateCounter()
        invalidate()
    }

    fun showResult(available: Int, failed: Int, interrupted: Boolean = false) {
        displayedAvailable = available.coerceAtLeast(0)
        displayedFailed = failed.coerceAtLeast(0)
        displayedMessage = ""
        val title = if (interrupted) "测试中断" else "测试完成"
        val success = "可用:$displayedAvailable"
        val failures = resources.getString(R.string.connection_test_failed_count, displayedFailed)
        showSummary(State.RESULT, title, "$title，$success，$failures", listOf(title to ink, success to green, failures to red))
    }

    fun showEmpty(message: CharSequence) {
        displayedDone = 0
        displayedTotal = 0
        displayedAvailable = 0
        displayedFailed = 0
        displayedMessage = message
        showSummary(State.EMPTY, message, message, listOf(message.toString() to ink))
    }

    private fun showSummary(next: State, title: CharSequence, description: CharSequence,
                            text: List<Pair<String, Int>>) {
        val wasRunning = state == State.RUNNING
        stopPendingWork()
        state = next
        isClickable = false
        cancelPressed = false
        resultText = text
        resultWidth = text.fold(0f) { width, (part, _) -> width + textPaint.measureText(part) } +
            textGap * (text.size - 1)
        ViewCompat.setAccessibilityPaneTitle(this, title)
        contentDescription = description
        collapseRunning = wasRunning
        if (!wasRunning) spinner.setActive(false)
        contentProgress = if (wasRunning) 0f else COLLAPSE_END
        showStrip()
        // Fast tests can finish during entrance. Keep the surface still during the content swap.
        startSummaryWhenSettled()
    }

    private fun startSummaryWhenSettled() {
        if (entering || travelAnimator != null || contentAnimator != null || contentProgress >= 1f) return
        if (!canAnimateContent()) {
            collapseRunning = false
            spinner.setActive(false)
            contentProgress = 1f
            invalidate()
            scheduleRetire()
            return
        }
        contentAnimator = ValueAnimator.ofFloat(contentProgress, 1f).apply {
            duration = if (collapseRunning) ContentMotion.EXIT_MS + ContentMotion.ENTER_MS else ContentMotion.ENTER_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                contentProgress = it.animatedValue as Float
                if (collapseRunning && contentProgress >= COLLAPSE_END) {
                    collapseRunning = false
                    spinner.setActive(false)
                }
                invalidate()
            }
            onFinished {
                contentAnimator = null
                scheduleRetire()
            }
        }
        contentAnimator?.start()
    }

    private fun scheduleRetire() {
        retire = Runnable(::retract).also { postDelayed(it, 2000L) }
    }

    private fun animateCounter() {
        // A fast batch can publish many results in a single frame. Coalesce during the
        // exit phase, and keep the latest count live through the entrance phase.
        if (counterAnimator != null) {
            if (counterAnimator?.animatedFraction?.let { it >= COLLAPSE_END } == true) {
                drawnCounter = counterText
                drawnFailed = failedText
            }
            return
        }
        counterAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ContentMotion.EXIT_MS + ContentMotion.ENTER_MS
            interpolator = LinearInterpolator()
            addUpdateListener {
                val phase = it.animatedFraction
                if (phase < COLLAPSE_END) {
                    counterOpacity = 1f - ContentMotion.easing.getInterpolation(phase / COLLAPSE_END)
                } else {
                    drawnCounter = counterText
                    drawnFailed = failedText
                    counterOpacity = enterOpacity(phase)
                }
                invalidate()
            }
            onFinished { counterAnimator = null }
        }
        counterAnimator?.start()
    }

    private fun settleCounter() {
        counterAnimator?.cancel()
        counterAnimator = null
        counterOpacity = 1f
        drawnCounter = counterText
        drawnFailed = failedText
    }

    private fun enterOpacity(phase: Float) = ContentMotion.easing.getInterpolation(
        ((phase - COLLAPSE_END) / (1f - COLLAPSE_END)).coerceIn(0f, 1f),
    )

    private fun showStrip() {
        if (visibility != VISIBLE) {
            travel = 0f
            visibility = VISIBLE
            entering = reference != null
        }
        if (!entering && travel < 1f && (travelAnimator == null || exiting)) revealFromBaseline()
    }

    private fun revealFromBaseline() = animateTravel(1f, 330L, ::startSummaryWhenSettled)

    private fun retract() {
        retire = null
        entering = false
        animateTravel(0f, 290L) {
            visibility = GONE
            state = State.HIDDEN
            exiting = false
        }
    }

    private fun animateTravel(target: Float, millis: Long, end: () -> Unit = {}) {
        travelAnimator?.cancel()
        travelAnimator = null
        exiting = target == 0f
        if (!context.motionEnabled()) {
            travel = target
            applyTravel()
            end()
            return
        }
        travelAnimator = ValueAnimator.ofFloat(travel, target).apply {
            duration = millis
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener {
                travel = it.animatedValue as Float
                applyTravel()
            }
            onFinished {
                travelAnimator = null
                end()
            }
        }
        travelAnimator?.start()
    }

    private fun applyTravel() {
        // At zero the bottom edge meets the card clip line, not the top of the screen.
        translationY = restingY - height * (1f - travel)
    }

    private fun refreshTextMetrics() {
        textGap = textPaint.measureText("中").coerceAtLeast(1f)
        cancelWidth = textPaint.measureText("取消")
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sizeReference = reference
        if (sizeReference != null) {
            sizeReference.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            super.onMeasure(
                MeasureSpec.makeMeasureSpec(sizeReference.measuredWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(compactHeight(sizeReference.measuredHeight), MeasureSpec.EXACTLY),
            )
        } else {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    internal fun compactHeight(referenceHeight: Int): Int =
        (referenceHeight - dp(8)).coerceAtLeast(maxOf(dp(36),
            kotlin.math.ceil(textPaint.fontMetrics.descent - textPaint.fontMetrics.ascent).toInt() + dp(8)))

    override fun dispatchDraw(canvas: Canvas) {
        val cy = height / 2f
        val collapsed = collapseRunning
        val save = if (collapsed) {
            val opacity = 1f - ContentMotion.easing.getInterpolation(contentProgress / COLLAPSE_END)
            val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(),
                (opacity * 255f).roundToInt())
            val scale = ContentMotion.scale(opacity)
            canvas.scale(scale, scale, width / 2f, cy)
            layer
        } else canvas.save()

        if (state == State.RUNNING || collapsed) {
            drawRunning(canvas, cy)
        } else if (state != State.HIDDEN) {
            drawResult(canvas, cy)
        }
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }

    private fun drawRunning(canvas: Canvas, cy: Float) {
        val start = textInset + spinner.measuredWidth + textGap
        val cancel = cancelPosition()
        val available = (cancel - textGap - start).coerceAtLeast(1f)
        val scale = (available / (counterWidth + textGap + failedWidth)).coerceAtMost(1f)
        val save = canvas.save()
        val contentScale = ContentMotion.scale(counterOpacity)
        canvas.scale(scale * contentScale, contentScale, start, cy)
        paintText(canvas, drawnCounter, start, cy, ink, counterOpacity)
        paintText(canvas, drawnFailed, start + counterWidth + textGap, cy, red, counterOpacity)
        canvas.restoreToCount(save)
        paintText(canvas, "取消", cancel, cy, ink)
    }

    private fun drawResult(canvas: Canvas, cy: Float) {
        val opacity = enterOpacity(contentProgress)
        val scale = ContentMotion.scale(opacity)
        val room = (width - 2f * textInset).coerceAtLeast(1f)
        canvas.scale(scale * (room / resultWidth.coerceAtLeast(1f)).coerceAtMost(1f), scale, textInset.toFloat(), cy)
        var x = textInset.toFloat()
        for ((text, color) in resultText) {
            paintText(canvas, text, x, cy, color, opacity)
            x += textPaint.measureText(text) + textGap
        }
    }

    private fun paintText(canvas: Canvas, text: String, x: Float, cy: Float, color: Int, opacity: Float = 1f) {
        textPaint.color = color
        if (opacity < 1f) textPaint.alpha = (textPaint.alpha * opacity).roundToInt()
        canvas.drawText(text, x, cy - (textPaint.ascent() + textPaint.descent()) / 2f, textPaint)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun cancelPosition() = width - textInset - cancelWidth

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (state != State.RUNNING) return false
        val overCancel = event.x >= cancelPosition() - dp(8) && event.x <= width && event.y in 0f..height.toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> cancelPressed = overCancel
            MotionEvent.ACTION_UP -> {
                val activate = cancelPressed && overCancel
                cancelPressed = false
                if (activate) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> cancelPressed = false
        }
        return cancelPressed
    }

    override fun performClick(): Boolean {
        if (state != State.RUNNING) return false
        super.performClick()
        onCancel?.invoke()
        return true
    }

    private fun stopPendingWork() {
        settleCounter()
        retire?.let(::removeCallbacks)
        retire = null
        contentAnimator?.cancel()
        contentAnimator = null
        collapseRunning = false
        contentProgress = 1f
    }

    fun release() {
        stopPendingWork()
        entering = false
        travelAnimator?.cancel()
        travelAnimator = null
        spinner.setActive(false)
        state = State.HIDDEN
        onCancel = null
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    private fun Animator.onFinished(action: () -> Unit) {
        addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) { cancelled = true }
            override fun onAnimationEnd(animation: Animator) { if (!cancelled) action() }
        })
    }

    private companion object {
        const val COLLAPSE_END = .375f
    }
}
