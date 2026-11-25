package com.sphere.shortvideos.dialogs

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Parcelable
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
import com.sphere.shortvideos.R
import com.sphere.shortvideos.data.own.EditionLookup
import com.sphere.shortvideos.databinding.DialogBackRecommendBinding
import com.sphere.shortvideos.databinding.ItemBackRecommendCardBinding
import com.sphere.shortvideos.dp2Px
import com.sphere.shortvideos.helper.localEvent
import kotlinx.parcelize.Parcelize
import kotlin.math.abs
import kotlin.math.min

@Parcelize
data class OwnBackRecommendation(
    val id: String,
    val byEdition: Boolean,
    val title: String,
    val cover: String?,
    val episodeCount: Int?,
    val category: String?,
    val description: String?,
) : Parcelable {
    val lookup: EditionLookup
        get() = if (byEdition) EditionLookup.ById(id) else EditionLookup.ByDrama(id, "en")
}

class OwnBackRecommendDialogFragment : DialogFragment() {

    companion object {
        const val TAG = "OwnBackRecommendDialog"
        const val REQUEST_KEY = "own_back_recommend_result"
        const val RESULT_RECOMMENDATION = "own_back_recommendation"
        private const val ARG_ITEMS = "items"
        private const val LOOP_MULTIPLIER = 1000
        private const val CARD_WIDTH_DP = 150
        private const val SIDE_SCALE = 0.82f
        private const val SIDE_ALPHA = 0.5f

        fun newInstance(items: List<OwnBackRecommendation>) = OwnBackRecommendDialogFragment().apply {
            arguments = bundleOf(ARG_ITEMS to ArrayList(items))
        }
    }

    private var _binding: DialogBackRecommendBinding? = null
    private val binding get() = _binding!!
    private val items: List<OwnBackRecommendation> by lazy {
        BundleCompat.getParcelableArrayList(
            requireArguments(),
            ARG_ITEMS,
            OwnBackRecommendation::class.java,
        ).orEmpty()
    }
    private var selectedPosition = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.TransparentMaterialDialog)
        isCancelable = false
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = DialogBackRecommendBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (items.isEmpty()) {
            exit()
            return
        }
        localEvent("own_backpop_show", hashMapOf("count" to items.size))
        initPager()
        binding.ivClose.setOnClickListener { exit() }
        binding.btnExit.setOnClickListener { exit() }
        binding.btnPlay.setOnClickListener {
            val item = items.getOrNull(selectedPosition) ?: return@setOnClickListener
            localEvent("own_backpop_play", hashMapOf("name" to item.title, "id" to item.id))
            setFragmentResult(
                REQUEST_KEY,
                bundleOf(RESULT_RECOMMENDATION to item),
            )
            dismissAllowingStateLoss()
        }
    }

    private fun initPager() {
        val context = requireContext()
        val sidePadding = ((resources.displayMetrics.widthPixels - context.dp2Px(CARD_WIDTH_DP)) / 2)
            .coerceAtLeast(0)
        binding.vpRecommend.apply {
            setPadding(sidePadding, 0, sidePadding, 0)
            offscreenPageLimit = 2
            (getChildAt(0) as? RecyclerView)?.apply {
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            adapter = RecommendationAdapter()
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
                    localEvent("own_backpop_cutover")
                    showInfo(realPosition)
                }
            })
        }
    }

    @SuppressLint("SetTextI18n")
    private fun showInfo(position: Int) {
        val item = items.getOrNull(position) ?: return
        selectedPosition = position
        binding.tvName.text = item.title
        binding.tvMeta.text = listOfNotNull(
            item.category?.takeIf { it.isNotBlank() },
            item.episodeCount?.takeIf { it > 0 }?.let { "Eps.$it" },
        ).joinToString(" · ")
        binding.tvDesc.text = item.description.orEmpty()
    }

    private fun exit() {
        localEvent("own_backpop_exit")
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

    private class RecommendationViewHolder(
        val binding: ItemBackRecommendCardBinding,
    ) : RecyclerView.ViewHolder(binding.root)

    private inner class RecommendationAdapter : RecyclerView.Adapter<RecommendationViewHolder>() {
        override fun getItemCount(): Int = if (items.size > 1) items.size * LOOP_MULTIPLIER else items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = RecommendationViewHolder(
            ItemBackRecommendCardBinding.inflate(LayoutInflater.from(parent.context), parent, false),
        )

        override fun onBindViewHolder(holder: RecommendationViewHolder, position: Int) {
            val realPosition = position % items.size
            val item = items[realPosition]
            Glide.with(holder.binding.imageCover)
                .load(item.cover)
                .placeholder(R.drawable.bg_drama_cover_placeholder)
                .error(R.drawable.bg_drama_cover_placeholder)
                .centerCrop()
                .into(holder.binding.imageCover)
            holder.binding.textEps.text = item.episodeCount?.let { "Eps.$it" }.orEmpty()
            holder.itemView.setOnClickListener {
                if (realPosition == selectedPosition) {
                    binding.btnPlay.performClick()
                } else {
                    binding.vpRecommend.setCurrentItem(holder.bindingAdapterPosition, true)
                }
            }
        }
    }
}
