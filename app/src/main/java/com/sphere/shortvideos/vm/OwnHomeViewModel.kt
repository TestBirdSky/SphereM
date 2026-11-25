package com.sphere.shortvideos.vm

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sphere.shortvideos.data.own.OwnCatalog
import com.sphere.shortvideos.data.own.OwnDramaCard
import com.sphere.shortvideos.data.own.OwnTag
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class OwnHomeViewModel : ViewModel() {
    val banner = MutableLiveData<List<OwnDramaCard>>()
    val tags = MutableLiveData<List<OwnTag>>()
    private var bannerJob: Job? = null
    private var tagsJob: Job? = null
    private var bannerLoadedAtMs = 0L
    private var tagsLoadedAtMs = 0L

    fun load(refresh: Boolean) {
        val now = System.currentTimeMillis()
        val refreshBanner = refresh && now - bannerLoadedAtMs >= OwnCatalogViewModel.HOME_REFRESH_INTERVAL_MS
        if ((banner.value == null || refreshBanner) && bannerJob?.isActive != true) {
            bannerJob = viewModelScope.launch {
                OwnCatalog.banner()?.let {
                    bannerLoadedAtMs = System.currentTimeMillis()
                    banner.value = it.cards
                }
            }
        }
        val refreshTags = refresh && now - tagsLoadedAtMs >= OwnCatalogViewModel.HOME_REFRESH_INTERVAL_MS
        if ((tags.value == null || refreshTags) && tagsJob?.isActive != true) {
            tagsJob = viewModelScope.launch {
                OwnCatalog.tags()?.let {
                    tagsLoadedAtMs = System.currentTimeMillis()
                    tags.value = it
                }
            }
        }
    }
}
