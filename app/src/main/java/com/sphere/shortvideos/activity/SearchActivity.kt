package com.sphere.shortvideos.activity

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bytedance.sdk.shortplay.api.PSSDK
import com.bytedance.sdk.shortplay.api.ShortPlay
import com.google.gson.Gson
import com.scwang.smart.refresh.footer.BallPulseFooter
import com.sphere.shortvideos.GlobalConstants
import com.sphere.shortvideos.R
import com.sphere.shortvideos.baseui.GenericBindActivity
import com.sphere.shortvideos.databinding.ActivitySearchBinding
import com.sphere.shortvideos.databinding.ItemDramaInfoBinding
import com.sphere.shortvideos.dp2Px
import com.sphere.shortvideos.helper.DramaRecommendPool
import com.sphere.shortvideos.helper.ad.AdUtils
import com.sphere.shortvideos.helper.ad.SearchAdHelper
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.mmkv.MMKVData
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.nextView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class SearchActivity : GenericBindActivity<ActivitySearchBinding>() {

    companion object {
        private const val PAGE_SIZE = 18
        private const val HOT_COUNT = 12
    }

    override val binding by lazy { ActivitySearchBinding.inflate(layoutInflater) }

    private val resultAdapter by lazy { SearchDramaAdapter(this, showHotTag = false) { openDrama(it, "result") } }
    private val hotAdapter by lazy { SearchDramaAdapter(this, showHotTag = true) { openDrama(it, "hot") } }
    private var keyword = ""
    private var pageIndex = 1
    private var hasMore = false
    private var searchJob: Job? = null
    private var isExiting = false

    override fun initUI() {
        localEvent("search_page")
        AdUtils.preloadUnlock()
        binding.imageBack.setOnClickListener { onBackActioned() }
        binding.rvHot.adapter = hotAdapter
        binding.rvResult.adapter = resultAdapter
        binding.editSearch.doAfterTextChanged { text ->
            binding.imageClear.isVisible = !text.isNullOrEmpty()
            if (text.isNullOrBlank()) showIdle()
        }
        binding.editSearch.setOnEditorActionListener { _, actionId, event ->
            val isEnterDown = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || isEnterDown) {
                submit()
                true
            } else false
        }
        binding.textSearch.setOnClickListener { submit() }
        binding.imageClear.setOnClickListener {
            binding.editSearch.setText("")
            showKeyboard()
        }
        binding.imageClearHistory.setOnClickListener {
            SearchHistoryStore.clear()
            renderHistory()
        }
        binding.refreshResult.setRefreshFooter(BallPulseFooter(this).apply {
            setAnimatingColor(ContextCompat.getColor(this@SearchActivity, R.color.color_primary))
        })
        binding.refreshResult.setOnLoadMoreListener {
            if (hasMore) search(keyword, pageIndex + 1) else it.finishLoadMoreWithNoMoreData()
        }
        renderHistory()
        loadHot()
        showKeyboard()
    }

    private fun submit() {
        val input = binding.editSearch.text?.toString()?.trim().orEmpty()
        if (input.isEmpty()) return
        hideKeyboard()
        keyword = input
        SearchHistoryStore.add(input)
        renderHistory()
        localEvent("search_submit", hashMapOf("keyword" to input))
        SearchAdHelper.onSearchSubmitted(activity)
        binding.layoutIdle.isVisible = false
        binding.refreshResult.isVisible = false
        binding.emptyView.root.isVisible = false
        binding.progress.isVisible = true
        search(input, 1)
    }

    private fun search(key: String, page: Int) {
        searchJob?.cancel()
        searchJob = lifecycleScope.launch {
            val result = requestSearch(key, page)
            binding.progress.isVisible = false
            if (page == 1) {
                binding.refreshResult.resetNoMoreData()
                val list = result?.dataList.orEmpty()
                hasMore = result?.hasMore ?: false
                pageIndex = 1
                resultAdapter.submit(list)
                binding.rvResult.scrollToPosition(0)
                binding.refreshResult.isVisible = list.isNotEmpty()
                binding.emptyView.root.isVisible = list.isEmpty()
                binding.emptyView.textErrorMsg.setText(if (result == null) R.string.network_abnormality else R.string.search_no_result)
                localEvent("search_result", hashMapOf("keyword" to key, "count" to list.size))
            } else if (result == null) {
                binding.refreshResult.finishLoadMore(false)
            } else {
                hasMore = result.hasMore
                pageIndex = page
                resultAdapter.add(result.dataList.orEmpty())
                binding.refreshResult.finishLoadMore()
            }
        }
    }

    private suspend fun requestSearch(key: String, page: Int): PSSDK.FeedListLoadResult<ShortPlay>? =
        suspendCancellableCoroutine { continuation ->
            PSSDK.searchDrama(key, true, page, PAGE_SIZE, object : PSSDK.FeedListResultListener {
                override fun onFail(errorInfo: PSSDK.ErrorInfo?) {
                    logError("searchDrama fail-->${errorInfo?.code},${errorInfo?.msg}")
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onSuccess(result: PSSDK.FeedListLoadResult<ShortPlay>?) {
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }

    private fun showIdle() {
        searchJob?.cancel()
        binding.progress.isVisible = false
        binding.refreshResult.isVisible = false
        binding.emptyView.root.isVisible = false
        binding.layoutIdle.isVisible = true
    }

    private fun loadHot() {
        lifecycleScope.launch {
            val list = DramaRecommendPool.load().take(HOT_COUNT)
            binding.textHotTitle.isVisible = list.isNotEmpty()
            hotAdapter.submit(list)
        }
    }

    private fun renderHistory() {
        val history = SearchHistoryStore.get()
        binding.layoutHistoryTitle.isVisible = history.isNotEmpty()
        binding.chipHistory.isVisible = history.isNotEmpty()
        binding.chipHistory.removeAllViews()
        history.forEach { word ->
            binding.chipHistory.addView(AppCompatTextView(this).apply {
                text = word
                maxWidth = dp2Px(200)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.color_ca))
                setBackgroundResource(R.drawable.shape_white15_r20)
                setPadding(dp2Px(12), dp2Px(6), dp2Px(12), dp2Px(6))
                setOnClickListener {
                    binding.editSearch.setText(word)
                    binding.editSearch.setSelection(word.length)
                    submit()
                }
            })
        }
    }

    private fun openDrama(item: ShortPlay, from: String) {
        localEvent("search_drama_c", hashMapOf("name" to item.title, "id" to item.id, "from" to from))
        nextView<PangleDramaPlayActivity> { putExtra(GlobalConstants.EXTRA_KEY_SHORT_PLAY, item) }
    }

    private fun showKeyboard() {
        binding.editSearch.requestFocus()
        WindowCompat.getInsetsController(window, binding.editSearch).show(WindowInsetsCompat.Type.ime())
    }

    private fun hideKeyboard() {
        binding.editSearch.clearFocus()
        WindowCompat.getInsetsController(window, binding.editSearch).hide(WindowInsetsCompat.Type.ime())
    }

    override fun onBackActioned() {
        if (isExiting) return
        hideKeyboard()
        isExiting = SearchAdHelper.tryShowBackAd(activity) { finish() }
        if (!isExiting) finish()
    }

    private object SearchHistoryStore {
        private const val MAX_SIZE = 10
        private var searchHistoryJson by MMKVData("")

        fun get(): List<String> = runCatching {
            Gson().fromJson(searchHistoryJson, Array<String>::class.java)?.toList()
        }.getOrNull().orEmpty()

        fun add(word: String) {
            searchHistoryJson = Gson().toJson((listOf(word) + get().filter { it != word }).take(MAX_SIZE))
        }

        fun clear() {
            searchHistoryJson = ""
        }
    }

    private class SearchDramaViewHolder(val binding: ItemDramaInfoBinding) : RecyclerView.ViewHolder(binding.root)

    private class SearchDramaAdapter(
        private val context: Context,
        private val showHotTag: Boolean,
        private val onItemClicked: (ShortPlay) -> Unit,
    ) : RecyclerView.Adapter<SearchDramaViewHolder>() {

        private val data = mutableListOf<ShortPlay>()

        @SuppressLint("NotifyDataSetChanged")
        fun submit(list: List<ShortPlay>) {
            data.clear()
            data.addAll(list)
            notifyDataSetChanged()
        }

        fun add(list: List<ShortPlay>) {
            val start = data.size
            data.addAll(list)
            notifyItemRangeInserted(start, list.size)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            SearchDramaViewHolder(ItemDramaInfoBinding.inflate(LayoutInflater.from(context), parent, false))

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: SearchDramaViewHolder, position: Int) {
            val item = data[position]
            holder.binding.apply {
                Glide.with(context).load(item.coverImage)
                    .placeholder(R.drawable.bg_drama_cover_placeholder)
                    .error(R.drawable.bg_drama_cover_placeholder)
                    .transform(CenterCrop(), RoundedCorners(context.dp2Px(10))).into(imageCover)
                textEps.text = "Eps.${item.total}"
                textName.text = item.title ?: ""
                textTag.isVisible = showHotTag
            }
            holder.itemView.setOnClickListener { onItemClicked(item) }
        }

        override fun getItemCount(): Int = data.size
    }
}
