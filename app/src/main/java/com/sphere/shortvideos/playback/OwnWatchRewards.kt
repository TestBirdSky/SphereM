package com.sphere.shortvideos.playback

import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.MoneyCacheHelper
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 跨页面安全的观看奖励进度控制器：
 * - 用进程级活跃持有者集合隔离 ForYou 与详情页，避免旧页 onPause 误停新页刚接管运行的奖励圆环进度；
 * - playing=true 时幂等确保 HelperRewardShow.playMoneyProgress() 处于运行态，避免无缝接管播放器时
 *   因 ExoPlayer 未重复回调 onIsPlayingChanged(true) 而导致进度停滞。
 */
internal class OwnWatchRewards {
    private var counting = false

    fun update(playing: Boolean) {
        if (playing) {
            counting = true
            activeOwners.add(this)
            MoneyCacheHelper.startWatchVideo()
            HelperRewardShow.playMoneyProgress()
        } else {
            if (!counting && !activeOwners.contains(this)) return
            counting = false
            activeOwners.remove(this)
            if (activeOwners.isEmpty()) {
                MoneyCacheHelper.stopWatchVideo()
                HelperRewardShow.pauseMoneyProgress()
            }
        }
    }

    private companion object {
        val activeOwners: MutableSet<OwnWatchRewards> =
            Collections.newSetFromMap(IdentityHashMap())
    }
}
