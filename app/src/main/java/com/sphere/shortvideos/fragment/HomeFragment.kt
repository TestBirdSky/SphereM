package com.sphere.shortvideos.fragment

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.bytedance.sdk.shortplay.api.PSSDK
import com.bytedance.sdk.shortplay.api.ShortPlay.ShortPlayCategory
import com.google.android.material.tabs.TabLayoutMediator
import com.sphere.shortvideos.GlobalConstants
import com.sphere.shortvideos.R
import com.sphere.shortvideos.activity.MainActivity
import com.sphere.shortvideos.activity.OwnDramaPlayActivity
import com.sphere.shortvideos.activity.PangleDramaPlayActivity
import com.sphere.shortvideos.activity.SearchActivity
import com.sphere.shortvideos.baseui.GenericFragment
import com.sphere.shortvideos.data.DramaContentSource
import com.sphere.shortvideos.data.own.OwnDramaCard
import com.sphere.shortvideos.data.own.OwnTag
import com.sphere.shortvideos.logError
import com.sphere.shortvideos.view.initView
import com.sphere.shortvideos.view.refreshViewTagMoney
import com.sphere.shortvideos.databinding.FragmentHomeBinding
import com.sphere.shortvideos.helper.DramaRecommendPool
import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.nextView
import com.sphere.shortvideos.vm.MainViewModel
import com.sphere.shortvideos.vm.OwnHomeViewModel
import com.sphere.shortvideos.view.CardBannerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.getValue

class HomeFragment : GenericFragment<FragmentHomeBinding>() {

    private lateinit var viewPagerAdapter: FragmentStateAdapter
    private val viewModel by activityViewModels<MainViewModel>()
    private val ownHome by activityViewModels<OwnHomeViewModel>()
    private val useOwn by lazy { arguments?.getString(SOURCE) == DramaContentSource.OWN.name }
    private var ownTags = emptyList<OwnTag>()
    private var mediator: TabLayoutMediator? = null

    companion object {
        private const val SOURCE = "content_source"
        private const val BANNER_COUNT = 8

        fun newInstance(source: DramaContentSource) = HomeFragment().apply {
            arguments = bundleOf(SOURCE to source.name)
        }
    }

    private val categories by lazy {
        mutableListOf<ShortPlayCategory>().apply {
            add(ShortPlayCategory(-2, getString(R.string.category_hot)))
            add(ShortPlayCategory(-1, getString(R.string.category_new)))
        }
    }
    private var isInitCategory: Boolean = false
    private var bannerJob: Job? = null

    override fun bindView(inflater: LayoutInflater, container: ViewGroup?) =
        run { FragmentHomeBinding.inflate(inflater, container, false) }

