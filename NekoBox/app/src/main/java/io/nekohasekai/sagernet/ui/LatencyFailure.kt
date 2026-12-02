package io.nekohasekai.sagernet.ui

internal enum class LatencyFailure {
    TIMEOUT, UNAVAILABLE, CONNECTION_RESET;

    companion object {
        private val reset = Regex("\\b(?:econnreset|connection (?:was )?reset)\\b", RegexOption.IGNORE_CASE)
        private val timeout = Regex("\\b(?:etimedout|timeout|timed out|deadline exceeded)\\b", RegexOption.IGNORE_CASE)

        // TCP tests used to persist the translated timeout label. Match those old values
        // even if the app language changed after the measurement was saved.
        private val legacyTimeoutLabels = setOf(
            "超时", "逾時", "بدون پاسخ", "Тайм-аут", "Se acabó el tiempo", "Tidsavbrudd",
            "Час очікування минув", "Zaman Aşımı", "نفذ الوقت",
        )

        fun fromSavedError(error: String?): LatencyFailure = when {
            error.isNullOrBlank() -> UNAVAILABLE
            reset.containsMatchIn(error) -> CONNECTION_RESET
            error.trim() in legacyTimeoutLabels || timeout.containsMatchIn(error) -> TIMEOUT
            else -> UNAVAILABLE
        }
    }
}
