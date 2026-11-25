package com.sphere.shortvideos.view

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.CompositePageTransformer
import androidx.viewpager2.widget.MarginPageTransformer
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bytedance.sdk.shortplay.api.ShortPlay
import com.sphere.shortvideos.R
import com.sphere.shortvideos.databinding.ItemHomeBannerCardBinding
import com.sphere.shortvideos.dp2Px
import kotlin.math.abs
import kotlin.math.min

/**
 * 首页卡片式轮播 Banner：居中卡片 + 两侧露出缩小的相邻卡片，自动无限轮播
 */
class CardBannerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {

    companion object {
        private const val AUTO_PLAY_INTERVAL_MS = 3500L
        private const val LOOP_MULTIPLIER = 1000
        private const val SIDE_SCALE = 0.88f
        private const val SIDE_ALPHA = 0.6f
    }

    var onItemClick: ((item: ShortPlay, position: Int) -> Unit)? = null

    data class Card(
        val title: String?,
        val cover: String?,
        val episodeCount: Int?,
        val category: String?,
        val completed: Boolean? = null,
        val onClick: (Int) -> Unit,
    )

    private val items = mutableListOf<Card>()
    private val viewPager = ViewPager2(context)
    private val indicator = LinearLayout(context)
    private val bannerAdapter = BannerAdapter()
    private var autoPlayRequested = false

    private val autoPlayRunnable = object : Runnable {
        override fun run() {
            if (items.size > 1) viewPager.currentItem = viewPager.currentItem + 1
            postDelayed(this, AUTO_PLAY_INTERVAL_MS)
        }
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        val sidePadding = context.dp2Px(34)
        viewPager.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, context.dp2Px(132))
        viewPager.setPadding(sidePadding, 0, sidePadding, 0)
        viewPager.clipToPadding = false
        viewPager.clipChildren = false
        viewPager.offscreenPageLimit = 1
        (viewPager.getChildAt(0) as? RecyclerView)?.apply {
            clipToPadding = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        viewPager.adapter = bannerAdapter
        viewPager.setPageTransformer(CompositePageTransformer().apply {
            addTransformer(MarginPageTransformer(context.dp2Px(10)))
            addTransformer { page, position ->
                val offset = min(1f, abs(position))
                page.scaleY = 1f - (1f - SIDE_SCALE) * offset
                page.alpha = 1f - (1f - SIDE_ALPHA) * offset
            }
        })
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (items.isNotEmpty()) updateIndicator(position % items.size)
            }

            override fun onPageScrollStateChanged(state: Int) {
                when (state) {
                    ViewPager2.SCROLL_STATE_DRAGGING -> removeCallbacks(autoPlayRunnable)
                    ViewPager2.SCROLL_STATE_IDLE -> scheduleAutoPlay()
                }
            }
        })
        addView(viewPager)

        indicator.gravity = Gravity.CENTER
        indicator.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp2Px(8)
        }
        addView(indicator)
    }

    fun submit(list: List<ShortPlay>) {
        submitCards(list.map { item ->
            Card(item.title, item.coverImage, item.total, item.categories?.firstOrNull()?.name,
                item.progressState == ShortPlay.PROGRESS_STATE_END) { position ->
                onItemClick?.invoke(item, position)
            }
        })
    }

    @SuppressLint("NotifyDataSetChanged")
    fun submitCards(list: List<Card>) {
        items.clear()
        items.addAll(list)
        bannerAdapter.notifyDataSetChanged()
        buildIndicator()
        if (items.isEmpty()) return
        val middle = bannerAdapter.itemCount / 2
        viewPager.setCurrentItem(middle - middle % items.size, false)
        updateIndicator(0)
        scheduleAutoPlay()
    }

    fun startAutoPlay() {
        autoPlayRequested = true
        scheduleAutoPlay()
    }

    fun stopAutoPlay() {
        autoPlayRequested = false
        removeCallbacks(autoPlayRunnable)
    }

    private fun scheduleAutoPlay() {
        removeCallbacks(autoPlayRunnable)
        if (autoPlayRequested && items.size > 1 && isAttachedToWindow) {
            postDelayed(autoPlayRunnable, AUTO_PLAY_INTERVAL_MS)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleAutoPlay()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(autoPlayRunnable)
        super.onDetachedFromWindow()
    }

    private fun buildIndicator() {
        indicator.removeAllViews()
        indicator.visibility = if (items.size > 1) View.VISIBLE else View.GONE
        repeat(items.size) {
            indicator.addView(View(context).apply {
                layoutParams = LayoutParams(context.dp2Px(4), context.dp2Px(4)).apply {
                    marginStart = context.dp2Px(2)
                    marginEnd = context.dp2Px(2)
                }
            })
        }
    }

    private fun updateIndicator(selected: Int) {
        for (i in 0 until indicator.childCount) {
            val dot = indicator.getChildAt(i)
            val isSelected = i == selected
            dot.layoutParams = dot.layoutParams.apply {
                width = context.dp2Px(if (isSelected) 14 else 4)
            }
            dot.background = ContextCompat.getDrawable(
                context,
                if (isSelected) R.drawable.shape_banner_dot_selected else R.drawable.shape_banner_dot_normal
            )
        }
    }

    private class BannerViewHolder(val binding: ItemHomeBannerCardBinding) : RecyclerView.ViewHolder(binding.root)

    private inner class BannerAdapter : RecyclerView.Adapter<BannerViewHolder>() {

        override fun getItemCount(): Int = when {
            items.size > 1 -> items.size * LOOP_MULTIPLIER
            else -> items.size
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): BannerViewHolder {
            val binding = ItemHomeBannerCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return BannerViewHolder(binding)
        }

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: BannerViewHolder, position: Int) {
            val realPosition = position % items.size
            val item = items[realPosition]
            val context = holder.itemView.context
            holder.binding.apply {
                Glide.with(imageBg).load(item.cover).centerCrop().into(imageBg)
                Glide.with(imageCover).load(item.cover)
                    .placeholder(R.drawable.bg_drama_cover_placeholder)
                    .error(R.drawable.bg_drama_cover_placeholder)
                    .transform(CenterCrop(), RoundedCorners(context.dp2Px(8))).into(imageCover)
                textTitle.text = item.title ?: ""
                val state = item.completed?.let {
                    context.getString(if (it) R.string.completed else R.string.drama_ongoing)
                }
                textMeta.text = listOfNotNull(item.episodeCount?.let { "Eps.$it" }, state).joinToString(" · ")
                textMeta.visibility = if (textMeta.text.isEmpty()) View.GONE else View.VISIBLE
                val category = item.category
                textCategory.text = category ?: ""
                textCategory.visibility = if (category.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            holder.itemView.setOnClickListener { item.onClick(realPosition) }
        }
    }
}
