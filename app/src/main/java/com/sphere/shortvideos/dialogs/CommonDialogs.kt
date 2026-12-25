package com.sphere.shortvideos.dialogs

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import com.bytedance.sdk.shortplay.api.ShortPlay
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.tabs.TabLayoutMediator
import com.sphere.shortvideos.R
import com.sphere.shortvideos.baseui.GenericBindActivity
import com.sphere.shortvideos.database.DramaEpisodeEntity
import com.sphere.shortvideos.databinding.DialogEpisodesBinding
import com.sphere.shortvideos.databinding.DialogOwnOptionSheetBinding
import com.sphere.shortvideos.dp2Px
import com.sphere.shortvideos.showToast
import com.sphere.shortvideos.view.AnimViewHelper

@SuppressLint("SetTextI18n")
fun GenericBindActivity<*>.showIndexSelectorDialog(
    shortPlay: ShortPlay,
    currentIndex: Int,
    episodeEntity: DramaEpisodeEntity,
    onChoose: (index: Int) -> Unit = {},
    onCancel: () -> Unit = {}
) {
    val binding = DialogEpisodesBinding.inflate(LayoutInflater.from(this), window.decorView as ViewGroup, false)
    val dialog = BottomSheetDialog(this, R.style.TransparentMaterialDialog).apply {
        setContentView(binding.root)
        runCatching {
            findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let {
                val behavior = BottomSheetBehavior.from(it)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        setCancelable(true)
        create()
    }
    dialog.setOnCancelListener {
        onCancel.invoke()
    }
    binding.ivClose.setOnClickListener {
        dialog.cancel()
    }
    binding.textTitle.text = shortPlay.title ?: ""
    binding.textDesc.text = shortPlay.desc ?: ""
    binding.textTotalEp.text = "${shortPlay.total} ${getString(R.string.episodes)}(${getString(R.string.completed)})"
    var expanded = false
    binding.textDesc.setOnClickListener {
        if (expanded) {
            animateMaxLines(binding.textDesc, 3)
            binding.textDesc.ellipsize = TextUtils.TruncateAt.END
        } else {
            animateMaxLines(binding.textDesc, 10)
            binding.textDesc.ellipsize = TextUtils.TruncateAt.END
        }
        expanded = !expanded
    }
    val indexTabDatas = mutableListOf<IndexTabData>()
    val tabCount = if (shortPlay.total % 30 == 0) shortPlay.total / 30 else shortPlay.total / 30 + 1
    for (i in 0..<tabCount) {
        if (i == tabCount - 1) {
            indexTabDatas.add(IndexTabData(i * 30 + 1, shortPlay.total))
        } else {
            indexTabDatas.add(IndexTabData(i * 30 + 1, (i + 1) * 30))
        }
    }
    binding.viewPager.adapter = IndexTabListAdapter(this, indexTabDatas, currentIndex) { chooseIndex ->
        val highestIndex = episodeEntity.numbers.maxOrNull() ?: 1
        if (chooseIndex >= highestIndex + 2) {
            showToast(getString(R.string.watching_in_order))
            return@IndexTabListAdapter
        }
        onChoose.invoke(chooseIndex)
        dialog.dismiss()
        return@IndexTabListAdapter
    }
    TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
        val tabData = indexTabDatas[position]
        tab.text = "${tabData.startIndex}-${tabData.endIndex}"
    }.attach()
    runCatching {
        indexTabDatas.forEachIndexed { position, item ->
            if (currentIndex in item.startIndex..item.endIndex) {
                binding.viewPager.currentItem = position
                return@forEachIndexed
            }
        }
    }
    dialog.show()
}

@SuppressLint("SetTextI18n")
fun GenericBindActivity<*>.showOwnIndexSelectorDialog(
    title: String,
    description: String,
    totalEpisodes: Int,
    currentEpisode: Int,
    episodeEntity: DramaEpisodeEntity?,
    sheetHeightPx: Int,
    onChoose: (episodeNumber: Int, requiresAd: Boolean) -> Unit = { _, _ -> },
    onDismiss: (fromTouchOutside: Boolean) -> Unit = {},
): BottomSheetDialog? {
    if (totalEpisodes <= 0) return null
    val binding = DialogEpisodesBinding.inflate(LayoutInflater.from(this), window.decorView as ViewGroup, false)
    binding.root.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, sheetHeightPx)
    binding.root.setBackgroundResource(R.drawable.shape_dia_r16_top)
    (binding.viewPager.layoutParams as? ConstraintLayout.LayoutParams)?.let { lp ->
        lp.height = 0
        binding.viewPager.layoutParams = lp
    }

    var dismissedByTouchOutside = false
    val dialog = BottomSheetDialog(this, R.style.TransparentMaterialDialog).apply {
        setContentView(binding.root)
        window?.setDimAmount(0f)
        runCatching {
            findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                sheet.setBackgroundColor(Color.TRANSPARENT)
                sheet.layoutParams = sheet.layoutParams.apply { height = sheetHeightPx }
                val behavior = BottomSheetBehavior.from(sheet)
                behavior.peekHeight = sheetHeightPx
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        create()
        findViewById<View>(com.google.android.material.R.id.touch_outside)?.setOnClickListener {
            dismissedByTouchOutside = true
            cancel()
        }
    }
    dialog.setOnDismissListener { onDismiss.invoke(dismissedByTouchOutside) }
    binding.ivClose.setOnClickListener { dialog.dismiss() }

    binding.textTitle.text = title
    binding.textDesc.text = description
    binding.textDesc.visibility = if (description.isBlank()) View.GONE else View.VISIBLE
    binding.textTotalEp.text = "$totalEpisodes ${getString(R.string.episodes)}(${getString(R.string.completed)})"
    var expanded = false
    binding.textDesc.setOnClickListener {
        if (expanded) {
            animateMaxLines(binding.textDesc, 3)
            binding.textDesc.ellipsize = TextUtils.TruncateAt.END
        } else {
            animateMaxLines(binding.textDesc, 10)
            binding.textDesc.ellipsize = TextUtils.TruncateAt.END
        }
        expanded = !expanded
    }
    val indexTabDatas = mutableListOf<IndexTabData>()
    val tabCount = if (totalEpisodes % 30 == 0) totalEpisodes / 30 else totalEpisodes / 30 + 1
    for (i in 0..<tabCount) {
        if (i == tabCount - 1) {
            indexTabDatas.add(IndexTabData(i * 30 + 1, totalEpisodes))
        } else {
            indexTabDatas.add(IndexTabData(i * 30 + 1, (i + 1) * 30))
        }
    }
    val unlockedNumbers = episodeEntity?.numbers?.toSet().orEmpty()
    val isLocked: (Int) -> Boolean = { ep ->
        ep > 1 && ep != currentEpisode && ep !in unlockedNumbers && (ep - 1) !in unlockedNumbers
    }
    // 自有剧选集卡片不展示 AD 角标，但跳集点击仍走 isLocked 广告解锁逻辑
    binding.viewPager.adapter = IndexTabListAdapter(
        context = this,
        indexTabDatas = indexTabDatas,
        currentIndex = currentEpisode,
        onItemClickCallback = { chooseIndex ->
            val requiresAd = isLocked(chooseIndex)
            dialog.dismiss()
            onChoose.invoke(chooseIndex, requiresAd)
        },
        isLockedEpisode = { false },
    )
    TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
        val tabData = indexTabDatas[position]
        tab.text = "${tabData.startIndex}-${tabData.endIndex}"
    }.attach()
    runCatching {
        indexTabDatas.forEachIndexed { position, item ->
            if (currentEpisode in item.startIndex..item.endIndex) {
                binding.viewPager.currentItem = position
                return@forEachIndexed
            }
        }
    }
    dialog.show()
    return dialog
}

