package com.sphere.shortvideos.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.os.BundleCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bytedance.sdk.shortplay.api.ShortPlay
import com.sphere.shortvideos.GlobalConstants
import com.sphere.shortvideos.R
import com.sphere.shortvideos.activity.OwnDramaPlayActivity
import com.sphere.shortvideos.activity.PangleDramaPlayActivity
import com.sphere.shortvideos.data.own.OwnLibrary
import com.sphere.shortvideos.data.own.OwnSavedDrama
import com.sphere.shortvideos.database.DramaHistoryEntity
import com.sphere.shortvideos.databinding.DialogContinueWatchBinding
import com.sphere.shortvideos.dp2Px
import com.sphere.shortvideos.fromJson
import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.nextView
import com.sphere.shortvideos.view.AnimViewHelper

/**
 * 继续播放底部轻量浮条（支持自有剧与 Pangle，基于播放详情页写入的 drama_history_table）：
 * - 默认以 MainActivity 底部内嵌浮条展示（[bindBottomBar]），不抢焦点、不遮挡屏幕、不暂停当前视频播放；
 * - 若以 DialogFragment 形式展示，也固定底部且设置 NOT_FOCUSABLE / NOT_TOUCH_MODAL / 无暗遮罩，同样不干扰播放。
 */
class ContinueWatchDialogFragment : DialogFragment() {

    private var _binding: DialogContinueWatchBinding? = null
    private val binding get() = _binding!!

    private val history: DramaHistoryEntity? by lazy {
        arguments?.let { BundleCompat.getParcelable(it, ARG_HISTORY, DramaHistoryEntity::class.java) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.TransparentMaterialDialog)
        isCancelable = true
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = DialogContinueWatchBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val item = history ?: run {
            dismissAllowingStateLoss()
            return
        }
        val bound = bindBottomBar(requireContext(), binding, item) {
            dismissAllowingStateLoss()
        }
        if (!bound) {
            dismissAllowingStateLoss()
        }
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.let { window ->
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.addFlags(
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            )
            window.attributes = window.attributes.apply {
                gravity = Gravity.BOTTOM
                y = requireContext().dp2Px(62)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "continue_watch_dialog"
        const val AUTO_HIDE_DELAY_MS = 8_000L
        private const val ARG_HISTORY = "arg_history"

        @Volatile
        private var hasShownInSession = false

        fun shouldShowInSession(): Boolean = !hasShownInSession

        fun markShownInSession() {
            hasShownInSession = true
        }

        /** 判断这条历史记录是否值得弹出「继续观看」（排除已经看完大结局的记录） */
        fun isEligibleHistory(item: DramaHistoryEntity): Boolean {
            if (item.dramaId.isBlank() || item.dataJson.isBlank()) return false
            val total = if (item.isPangle) {
                runCatching { item.dataJson.fromJson<ShortPlay>()?.total ?: 0 }.getOrDefault(0)
            } else {
                OwnSavedDrama.read(item.dataJson)?.total ?: 0
            }
            val finishedLastEp = total > 0 && item.currentIndex >= total &&
                item.maxProgress > 0 && item.currentProgress >= item.maxProgress * 0.95f
            return !finishedLastEp
        }

        /**
         * 绑定底部「继续观看」轻量浮条内容与点击事件；返回 false 表示历史数据不完整无需展示。
         */
        @SuppressLint("SetTextI18n")
        fun bindBottomBar(
            context: Context,
            binding: DialogContinueWatchBinding,
            item: DramaHistoryEntity,
            onDismiss: () -> Unit,
        ): Boolean {
            val percent = ((item.currentProgress * 100L) / item.maxProgress.coerceAtLeast(1)).toInt().coerceIn(0, 100)
            binding.progressWatch.progress = percent

            val openAction: View.OnClickListener
            if (item.isPangle) {
                val sp = runCatching { item.dataJson.fromJson<ShortPlay>() }.getOrNull() ?: return false
                Glide.with(binding.ivCover)
                    .load(sp.coverImage)
                    .placeholder(R.drawable.bg_drama_cover_placeholder)
                    .error(R.drawable.bg_drama_cover_placeholder)
                    .transform(CenterCrop(), RoundedCorners(context.dp2Px(8)))
                    .into(binding.ivCover)
                binding.tvTitle.text = sp.title.orEmpty()
                binding.tvEpisode.text = "Ep.${item.currentIndex} / Eps.${sp.total} · $percent%"
                openAction = View.OnClickListener {
                    localEvent("continue_watch_c", hashMapOf("drama_id" to item.dramaId, "source" to "pangle"))
                    onDismiss()
                    context.nextView<PangleDramaPlayActivity> {
                        putExtra(GlobalConstants.EXTRA_KEY_SHORT_PLAY, sp)
                        putExtra(GlobalConstants.EXTRA_KEY_DRAMA_HISTORY, item)
                    }
                }
            } else {
                val saved = OwnSavedDrama.read(item.dataJson) ?: return false
                Glide.with(binding.ivCover)
                    .load(saved.cover)
                    .placeholder(R.drawable.bg_drama_cover_placeholder)
                    .error(R.drawable.bg_drama_cover_placeholder)
                    .transform(CenterCrop(), RoundedCorners(context.dp2Px(8)))
                    .into(binding.ivCover)
                binding.tvTitle.text = saved.title
                val epLabel = saved.total?.takeIf { it > 0 }?.let {
                    context.getString(R.string.own_episode_progress, item.currentIndex, it)
                } ?: context.getString(R.string.own_episode_number, item.currentIndex)
                binding.tvEpisode.text = "$epLabel · $percent%"
                openAction = View.OnClickListener {
                    localEvent("continue_watch_c", hashMapOf("drama_id" to item.dramaId, "source" to "own"))
                    onDismiss()
                    OwnDramaPlayActivity.open(
                        context,
                        OwnLibrary.lookup(item.dramaId, item.dataJson),
                        cover = saved.cover,
                    )
                }
            }

            AnimViewHelper.applyPressBounceEffect(binding.btnContinue)
            binding.btnContinue.setOnClickListener(openAction)
            binding.cardContinue.setOnClickListener(openAction)
            binding.ivClose.setOnClickListener { onDismiss() }
            localEvent("continue_watch_show", hashMapOf("drama_id" to item.dramaId))
            return true
        }

        fun showBarWithSlideUp(barView: View) {
            barView.animate().cancel()
            val offset = barView.context.dp2Px(56).toFloat()
            barView.visibility = View.VISIBLE
            barView.alpha = 0f
            barView.translationY = offset
            barView.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        fun hideBarWithSlideDown(barView: View) {
            if (barView.visibility != View.VISIBLE) return
            barView.animate().cancel()
            val offset = barView.context.dp2Px(56).toFloat()
            barView.animate()
                .alpha(0f)
                .translationY(offset)
                .setDuration(200L)
                .withEndAction {
                    barView.visibility = View.GONE
                    barView.translationY = 0f
                    barView.alpha = 1f
                }
                .start()
        }

        fun newInstance(item: DramaHistoryEntity): ContinueWatchDialogFragment =
            ContinueWatchDialogFragment().apply {
                arguments = bundleOf(ARG_HISTORY to item)
            }
    }
}
