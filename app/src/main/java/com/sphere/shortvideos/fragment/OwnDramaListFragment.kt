package com.sphere.shortvideos.fragment

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.scwang.smart.refresh.footer.BallPulseFooter
import com.scwang.smart.refresh.header.MaterialHeader
import com.sphere.shortvideos.R
import com.sphere.shortvideos.activity.OwnDramaPlayActivity
import com.sphere.shortvideos.baseui.GenericFragment
import com.sphere.shortvideos.data.own.OwnCatalog
import com.sphere.shortvideos.data.own.OwnCollectCountHelper
import com.sphere.shortvideos.data.own.OwnDramaCard
import com.sphere.shortvideos.data.own.OwnTag
import com.sphere.shortvideos.databinding.FragmentHomeDramaListBinding
import com.sphere.shortvideos.databinding.ItemDramaInfoBinding
import com.sphere.shortvideos.dp2Px
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.vm.OwnCatalogViewModel

class OwnDramaListFragment : GenericFragment<FragmentHomeDramaListBinding>() {
    private val taggedModel by viewModels<OwnCatalogViewModel>()
    private val allModel by activityViewModels<OwnCatalogViewModel>()
    private val tag by lazy {
        arguments?.getString("code")?.let { code ->
            OwnTag(requireArguments().getString("dimension").orEmpty(), code, "")
        }
    }
    private val model: OwnCatalogViewModel
        get() = if (tag == null) allModel else taggedModel

    override fun bindView(inflater: LayoutInflater, container: ViewGroup?) =
        FragmentHomeDramaListBinding.inflate(inflater, container, false)

    override fun initUI() {
        val adapter = GridAdapter { card ->
            localEvent("list_drama_c", hashMapOf("name" to card.title, "id" to card.id))
            OwnDramaPlayActivity.open(
                requireContext(),
                card.lookup,
                total = card.episodeCount,
                cover = card.cover,
            )
        }
        binding.recyclerView.adapter = adapter
        binding.refreshLayout.setRefreshHeader(MaterialHeader(requireContext()))
        binding.refreshLayout.setRefreshFooter(BallPulseFooter(requireContext()))
        binding.refreshLayout.setOnRefreshListener {
            (parentFragment as? HomeFragment)?.loadOwnHeader(refresh = true)
            if (!load(refresh = true)) binding.refreshLayout.finishRefresh(true)
        }
        binding.refreshLayout.setOnLoadMoreListener { load(refresh = false) }
        binding.emptyView.root.setOnClickListener { binding.refreshLayout.autoRefresh() }
        model.state.observe(viewLifecycleOwner) { state ->
            adapter.submitList(state.cards)
            binding.emptyView.root.isVisible = state.loaded && !state.loading && state.cards.isEmpty()
            binding.emptyView.textErrorMsg.setText(if (state.failed) R.string.network_abnormality else R.string.no_data)
            if (!state.loading) {
                binding.refreshLayout.finishRefresh(!state.failed)
                binding.refreshLayout.finishLoadMore(!state.failed)
                binding.refreshLayout.setNoMoreData(!state.hasMore)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val state = model.state.value
        if (state?.loaded != true || state.failed) binding.refreshLayout.autoRefresh()
    }

    private fun load(refresh: Boolean) = model.load(
        refresh = refresh,
        minRefreshIntervalMs = if (refresh) OwnCatalogViewModel.HOME_REFRESH_INTERVAL_MS else 0L,
    ) { OwnCatalog.browse(tag, it) }

    companion object {
        private const val NEW_BADGE_WINDOW_MS = 14L * 24 * 60 * 60 * 1000L
        private const val HOT_COLLECT_THRESHOLD = 650_000L

        fun newInstance(tag: OwnTag?) = OwnDramaListFragment().apply {
            arguments = bundleOf("dimension" to tag?.dimension, "code" to tag?.code)
        }
    }

    private class GridAdapter(private val open: (OwnDramaCard) -> Unit) :
        ListAdapter<OwnDramaCard, GridAdapter.Holder>(object : DiffUtil.ItemCallback<OwnDramaCard>() {
            override fun areItemsTheSame(old: OwnDramaCard, new: OwnDramaCard) = old.lookup == new.lookup
            override fun areContentsTheSame(old: OwnDramaCard, new: OwnDramaCard) = old == new
        }) {
        class Holder(val binding: ItemDramaInfoBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemDramaInfoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val card = getItem(position)
            with(holder.binding) {
                Glide.with(imageCover).load(card.cover)
                    .placeholder(R.drawable.bg_drama_cover_placeholder)
                    .error(R.drawable.bg_drama_cover_placeholder)
                    .transform(CenterCrop(), RoundedCorners(root.context.dp2Px(10))).into(imageCover)
                textName.text = card.title
                val isServerHot = card.flags.any { it.equals("HOT", ignoreCase = true) }
                val isServerNew = card.flags.any { it.equals("NEW", ignoreCase = true) }
                val isRecentlyCreated = card.createdAtMillis?.let { created ->
                    val age = System.currentTimeMillis() - created
                    age in 0L..NEW_BADGE_WINDOW_MS
                } == true
                val isHighCollectHot = OwnCollectCountHelper.resolveBaseCount(card.id) >= HOT_COLLECT_THRESHOLD
                when {
                    isServerHot -> {
                        textTag.setText(R.string.category_hot)
                        textTag.backgroundTintList = null
                        textTag.isVisible = true
                    }
                    isServerNew || isRecentlyCreated -> {
                        textTag.setText(R.string.category_new)
                        textTag.backgroundTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(root.context, R.color.color_primary)
                        )
                        textTag.isVisible = true
                    }
                    isHighCollectHot -> {
                        textTag.setText(R.string.category_hot)
                        textTag.backgroundTintList = null
                        textTag.isVisible = true
                    }
                    else -> {
                        textTag.isVisible = false
                    }
                }
                textEps.isVisible = card.episodeCount != null
                textEps.text = root.context.getString(R.string.own_episode_total, card.episodeCount ?: 0)
                root.setOnClickListener { open(card) }
            }
        }
    }
}
