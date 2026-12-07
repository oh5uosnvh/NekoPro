package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot
import java.lang.ref.WeakReference

/** Same-task handoff for editors opened from Configuration. All state is main-thread, in memory. */
internal object ConfigurationEditorMotion {
    private const val EXTRA_TICKET = "io.nekohasekai.sagernet.extra.CONFIGURATION_EDITOR_MOTION"
    private const val HANDOFF_TIMEOUT_MS = 2500L
    private val handler = Handler(Looper.getMainLooper())
    private var nextTicket = 0L
    private var session: Session? = null
    private var reveal: Reveal? = null

    private class Session(
        val ticket: Long,
        host: MainActivity,
        val targetClass: String?,
        var opening: Bitmap?,
    ) {
        val host = WeakReference(host)
        var editor: WeakReference<ThemedActivity>? = null
        var closing: Bitmap? = null
        var editorReady = false
        val timeout = Runnable { clear(this) }
    }

    fun open(host: MainActivity, intent: Intent) {
        val previous = session
        // The underlying card can receive two events before WindowManager pauses it.
        if (previous != null && previous.host.get() === host &&
            (previous.editor == null || previous.closing != null)) return
        previous?.let(::clear)
        if (host.isFinishing || host.isDestroyed) return
        val old = capture(host)
        val pending = old?.let { Session(++nextTicket, host, intent.component?.className, it) }
        if (pending != null) {
            session = pending
            handler.postDelayed(pending.timeout, HANDOFF_TIMEOUT_MS)
        }
        try {
            host.startActivity(Intent(intent).putExtra(EXTRA_TICKET, pending?.ticket ?: 0L)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        } catch (failure: RuntimeException) {
            pending?.let(::clear)
            throw failure
        }
    }

    fun isEntry(activity: Activity): Boolean = activity.intent?.hasExtra(EXTRA_TICKET) == true

    fun created(activity: ThemedActivity, savedState: Bundle?) {
        val current = session ?: return
        if (savedState != null || activity.intent.getLongExtra(EXTRA_TICKET, 0L) != current.ticket ||
            activity.javaClass.name != current.targetClass || activity.taskId != current.host.get()?.taskId ||
            current.editor != null) return
        val bitmap = current.opening ?: return
        current.opening = null
        handler.removeCallbacks(current.timeout)
        current.editor = WeakReference(activity)
        if (Build.VERSION.SDK_INT >= 34) {
            // Keep the OS's cross-activity Back animation from playing over the app animation.
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        show(activity, bitmap)
    }

    fun contentReady(activity: ThemedActivity) {
        session?.takeIf { it.editor?.get() === activity }?.editorReady = true
        reveal?.takeIf { it.activity === activity }?.ready()
    }

    fun resumed(activity: ThemedActivity) {
        val current = session ?: return
        if (current.host.get() !== activity) return
        val bitmap = current.closing ?: return
        clear(current)
        // onResume may run without onStop and well before the first returning frame.
        // Install the cover now, then wait for the real hierarchy's pre-draw.
        show(activity, bitmap)
        contentReady(activity)
    }

    fun paused(activity: ThemedActivity) {
        reveal?.takeIf { it.activity === activity }?.dispose()
    }

    fun destroyed(activity: ThemedActivity) {
        paused(activity)
        session?.takeIf { it.host.get() === activity || (it.editor?.get() === activity && it.closing == null) }
            ?.let(::clear)
    }

    fun blocksTouch(activity: ThemedActivity): Boolean = reveal?.activity === activity

    /** Called before the real finish(): the editor's last pixels are still available here. */
    fun finishing(activity: ThemedActivity): Boolean {
        val current = session ?: return false
        if (current.editor?.get() !== activity || activity.isFinishing || current.closing != null) return false
        val host = current.host.get()
        if (host == null || host.isFinishing || host.isDestroyed) return false
        reveal?.takeIf { it.activity === activity }?.dispose()
        // Returning before content loaded should not animate a blank editor or the old host image.
        val bitmap = if (current.editorReady) capture(activity) else null
        if (bitmap == null) clear(current) else {
            current.closing = bitmap
            handler.postDelayed(current.timeout, HANDOFF_TIMEOUT_MS)
        }
        return true
    }

    @Suppress("DEPRECATION")
    fun suppressLegacyWindowMotion(activity: Activity) {
        if (Build.VERSION.SDK_INT < 34) activity.overridePendingTransition(0, 0)
    }

    private fun capture(activity: ThemedActivity): Bitmap? {
        if (activity.pageTransitionDurationMs() == 0) return null
        val root = activity.window.decorView
        if (!root.isAttachedToWindow || root.windowVisibility != View.VISIBLE) return null
        return NightThemeSnapshot.capture(root)
    }

    private fun clear(current: Session) {
        handler.removeCallbacks(current.timeout)
        current.opening = null
        current.closing = null
        if (session === current) session = null
    }

    private fun show(activity: ThemedActivity, bitmap: Bitmap) {
        val duration = activity.pageTransitionDurationMs()
        if (duration == 0) return
        reveal?.dispose()
        reveal = Reveal(activity, bitmap, duration.toLong())
    }

    /**
     * Render on one opaque window. First shrink/fade the departing pixels to the canvas;
     * only then grow/fade in the actual receiving view. There is NO frame with both sets
     * of chrome visible. System bars/IME stay with Android, not a second translucent window.
     */
    internal data class Frame(val oldScale: Float, val oldAlpha: Int, val canvasAlpha: Int, val newScale: Float)

    /** Values actually drawn by the opaque cover, used by the real navigation regression. */
    internal fun lastDrawnFrame(activity: ThemedActivity): Frame? =
        reveal?.takeIf { it.activity === activity }?.lastDrawnFrame

    private class Reveal(val activity: ThemedActivity, bitmap: Bitmap, private val durationMs: Long) {
        private val root = activity.window.decorView
        private val cover = Cover(bitmap, ContextCompat.getColor(activity, R.color.surge_canvas))
        private val timeout = Runnable { dispose() }
        private val startTask = Runnable { if (!start()) dispose() }
        private val focus = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused && contentIsReady) root.invalidate()
        }
        private val preDraw = ViewTreeObserver.OnPreDrawListener {
            // Never stretch the old image across a resize, even while the editor is loading.
            if (root.width != cover.bounds.width() || root.height != cover.bounds.height()) {
                dispose()
            } else if (contentIsReady && root.hasWindowFocus()) {
                removeListeners()
                // Leave the cover fully opaque through this draw. Start on the next
                // traversal so a slow first buffer / late focus cannot eat the exit phase.
                root.postOnAnimation(startTask)
            }
            true
        }
        private var animator: ValueAnimator? = null
        private var content: View? = null
        private var scaleX = 1f
        private var scaleY = 1f
        private var contentIsReady = false
        val lastDrawnFrame get() = cover.lastDrawnFrame

        init {
            cover.setBounds(0, 0, bitmap.width, bitmap.height)
            root.overlay.add(cover)
            root.viewTreeObserver.apply {
                addOnPreDrawListener(preDraw)
                addOnWindowFocusChangeListener(focus)
            }
            handler.postDelayed(timeout, HANDOFF_TIMEOUT_MS)
        }

        fun ready() {
            contentIsReady = true
            root.invalidate()
        }

        private fun start(): Boolean {
            if (!root.hasWindowFocus() || root.width != cover.bounds.width() || root.height != cover.bounds.height() ||
                !activity.pageMotionEnabled()) return false
            val page = activity.findViewById<View>(android.R.id.content) ?: return false
            if (page.width == 0 || page.height == 0) return false
            handler.removeCallbacks(timeout)
            content = page
            scaleX = page.scaleX
            scaleY = page.scaleY
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs
                interpolator = LinearInterpolator()
                addUpdateListener {
                    if (root.width != cover.bounds.width() || root.height != cover.bounds.height()) {
                        dispose()
                    } else {
                        val frame = frameAt(it.animatedFraction)
                        cover.applyFrame(frame)
                        page.scaleX = scaleX * frame.newScale
                        page.scaleY = scaleY * frame.newScale
                    }
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) { dispose() }
                })
                start()
            }
            return true
        }

        private fun removeListeners() {
            // A pre-attach observer is merged into the live observer on attach.
            root.viewTreeObserver.apply {
                removeOnPreDrawListener(preDraw)
                removeOnWindowFocusChangeListener(focus)
            }
        }

        fun dispose() {
            handler.removeCallbacks(timeout)
            root.removeCallbacks(startTask)
            removeListeners()
            animator?.apply { removeAllUpdateListeners(); removeAllListeners(); cancel() }
            animator = null
            content?.apply { this.scaleX = this@Reveal.scaleX; this.scaleY = this@Reveal.scaleY }
            content = null
            root.overlay.remove(cover)
            if (reveal === this) reveal = null
            // RenderThread can still have a reference to the bitmap. Do not recycle it here.
        }
    }

    private const val HANDOFF_FRACTION = .48f
    private fun frameAt(fraction: Float): Frame {
        val out = UiPageMotion.progress(fraction / HANDOFF_FRACTION)
        val incoming = UiPageMotion.progress((fraction - HANDOFF_FRACTION) / (1f - HANDOFF_FRACTION))
        return Frame(UiPageMotion.scale(1f - out), ((1f - out) * 255).toInt(),
            ((1f - incoming) * 255).toInt(), UiPageMotion.scale(incoming))
    }

    private class Cover(private val bitmap: Bitmap, private val color: Int) : Drawable() {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private var frame = frameAt(0f)
        var lastDrawnFrame: Frame? = null
            private set

        fun applyFrame(frame: Frame) {
            this.frame = frame
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            lastDrawnFrame = frame
            paint.color = color
            paint.alpha = frame.canvasAlpha
            canvas.drawRect(bounds, paint)
            if (frame.oldAlpha == 0) return
            paint.alpha = frame.oldAlpha
            val save = canvas.save()
            canvas.scale(frame.oldScale, frame.oldScale, bounds.exactCenterX(), bounds.exactCenterY())
            canvas.drawBitmap(bitmap, null, bounds, paint)
            canvas.restoreToCount(save)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Android")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
