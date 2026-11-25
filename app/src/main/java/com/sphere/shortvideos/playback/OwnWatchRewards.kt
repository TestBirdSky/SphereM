package com.sphere.shortvideos.playback

import com.sphere.shortvideos.helper.HelperRewardShow
import com.sphere.shortvideos.helper.MoneyCacheHelper

internal class OwnWatchRewards {
    private var counting = false

    fun update(playing: Boolean) {
        if (counting == playing) return
        counting = playing
        if (playing) {
            MoneyCacheHelper.startWatchVideo()
            HelperRewardShow.playMoneyProgress()
        } else {
            MoneyCacheHelper.stopWatchVideo()
            HelperRewardShow.pauseMoneyProgress()
        }
    }
}
