package io.nekohasekai.sagernet.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.group.DuplicateGroupScanner
import io.nekohasekai.sagernet.group.DuplicateGroupScanner.Match
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only scan summaries live here; none of the scanned groups/profiles are put in saved state. */
internal class DuplicateGroupSession : ViewModel() {
    sealed interface Result {
        data object NotScanned : Result
        data object Scanning : Result
        data object Failed : Result
        data class Ready(val matches: List<Match>) : Result
    }

    data class Browse(val match: Match, val groupId: Long, val previousGroupId: Long)
    data class Anchor(val position: Int, val offset: Int)
    data class State(
        val result: Result = Result.NotScanned,
        val showResults: Boolean = false,
        val browse: Browse? = null,
        val hidden: Set<Long> = emptySet(),
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    var anchor: Anchor? = null
    var pendingResultReturn = false
        private set
    private var scan: Job? = null

    fun open() {
        val current = state.value
        if (current.browse != null) return
        mutableState.value = current.copy(showResults = true)
        if (current.result == Result.NotScanned || current.result == Result.Failed) rescan()
    }

    fun rescan() {
        if (scan?.isActive == true || state.value.browse != null) return
        anchor = null
        mutableState.value = state.value.copy(result = Result.Scanning, showResults = true)
        scan = viewModelScope.launch {
            val next = try {
                val matches = withContext(Dispatchers.IO) {
                    val groups = SagerDatabase.groupDao.allGroups()
                    DuplicateGroupScanner.scan(groups, SagerDatabase.proxyDao::getByGroup)
                }
                Result.Ready(matches)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A database/decoder exception may contain private profile fields.
                Result.Failed
            }
            mutableState.value = state.value.copy(result = next)
        }
    }

    fun dismissResults() {
        mutableState.value = state.value.copy(showResults = false)
    }

    fun resultContains(match: Match, id: Long): Boolean =
        (state.value.result as? Result.Ready)?.matches?.any { it === match } == true &&
            (match.primary.id == id || match.duplicates.any { it.id == id })

    fun beginBrowse(match: Match, id: Long, previousGroupId: Long): Boolean {
        val current = state.value
        if (!canBrowse(match, id)) return false
        mutableState.value = current.copy(
            showResults = false,
            browse = Browse(match, id, current.browse?.previousGroupId ?: previousGroupId),
        )
        return true
    }

    fun canBrowse(match: Match, id: Long): Boolean = resultContains(match, id) &&
        state.value.let { it.showResults || it.browse?.match === match }

    fun finishBrowse(returnToResults: Boolean): Browse? {
        val current = state.value
        val browse = current.browse ?: return null
        pendingResultReturn = returnToResults
        mutableState.value = current.copy(browse = null, showResults = false)
        return browse
    }

    fun resumeResults() {
        if (!pendingResultReturn) return
        pendingResultReturn = false
        mutableState.value = state.value.copy(showResults = true)
    }

    fun hideDuplicates(result: Result.Ready) {
        val current = state.value
        if (current.result !== result) return
        val primaryIds = result.matches.mapTo(HashSet()) { it.primary.id }
        val duplicateIds = result.matches.flatMap { match -> match.duplicates.map { it.id } }
        mutableState.value = current.copy(hidden = duplicateIds.toSet() - primaryIds)
    }

    fun clearFilter() {
        mutableState.value = state.value.copy(hidden = emptySet())
    }
}
