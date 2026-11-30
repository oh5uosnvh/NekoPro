package io.nekohasekai.sagernet.ipinfo

/** Display-only gate: probing and cached results must never change screenshot privacy. */
internal object TopologyDisplayPolicy {
    /** Do not even build topology text (including hints/provider labels) while the eye is closed. */
    inline fun visibleText(hidden: Boolean, content: () -> CharSequence?): CharSequence? =
        if (hidden) null else content()?.takeUnless { it.isBlank() }
}
