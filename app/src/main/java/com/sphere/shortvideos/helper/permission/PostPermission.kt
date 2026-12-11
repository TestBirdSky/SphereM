package com.sphere.shortvideos.helper.permission

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.sphere.shortvideos.helper.mmkv.MMKVData
import com.sphere.shortvideos.notification.NotificationHelper

/**
 * Date：2026/1/21
 * Describe: 通知权限管理类
 */
class PostPermission(private val activity: ComponentActivity) {
    var isFirstReqPost by MMKVData(true)

    private var onPermissionResult: ((Int) -> Unit)? = null

    private val permissionLauncher: ActivityResultLauncher<String> =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            if (isGranted) {
                NotificationPermissionEventReporter.postPermissionGranted()
                NotificationHelper.showOrUpdateNotifFix(activity,true)
                onPermissionResult?.invoke(100)
            } else {
                PermissionHelper.showOpenNotifDialogFlag = 30
                onPermissionResult?.invoke(0)
            }
        }

    fun checkPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(activity,
                Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun requestPermission(onResult: (int: Int) -> Unit) {
        onPermissionResult = onResult
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (isFirstReqPost) {
                isFirstReqPost = false
                NotificationPermissionEventReporter.postPermissionView()
                permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                when {
                    checkPermission() -> {
                        onResult(100)
                    }
                    activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) -> { // 第二次弹窗
                        NotificationPermissionEventReporter.postPermissionView()
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    else -> {
                        onResult(30)
                    }
                }
            }

        } else {
            onResult(100)
        }
    }


}
