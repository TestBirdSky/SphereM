package com.sphere.shortvideos.vm

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sphere.shortvideos.data.own.OwnCatalogPage
import com.sphere.shortvideos.data.own.OwnDramaCard
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class OwnCatalogViewModel : ViewModel() {
    data class State(
        val cards: List<OwnDramaCard> = emptyList(),
        val loading: Boolean = false,
        val loaded: Boolean = false,
        val failed: Boolean = false,
        val hasMore: Boolean = false,
    )

    val state = MutableLiveData(State())
    private var job: Job? = null
    private var nextPage: Int? = null
    private var lastSuccessfulRefreshAtMs = 0L

    fun loadInitial(request: suspend (Int) -> OwnCatalogPage?) {
        if (state.value?.loaded == true || job?.isActive == true) return
        load(refresh = true, request = request)
    }

    fun load(
        refresh: Boolean,
        minRefreshIntervalMs: Long = 0L,
        request: suspend (Int) -> OwnCatalogPage?,
    ): Boolean {
        val previous = state.value ?: State()
        if (job?.isActive == true || (!refresh && !previous.hasMore)) return false
        if (refresh && previous.loaded && !previous.failed && lastSuccessfulRefreshAtMs > 0L &&
            System.currentTimeMillis() - lastSuccessfulRefreshAtMs < minRefreshIntervalMs
        ) return false
        val page = if (refresh) 1 else nextPage ?: return false
        state.value = previous.copy(loading = true, failed = false)
        job = viewModelScope.launch {
            val result = request(page)
            state.value = if (result == null) {
                previous.copy(loaded = true, failed = true)
            } else {
                if (refresh) lastSuccessfulRefreshAtMs = System.currentTimeMillis()
                val cards = if (refresh) result.cards else (previous.cards + result.cards).distinctBy { it.lookup }
                nextPage = result.nextPage
                State(cards = cards, loaded = true, hasMore = nextPage != null)
            }
        }
        return true
    }

    companion object {
        const val HOME_REFRESH_INTERVAL_MS = 10 * 60 * 1000L
    }
}
