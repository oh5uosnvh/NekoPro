package io.nekohasekai.sagernet.ui

internal data class RouteOutboundLabel(val outbound: Long, val text: String, val color: Int)

/** Owns the label actually being drawn separately from the latest persisted choice. */
internal class RouteOutboundTransition {
    data class Frame(val label: RouteOutboundLabel, val opacity: Float) {
        val scale get() = .78f + .22f * opacity
    }

    var frame: Frame? = null
        private set
    var running = false
        private set

    private var owner: Long? = null
    private var target: RouteOutboundLabel? = null
    private var exiting = false
    private var exitOpacity = 1f

    /** Returns true only when a new animation clock is needed. */
    fun bind(ruleId: Long, label: RouteOutboundLabel, animate: Boolean): Boolean {
        if (owner != ruleId || !animate) {
            owner = ruleId
            target = label
            finish()
            return false
        }
        if (target == label) return false
        target = label
        // During exit, only replace the destination. Never flash an unshown intermediate choice.
        if (running && exiting) return false
        exitOpacity = checkNotNull(frame).opacity
        exiting = true
        running = true
        return true
    }

    fun advance(elapsedMs: Float, ease: (Float) -> Float) {
        if (!running) return
        val latest = checkNotNull(target)
        val current = checkNotNull(frame)
        frame = if (elapsedMs < EXIT_MS) {
            current.copy(opacity = exitOpacity * (1f - ease((elapsedMs / EXIT_MS).coerceIn(0f, 1f))))
        } else {
            exiting = false
            Frame(latest, ease(((elapsedMs - EXIT_MS) / ENTER_MS).coerceIn(0f, 1f)))
        }
    }

    fun finish() {
        running = false
        exiting = false
        frame = target?.let { Frame(it, 1f) }
    }

    fun recycle() {
        finish()
        owner = null
    }

    companion object {
        const val EXIT_MS = 90L
        const val ENTER_MS = 150L
    }
}
