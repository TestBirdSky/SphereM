package com.sphere.shortvideos.bean

import org.json.JSONObject

/**
 * 新用户惊喜奖励配置（Remote Config key: new_user_surprise_reward_config_US）
 */
data class NewUserSurpriseRewardConfig(
    val activityEnabled: Boolean = false,
    val triggerConfig: NewUserSurpriseRewardTriggerConfig = NewUserSurpriseRewardTriggerConfig(),
) {
    companion object {
        val DEFAULT = NewUserSurpriseRewardConfig(activityEnabled = false)

        fun parse(json: String?): NewUserSurpriseRewardConfig {
            if (json.isNullOrBlank()) return DEFAULT
            return runCatching {
                val root = JSONObject(json)
                val trigger = root.optJSONObject("trigger_config")
                val adRevenue = trigger?.optDouble(
                    "ad_revenue",
                    DEFAULT.triggerConfig.adRevenue,
                )?.takeIf { it.isFinite() && it >= 0.0 }
                    ?: DEFAULT.triggerConfig.adRevenue

                NewUserSurpriseRewardConfig(
                    activityEnabled = root.optBoolean(
                        "activity_enabled",
                        DEFAULT.activityEnabled,
                    ),
                    triggerConfig = NewUserSurpriseRewardTriggerConfig(adRevenue = adRevenue),
                )
            }.getOrDefault(DEFAULT)
        }
    }
}

data class NewUserSurpriseRewardTriggerConfig(
    val adRevenue: Double = 0.3,
)
