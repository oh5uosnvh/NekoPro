package io.nekohasekai.sagernet.ui

internal object ConfigurationNavigation {
    fun groupDestination(currentIndex: Int, selectedIndex: Int): Int =
        if (selectedIndex < 0 || currentIndex == selectedIndex) 0 else selectedIndex

    fun cardDestination(ids: List<Long>, selectedId: Long, bottom: Boolean): Long? =
        if (bottom) ids.lastOrNull() else selectedId.takeIf(ids::contains) ?: ids.firstOrNull()
}
