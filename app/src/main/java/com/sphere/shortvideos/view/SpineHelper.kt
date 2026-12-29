package com.sphere.shortvideos.view

import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import com.esotericsoftware.spine.android.SpineController
import com.esotericsoftware.spine.android.SpineView

/**
 * Date：2026/1/23
 * Describe:
 */
class SpineHelper {
    private fun createController(): SpineController {
        return SpineController { spineController ->
            spineController.getAnimationState().setAnimation(0, "animation", true)
        }
    }

    fun addViewMoney1(parent: ViewGroup, context: Context) {
        val spineView = SpineView.loadFromAssets(
            "money1/skeleton.atlas",
            "money1/skeleton.json",
            context,
            createController()
        )
        spineView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        parent.removeAllViews()
        parent.addView(spineView)
    }

    fun addViewMoney2(parent: ViewGroup, context: Context) {
        val spineView = SpineView.loadFromAssets(
            "money2/skeleton.atlas",
            "money2/skeleton.json",
            context,
            createController()
        )
        spineView.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        parent.removeAllViews()
        parent.addView(spineView)
    }
    fun addViewWallet(parent: ViewGroup, context: Context) {
        if ((0 until parent.childCount).any { parent.getChildAt(it) is SpineView }) return
        val attachSpine = {
            if (parent.isAttachedToWindow && (0 until parent.childCount).none { parent.getChildAt(it) is SpineView }) {
                var spineView: SpineView? = null
                val controller = SpineController { spineController ->
                    spineController.getAnimationState().setAnimation(0, "animation", true)
                    for (i in parent.childCount - 1 downTo 0) {
                        val child = parent.getChildAt(i)
                        if (child !== spineView) {
                            parent.removeViewAt(i)
                        }
                    }
                }
                spineView = SpineView.loadFromAssets(
                    "wallet/skeleton.atlas",
                    "wallet/skeleton.json",
                    context,
                    controller
                ).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                parent.addView(spineView)
            }
        }
        if (parent.isAttachedToWindow) {
            attachSpine()
        } else {
            parent.post(attachSpine)
        }
    }


}