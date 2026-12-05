package io.nekohasekai.sagernet.utils

/** Only the newest UI crash is offered automatically; acknowledging it never deletes the log. */
internal object CrashReportSelection {
    private val reportName = Regex("crash-([0-9]+)-([0-9]+)-(java|java-system|native|anr)\\.log")

    data class Id(val name: String, val timestamp: Long, val pid: Int, val kind: String)

    fun parse(name: String): Id? {
        val (_, timestamp, pid, kind) = reportName.matchEntire(name)?.groupValues ?: return null
        return Id(name, timestamp.toLongOrNull() ?: return null, pid.toIntOrNull() ?: return null, kind)
    }

    fun <T> pending(ordered: List<T>, isUi: (T) -> Boolean, wasShown: (T) -> Boolean): T? =
        ordered.firstOrNull(isUi)?.takeUnless(wasShown)

    // A busy VPN process must not evict the report waiting for the user in the UI process.
    fun <T> excess(ordered: List<T>, limit: Int, newestUi: T?): List<T> =
        ordered.filterNot { it == newestUi }.drop(if (newestUi == null) limit else limit - 1)

    fun matchesJavaExit(id: Id, pid: Int, exitTime: Long): Boolean =
        id.kind == "java" && id.pid == pid && exitTime - id.timestamp in -2_000L..60_000L
}