/**
 * 自有剧播放页 30% 紧凑暗黑选项弹窗（倍速 / 清晰度）：
 * 不暂停播放、无压暗遮罩、3 列圆角胶囊网格布局一屏直选，上方留 70% 视野给视频。
 */
fun GenericBindActivity<*>.showOwnOptionBottomSheet(
    titleRes: Int,
    labels: List<String>,
    checkedIndex: Int,
    sheetHeightPx: Int,
    onSelect: (index: Int) -> Unit,
    onDismiss: (fromTouchOutside: Boolean) -> Unit = {},
): BottomSheetDialog {
    val binding = DialogOwnOptionSheetBinding.inflate(LayoutInflater.from(this), window.decorView as ViewGroup, false)
    binding.root.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, sheetHeightPx)
    binding.tvSheetTitle.setText(titleRes)

    var dismissedByTouchOutside = false
    val dialog = BottomSheetDialog(this, R.style.TransparentMaterialDialog).apply {
        setContentView(binding.root)
        window?.setDimAmount(0f)
        runCatching {
            findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                sheet.setBackgroundColor(Color.TRANSPARENT)
                sheet.layoutParams = sheet.layoutParams.apply { height = sheetHeightPx }
                val behavior = BottomSheetBehavior.from(sheet)
                behavior.peekHeight = sheetHeightPx
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        setCancelable(true)
        setCanceledOnTouchOutside(true)
        create()
        findViewById<View>(com.google.android.material.R.id.touch_outside)?.setOnClickListener {
            dismissedByTouchOutside = true
            cancel()
        }
    }
    dialog.setOnDismissListener { onDismiss.invoke(dismissedByTouchOutside) }
    binding.ivSheetClose.setOnClickListener { dialog.dismiss() }

    val primaryColor = ContextCompat.getColor(this, R.color.color_primary)
    val columns = 3
    val chipHeight = dp2Px(38)
    val rowGap = dp2Px(8)
    val colGap = dp2Px(8)
    val radiusPx = dp2Px(10).toFloat()

    val rows = labels.withIndex().chunked(columns)
    rows.forEachIndexed { rowIdx, rowItems ->
        val rowLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (rowIdx < rows.lastIndex) bottomMargin = rowGap
            }
        }
        for (col in 0 until columns) {
            val indexed = rowItems.getOrNull(col)
            if (indexed == null) {
                val spacer = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, chipHeight, 1f).apply {
                        if (col < columns - 1) marginEnd = colGap
                    }
                }
                rowLayout.addView(spacer)
                continue
            }
            val selected = indexed.index == checkedIndex
            val chip = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, chipHeight, 1f).apply {
                    if (col < columns - 1) marginEnd = colGap
                }
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp2Px(8), 0, dp2Px(8), 0)
                text = indexed.value
                textSize = 14f
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                setTextColor(if (selected) Color.WHITE else Color.parseColor("#D5D2DE"))
                background = GradientDrawable().apply {
                    cornerRadius = radiusPx
                    setColor(if (selected) Color.parseColor("#312156") else Color.parseColor("#252330"))
                    setStroke(
                        dp2Px(1),
                        if (selected) primaryColor else Color.parseColor("#1FFFFFFF"),
                    )
                }
                AnimViewHelper.applyPressBounceEffect(this)
                setOnClickListener {
                    onSelect(indexed.index)
                    dialog.dismiss()
                }
            }
            rowLayout.addView(chip)
        }
        binding.layoutOptionsContainer.addView(rowLayout)
    }

    dialog.show()
    return dialog
}

fun animateMaxLines(textView: TextView, targetLines: Int) {
    val animator = ObjectAnimator.ofInt(textView, "maxLines", textView.maxLines, targetLines)
    animator.duration = 300
    animator.start()
}