package com.sphere.shortvideos.helper.permission

import com.sphere.shortvideos.helper.localEvent
import com.sphere.shortvideos.helper.mmkv.MMKVData

object NotificationPermissionEventReporter {

    private var permissionViewCount by MMKVData(0)
    private var latestPermissionViewStage by MMKVData("other")

    fun postPermissionView() {
        permissionViewCount += 1
        latestPermissionViewStage = when (permissionViewCount) {
            1 -> "1"
            2 -> "2"
            else -> "other"
        }
        localEvent("notice_view")
    }

    fun postPermissionGranted() {
        localEvent(
            "notice_get",
            hashMapOf("string2" to latestPermissionViewStage.ifBlank { "other" })
        )
    }
}
