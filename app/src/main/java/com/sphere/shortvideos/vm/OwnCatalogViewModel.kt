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

    fun loadInitial(request: suspend (Int) -> OwnCatalogPage?) {
        if (state.value?.loaded == true || job?.isActive == true) return
        load(refresh = true, request)
    }

    fun load(refresh: Boolean, request: suspend (Int) -> OwnCatalogPage?) {
        val previous = state.value ?: State()
        if (job?.isActive == true || (!refresh && !previous.hasMore)) return
        val page = if (refresh) 1 else nextPage ?: return
        state.value = previous.copy(loading = true, failed = false)
        job = viewModelScope.launch {
            val result = request(page)
            state.value = if (result == null) {
                previous.copy(loaded = true, failed = true)
            } else {
                val cards = if (refresh) result.cards else (previous.cards + result.cards).distinctBy { it.lookup }
                nextPage = result.nextPage
                State(cards = cards, loaded = true, hasMore = nextPage != null)
            }
        }
    }
}
