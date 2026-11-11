package com.sphere.shortvideos.dialogs

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.CompositePageTransformer
import androidx.viewpager2.widget.MarginPageTransformer
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.bytedance.sdk.shortplay.api.ShortPlay
import com.sphere.shortvideos.R
import com.sphere.shortvideos.databinding.DialogBackRecommendBinding
import com.sphere.shortvideos.databinding.ItemBackRecommendCardBinding
import com.sphere.shortvideos.dp2Px
import com.sphere.shortvideos.helper.localEvent
import kotlin.math.abs
import kotlin.math.min

/**
 * 详情页返回时的推荐弹窗；结果通过 FragmentResult 回传：带 [RESULT_SHORT_PLAY] 表示去看推荐剧，否则直接退出
 */
class BackRecommendDialogFragment : DialogFragment() {

    companion object {
        const val TAG = "BackRecommendDialog"
        const val REQUEST_KEY = "back_recommend_result"
        const val RESULT_SHORT_PLAY = "result_short_play"
        private const val ARG_LIST = "arg_list"
        private const val LOOP_MULTIPLIER = 1000
        private const val CARD_WIDTH_DP = 150
        private const val SIDE_SCALE = 0.82f
        private const val SIDE_ALPHA = 0.5f

        fun newInstance(list: List<ShortPlay>) = BackRecommendDialogFragment().apply {
            arguments = bundleOf(ARG_LIST to ArrayList(list))
        }
    }

    private var _binding: DialogBackRecommendBinding? = null
    private val binding get() = _binding!!
    private val items: List<ShortPlay> by lazy {
        BundleCompat.getParcelableArrayList(requireArguments(), ARG_LIST, ShortPlay::class.java).orEmpty()
    }
    private var selectedPosition = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.TransparentMaterialDialog)
        isCancelable = false
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogBackRecommendBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (items.isEmpty()) {
            exit()
            return
        }
        localEvent("backpop_show", hashMapOf("count" to items.size))
        initPager()
        binding.ivClose.setOnClickListener { exit() }
        binding.btnExit.setOnClickListener { exit() }
        binding.btnPlay.setOnClickListener {
            val item = items.getOrNull(selectedPosition) ?: return@setOnClickListener
            localEvent("backpop_play", hashMapOf("name" to item.title, "id" to item.id))
            setFragmentResult(REQUEST_KEY, bundleOf(RESULT_SHORT_PLAY to item))
            dismissAllowingStateLoss()
        }
    }

    private fun initPager() {
        val context = requireContext()
        val sidePadding = ((resources.displayMetrics.widthPixels - context.dp2Px(CARD_WIDTH_DP)) / 2).coerceAtLeast(0)
        binding.vpRecommend.apply {
            setPadding(sidePadding, 0, sidePadding, 0)
            offscreenPageLimit = 2
            (getChildAt(0) as? RecyclerView)?.apply {
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            adapter = RecommendAdapter()
            setPageTransformer(CompositePageTransformer().apply {
                addTransformer(MarginPageTransformer(context.dp2Px(12)))
                addTransformer { page, position ->
                    val offset = min(1f, abs(position))
                    val scale = 1f - (1f - SIDE_SCALE) * offset
                    page.scaleX = scale
                    page.scaleY = scale
                    page.alpha = 1f - (1f - SIDE_ALPHA) * offset
                }
            })
            if (items.size > 1) {
                val middle = items.size * LOOP_MULTIPLIER / 2
                setCurrentItem(middle - middle % items.size, false)
            }
            showInfo(0)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    val realPosition = position % items.size
                    if (realPosition == selectedPosition) return
                    localEvent("backpop_cutover")
                    showInfo(realPosition)
                }
            })
        }
    }

    @SuppressLint("SetTextI18n")
    private fun showInfo(position: Int) {
        val item = items.getOrNull(position) ?: return
        selectedPosition = position
        val state = getString(
            if (item.progressState == ShortPlay.PROGRESS_STATE_END) R.string.completed else R.string.drama_ongoing
        )
        val category = item.categories?.firstOrNull()?.name
        binding.tvName.text = item.title ?: ""
        binding.tvMeta.text = listOfNotNull(state, category?.takeIf { it.isNotBlank() }, "Eps.${item.total}")
            .joinToString(" · ")
        binding.tvDesc.text = item.desc ?: ""
    }

    private fun exit() {
        localEvent("backpop_exit")
        setFragmentResult(REQUEST_KEY, Bundle())
        dismissAllowingStateLoss()
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.attributes = window.attributes.apply { gravity = Gravity.BOTTOM }
        }
        dialog?.setCanceledOnTouchOutside(false)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class RecommendViewHolder(val binding: ItemBackRecommendCardBinding) : RecyclerView.ViewHolder(binding.root)

    private inner class RecommendAdapter : RecyclerView.Adapter<RecommendViewHolder>() {

        override fun getItemCount(): Int = if (items.size > 1) items.size * LOOP_MULTIPLIER else items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = RecommendViewHolder(
            ItemBackRecommendCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: RecommendViewHolder, position: Int) {
            val realPosition = position % items.size
            val item = items[realPosition]
            Glide.with(holder.binding.imageCover).load(item.coverImage)
                .placeholder(R.drawable.bg_drama_cover_placeholder)
                .error(R.drawable.bg_drama_cover_placeholder)
                .centerCrop().into(holder.binding.imageCover)
            holder.binding.textEps.text = "Eps.${item.total}"
            holder.itemView.setOnClickListener {
                if (realPosition == selectedPosition) binding.btnPlay.performClick()
                else binding.vpRecommend.setCurrentItem(holder.bindingAdapterPosition, true)
            }
        }
    }
}
