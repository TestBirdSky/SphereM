package com.sphere.shortvideos.helper.reward

import com.sphere.shortvideos.bean.NewUserSurpriseRewardConfig
import com.sphere.shortvideos.helper.RemoteConfHelper
import com.sphere.shortvideos.logError

/**
 * 新用户惊喜奖励配置读取（Remote Config key: new_user_surprise_reward_config_US）
 */
object NewUserSurpriseRewardHelper {
    const val REMOTE_KEY = "new_user_surprise_reward_config_US"

    @Volatile
    private var cachedConfig = NewUserSurpriseRewardConfig.DEFAULT
    private var lastRemoteJson = ""

    fun getConfig(): NewUserSurpriseRewardConfig {
        val remoteJson = RemoteConfHelper().getString(REMOTE_KEY)
        if (remoteJson != lastRemoteJson) {
            applyRemoteJson(remoteJson)
        }
        return cachedConfig
    }

    fun updateConfigure() {
        applyRemoteJson(RemoteConfHelper().getString(REMOTE_KEY))
    }

    private fun applyRemoteJson(remoteJson: String) {
        lastRemoteJson = remoteJson
        cachedConfig = NewUserSurpriseRewardConfig.parse(remoteJson)
        logError("NewUserSurpriseRewardHelper-->$cachedConfig")
    }
}