    override fun initUI() {
        if (useOwn) ownTags = ownHome.tags.value.orEmpty()
        viewPagerAdapter = object : FragmentStateAdapter(childFragmentManager, viewLifecycleOwner.lifecycle) {
            override fun createFragment(position: Int): Fragment =
                if (useOwn) OwnDramaListFragment.newInstance(ownTags.getOrNull(position - 1))
                else HomeDramaListFragment.newInstance(categories[position].id)

            override fun getItemCount(): Int = if (useOwn) ownTags.size + 1 else categories.size
        }
        if (!useOwn) binding.viewPager.offscreenPageLimit = categories.size
        binding.viewPager.adapter = viewPagerAdapter
        mediator = TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            tab.text = if (useOwn) ownTags.getOrNull(position - 1)?.title ?: getString(R.string.own_category_all)
            else categories.getOrNull(position)?.name.orEmpty()
        }.also { it.attach() }
        registerLiveData() //        loadData()
        initFloatingHeader()
        binding.btnSearch.isVisible = !useOwn
        if (useOwn) {
            observeOwnHome()
            return
        }
        binding.btnSearch.setOnClickListener {
            localEvent("home_search_c")
            requireContext().nextView<SearchActivity>()
        }
        binding.bannerView.onItemClick = { item, position ->
            localEvent("home_banner_click", hashMapOf("name" to item.title, "id" to item.id, "position" to position))
            requireContext().nextView<PangleDramaPlayActivity> {
                putExtra(GlobalConstants.EXTRA_KEY_SHORT_PLAY, item)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (useOwn) {
            ownHome.banner.value?.let(::showOwnBanner)
            loadOwnHeader()
        } else {
            loadData()
            loadBanner()
        }
        binding.bannerView.startAutoPlay()
        localEvent("list_page")
    }

    override fun onPause() {
        super.onPause()
        binding.bannerView.stopAutoPlay()
    }

    override fun onDestroyView() {
        mediator?.detach()
        mediator = null
        binding.viewPager.adapter = null
        super.onDestroyView()
    }

    internal fun loadOwnHeader(refresh: Boolean = false) = ownHome.load(refresh)

    private fun observeOwnHome() {
        ownHome.tags.observe(viewLifecycleOwner) { tags ->
            if (ownTags.isEmpty() && tags.isNotEmpty()) {
                ownTags = tags
                viewPagerAdapter.notifyItemRangeInserted(1, tags.size)
            }
        }
        ownHome.banner.observe(viewLifecycleOwner) { cards ->
            if (isResume) showOwnBanner(cards)
        }
    }

    private fun showOwnBanner(cards: List<OwnDramaCard>) {
        val selection = cards.shuffled().take(BANNER_COUNT)
        logError("OWN H_BANNER display ids=${selection.joinToString(",") { it.id }}")
        binding.bannerView.isVisible = selection.isNotEmpty()
        binding.bannerView.submitCards(selection.map { card ->
            CardBannerView.Card(card.title, card.cover, card.episodeCount, card.category) { position ->
                localEvent("home_banner_click", hashMapOf("name" to card.title, "id" to card.id, "position" to position))
                OwnDramaPlayActivity.open(
                    requireContext(),
                    card.lookup,
                    total = card.episodeCount,
                    cover = card.cover,
                )
            }
        })
        if (selection.isNotEmpty()) {
            localEvent("home_banner_show")
        }
    }

    private fun initFloatingHeader() {
        binding.layoutHeader.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val headerHeight = bottom - top
            if (binding.layoutCollapse.minimumHeight == headerHeight) return@addOnLayoutChangeListener
            binding.layoutCollapse.post {
                binding.layoutCollapse.setPadding(0, headerHeight, 0, 0)
                binding.layoutCollapse.minimumHeight = headerHeight
            }
        }
        binding.appBar.addOnOffsetChangedListener { _, verticalOffset ->
            val range = binding.layoutCollapse.height - binding.layoutCollapse.minimumHeight
            val fraction = if (range > 0) (-verticalOffset / range.toFloat()).coerceIn(0f, 1f) else 0f
            binding.bannerView.alpha = 1f - fraction
        }
    }

    private fun loadBanner() {
        if (bannerJob?.isActive == true) return
        bannerJob = viewLifecycleOwner.lifecycleScope.launch {
            val list = DramaRecommendPool.pickBanner()
            if (!isResume || list.isEmpty()) return@launch
            binding.bannerView.isVisible = true
            binding.bannerView.submit(list)
            localEvent("home_banner_show")
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun loadData() {
        viewLifecycleOwner.lifecycleScope.launch {
            if (isInitCategory) return@launch
            val result = requestCategoryList()
            if (!result.isNullOrEmpty() && !isInitCategory) {
                isInitCategory = true
                val data = result.filter { it.count > 0 && it.name.isNullOrBlank().not() }
                categories.addAll(data)
                binding.viewPager.offscreenPageLimit = categories.size
                viewPagerAdapter.notifyItemRangeInserted(2, data.size)
            }
        }
    }

    private suspend fun requestCategoryList(): List<ShortPlayCategory>? = suspendCancellableCoroutine { continuation ->
        PSSDK.requestCategoryList(PSSDK.getContentLanguages()?.getOrNull(0) ?: "en",
            object : PSSDK.CategoryListResultListener {
                override fun onFail(e: PSSDK.ErrorInfo?) = continuation.resume(null)
                override fun onSuccess(result: PSSDK.FeedListLoadResult<ShortPlayCategory>?) {
                    continuation.resume(result?.dataList ?: listOf())
                }
            })
    }

    private fun registerLiveData() {
        activity?.let {
            binding.layoutMoney.initView(it as MainActivity,"list")
        }
        HelperRewardShow.curGetMoneyAnimLiveData.observe(viewLifecycleOwner) { moneyText ->
            binding.layoutMoney.tvCurMoney.text = moneyText
        }
        HelperRewardShow.curMoneyNeedAnimLiveData.observe(viewLifecycleOwner) { needText ->
            binding.layoutMoney.refreshViewTagMoney(needText)
        }
        HelperRewardShow.observeFlyMoney(
            owner = viewLifecycleOwner,
            startViewProvider = { null },
            targetViewProvider = { binding.layoutMoney.ivPack },
            capsuleViewProvider = { binding.layoutMoney.layout },
            balanceTextViewProvider = { binding.layoutMoney.tvCurMoney },
        )
    }

}
