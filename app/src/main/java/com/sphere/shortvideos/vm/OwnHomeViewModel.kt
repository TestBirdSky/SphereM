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

    fun load(refresh: Boolean) {
        if ((refresh || banner.value == null) && bannerJob?.isActive != true) {
            bannerJob = viewModelScope.launch {
                OwnCatalog.banner()?.let { banner.value = it.cards }
            }
        }
        if (tags.value.isNullOrEmpty() && (refresh || tags.value == null) && tagsJob?.isActive != true) {
            tagsJob = viewModelScope.launch {
                OwnCatalog.tags()?.let { tags.value = it }
            }
        }
    }
}
