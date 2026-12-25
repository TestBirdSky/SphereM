# 网赚短剧 Android 开发规范（三）：广告接入、启动页 UMP 与发版注意事项

> **参考基准**：以 `SphereM` 源码为主，补充 `DramaNow 2` 已踩过的多聚合与 UMP 坑  
> **核心源码位置**：`LoadingActivity.kt`、`LoadingViewModel.kt`、`AdSdkHelper.kt`、`App.kt`、`app/build.gradle.kts`、`AndroidManifest.xml`、`proguard-rules.pro`

---

## 一、启动页核心流程：必须先执行完 UMP，再处理后续逻辑

### 1.1 为什么必须“先 UMP、后一切”？
在欧盟 / 英国 / 瑞士（EEA + UK + CH）地区，Google UMP（User Messaging Platform）隐私授权弹窗**必须在拉取/展示广告、申请系统权限之前完成**：
- 若在 UMP 未完成前就提前加载广告，AdMob/聚合会因缺少 TCF 同意字符串导致无填充或触发合规警告；
- 若在 UMP 弹窗与 `POST_NOTIFICATIONS` 系统权限弹窗同时弹出，会造成窗口遮挡、生命周期回调错乱甚至卡死启动页。

### 1.2 启动页标准串行顺序

进入 `LoadingActivity` 后严格按以下顺序执行：

1. **解析通知参数**：读取通知点击带入的 `notificationId` 并上报点击事件。
2. **优先执行 UMP**（阻塞后续广告与权限步骤）：
   - 首次未完成 **且** 属于 EEA / UK / CH：标记 `isSystemDialogShowing = true` → `requestConsentInfoUpdate()` → `loadAndShowConsentFormIfRequired()` → 回调结束后还原 `isSystemDialogShowing = false`（无错完成时再置 `isNeedRequestUMP = false`）。
   - 非目标地区或已完成：直接放行。
3. **预加载开屏广告**：UMP 回调完成后立即调用 `AdUtils.preloadLaunch()`。
4. **申请通知权限**：`withResumed` 申请 `POST_NOTIFICATIONS` 权限。
5. **展示开屏广告 + 拉起前台服务**：权限回调完成后，并行等待/展示开屏广告，并拉起一次前台服务（即使未授权也要拉起）。
6. **跳转落地页**：开屏广告关闭或超时后，冷启进入 `MainActivity`，热启优先 `finish()` 回到原页面。

### 1.3 UMP 推荐实现模板（已规避常见坑）

```kotlin
// LoadingViewModel.kt
private val eeaUkChCountries = setOf(
    "AT", "BE", "BG", "HR", "CY", "CZ", "DK", "EE", "FI", "FR",
    "DE", "GR", "HU", "IE", "IT", "LV", "LT", "LU", "MT", "NL",
    "PL", "PT", "RO", "SK", "SI", "ES", "SE", "NO", "IS", "LI",
    "CH", "GB"
)

fun runUmpThenContinue(activity: AppCompatActivity) {
    // 非目标国家或已完成过授权：直接放行后续逻辑
    if (!MMKVRepository.isNeedRequestUMP || EventData.firstCountry.uppercase() !in eeaUkChCountries) {
        MMKVRepository.isNeedRequestUMP = false
        umpCompletedLiveData.postValue(true)
        return
    }

    runCatching {
        AppLifecycleManager.isSystemDialogShowing = true // 防止 UMP 弹窗触发切后台/热启循环
        val params = ConsentRequestParameters.Builder().build()
        val consentInfo = UserMessagingPlatform.getConsentInformation(activity)
        consentInfo.requestConsentInfoUpdate(
            activity,
            params,
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { formError ->
                    AppLifecycleManager.isSystemDialogShowing = false
                    // ✅ 仅在流程正常走完后置为 false，避免弱网/强杀后永久不再请求
                    if (formError == null) {
                        MMKVRepository.isNeedRequestUMP = false
                    }
                    umpCompletedLiveData.postValue(true)
                }
            },
            {
                // 网络失败也必须放行，绝不能卡死启动页
                AppLifecycleManager.isSystemDialogShowing = false
                umpCompletedLiveData.postValue(false)
            }
        )
    }.onFailure {
        AppLifecycleManager.isSystemDialogShowing = false
        umpCompletedLiveData.postValue(false)
    }
}
```

### 1.4 启动页 UMP 3 个必避坑
1. **不要在请求发出前就写死 `MMKVRepository.isNeedRequestUMP = false`**（若首次拉取遇弱网失败或被杀，后续将永远不再弹出 UMP）；应在 `loadAndShowConsentFormIfRequired` 无错完成或确认非 EEA/UK/CH 时再置 `false`。
2. **弹窗期间屏蔽切后台/热启逻辑**：UMP 弹窗会触发 `Activity.onPause()` / `onStop()`，展示期间务必置 `isSystemDialogShowing = true`，避免触发退后台或关闭弹窗后误触发热启动循环。
3. **ProGuard 保留 UMP 类**：`-keep public class com.google.android.ump.** { *; }`。

### 1.5 退到后台与热启动逻辑（与 UMP / 广告联动）

#### ① 退到后台逻辑（`onActivityStopped` 且前台页面数归 0）
1. **拦截系统/隐私弹窗**：若 `isSystemDialogShowing == true`（正在展示 UMP 隐私窗、系统权限窗或跳系统通知设置页），**直接忽略**，不当作退后台。
2. **上报停留时长**：计算本次前台停留秒数上报 `app_stay`，置 `isInApp = false`。
3. **延迟 3 秒判定真正进后台**（3 秒内切回前台会立即 `cancel()`，不算退后台）：
   - 满 3 秒后标记 **`needHotLaunch = true`**（下次切回前台走热启动）与 `isInBack = true`；
   - **清理残留广告页**：遍历 Activity 栈，将所有**非业务基类页面**（即第三方聚合广告 Activity，如 `act !is BaseAppActivity`）全部 `finish()`，防止用户切回来时广告页残留或遮挡热启开屏；
   - **清理冗余启动页**：若 `MainActivity` 已在栈内，把残留的 `LoadingActivity` 一并 `finish()`；
   - 触发一次**切后台召回通知**（`onBackShowNotif()`）。
4. **重置冷启标志**：`onActivityDestroyed` 中若 `!isInApp && activityList.isEmpty()`，重置 `isColdLaunch = true`。

#### ② 热启动逻辑（`onActivityStarted` 切回前台）
1. **恢复前台状态**：`foregroundCounts++`，立即 `cancel()` 尚未触发的 3 秒退后台协程；若此前 `!isInApp`，上报一次 `session`，置 `isInApp = true`、`isInBack = false`。
2. **热启动触发条件（必须同时满足）**：
   - `needHotLaunch == true`（后台停留已满 3 秒）；
   - `isInteractive() == true`（屏幕点亮可交互，防止熄屏/锁屏误拉启动页）；
   - `!isSystemDialogShowing`（不是从 UMP 弹窗、系统权限窗或设置页返回）。
3. **热启动执行与落地页恢复**：
   - 置 `needHotLaunch = false`，标记本次为热启动（开屏广告位区分冷启 `launch_cold` / 热启 `launch_hot`），拉起 `LoadingActivity`（若当前页本身就是 `LoadingActivity` 则 `finish()` 旧页避免双开）；
   - 进入 `LoadingActivity` 后：UMP 已完成则直接跳过走开屏广告；**热启开屏结束后优先回到退后台前的原页面**（若上一个页面是播放详情页——需同时兼容 Pangle 与微光自有剧播放页——或 `MainActivity` 已创建且非通知点击指定跳转，直接 `finish()` 启动页即可，不要重建主页丢失观看进度）。

#### ③ 生命周期联动模板代码

```kotlin
object AppLifecycleManager : Application.ActivityLifecycleCallbacks {
    private val allActivities = mutableListOf<Activity>()
    private val appActivities = mutableListOf<Activity>() // 仅记录业务基类 Activity
    private var foregroundCount = 0
    private var foregroundStartMs = 0L
    private var backgroundJob: Job? = null

    @Volatile var isInApp = false
    @Volatile var needHotLaunch = false
    @Volatile var isSystemDialogShowing = false // UMP 隐私窗 / 权限设置页期间置 true

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        allActivities.add(activity)
        if (activity is BaseAppActivity) appActivities.add(activity)
        if (activity is LoadingActivity) needHotLaunch = false
    }

    override fun onActivityStarted(activity: Activity) {
        backgroundJob?.cancel()
        foregroundCount++
        if (foregroundCount == 1) foregroundStartMs = System.currentTimeMillis()
        if (!isInApp) reportSession()
        isInApp = true
        AdUtils.isInBack = false

        // 热启动判定：满 3s 退后台 + 亮屏可交互 + 非 UMP/系统弹窗返回
        if (!needHotLaunch) return
        needHotLaunch = false
        if (isSystemDialogShowing || !isInteractive()) return

        activity.startActivity(Intent(activity, LoadingActivity::class.java))
        if (activity is LoadingActivity) activity.finish()
    }

    override fun onActivityStopped(activity: Activity) {
        backgroundJob?.cancel()
        if (--foregroundCount > 0) return
        foregroundCount = 0

        // UMP 隐私窗或跳系统设置页期间，不触发退后台逻辑
        if (isSystemDialogShowing) return

        val staySec = ((System.currentTimeMillis() - foregroundStartMs) / 1000L).toInt()
        if (foregroundStartMs > 0L && staySec > 0) reportAppStay(staySec)
        foregroundStartMs = 0L
        isInApp = false

        // 延迟 3s 判定真正进后台：清理残留广告页与冗余启动页，标记热启动
        backgroundJob = CoroutineScope(Dispatchers.Main).launch {
            delay(3_000L)
            AdUtils.isInBack = true
            needHotLaunch = true
            val hasMain = appActivities.any { it is MainActivity }
            ArrayList(allActivities).forEach { act ->
                when {
                    act !is BaseAppActivity -> act.finish() // 关掉残留的第三方广告 Activity
                    act is LoadingActivity && hasMain -> act.finish()
                }
            }
            NotificationHelper.onBackShowNotif()
        }
    }

    override fun onActivityDestroyed(activity: Activity) {
        allActivities.remove(activity)
        appActivities.remove(activity)
        if (!isInApp && allActivities.isEmpty()) {
            AppHelper.isColdLaunch = true
        }
    }

    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
```

---

## 二、多聚合广告接入注意事项

### 2.1 多聚合版本一致性铁律
项目同时接入 **AdMob 聚合 + TopOn 聚合 + Pangle 聚合** 时，**同一个三方广告网络（如 Vungle / Unity / IronSource / Moloco / Mintegral / InMobi / Chartboost / Fyber / Facebook）的底层 SDK 与各家 Adapter 版本必须保持一致**，否则会出现 `NoSuchMethodError`、`AbstractMethodError` 或冷启崩溃。

### 2.2 高频依赖冲突与强制修复方案

#### 坑 1：Moloco `4.10+` 与 GMA `25.3.0+` 崩溃（最高发！）
- **现象**：Moloco `4.11.1.0` 初始化回调直接调用 `RequestConfiguration.getAgeRestrictedTreatment()`（GMA `25.3.0` 新增）；但其他聚合 Adapter 会把 `play-services-ads` / `play-services-ads-api` 传递降级到 `25.0.0`，导致冷启直接 `NoSuchMethodError`；或 Release 包被 R8 改名/裁剪后崩溃。
- **Gradle 强制锁定**（`app/build.gradle.kts`）：
  ```kotlin
  configurations.all {
      resolutionStrategy {
          force("com.google.android.gms:play-services-ads:25.4.0")
          force("com.google.android.gms:play-services-ads-api:25.4.0")
      }
  }
  ```
- **ProGuard 强制保留**（`app/proguard-rules.pro`）：
  ```proguard
  -keep class com.google.android.gms.ads.RequestConfiguration { *; }
  -keep class com.google.android.gms.ads.RequestConfiguration$* { *; }
  -keep class com.google.android.gms.ads.AgeRestrictedTreatment { *; }
  -keep class com.google.android.gms.ads.MobileAds { *; }
  -keep class com.google.ads.mediation.moloco.** { *; }
  -keep class com.google.ads.mediation.common.** { *; }
  ```

#### 坑 2：Pangle `pag-sdk-m`（聚合版）与 `pag-sdk`（单接版）冲突
- 使用 Pangle 聚合（`com.pangle.global:pag-sdk-m`）时，**必须从 AdMob/CloudX 的 Pangle Adapter 中排除 `pag-sdk`**，并注释掉 TopOn 下的独立 `pag-sdk`，否则报重复类冲突：
  ```kotlin
  implementation("com.google.ads.mediation:pangle:8.2.0.4.0") {
      exclude(group = "com.pangle.global", module = "pag-sdk")
  }
  implementation("com.pangle.global:pag-sdk-m:8.4.6.1")
  ```

#### 坑 3：TopOn 的 SDM 与 AGT 不可同时引入
- `adapter-tpn-sdm`（`smartdigimkttech-sdk`）与 `adapter-tpn-agt`（`agt-ovsdk`）内部存在同名类（`com.iab.omid.library.toponad`、`com.thinkup.network.adx`），**二选一，严禁同时引入**。

### 2.3 AdMob `AndroidManifest.xml` 必配项

接入 AdMob 时，`<application>` 下务必添加异步初始化与异步加载优化开关（减少主线程 ANR）：

```xml
<meta-data
    android:name="com.google.android.gms.ads.APPLICATION_ID"
    android:value="ca-app-pub-xxxxxxxxxxxxxxxx~yyyyyyyyyy" />

<meta-data
    android:name="com.google.android.gms.ads.flag.OPTIMIZE_INITIALIZATION"
    android:value="true" />

<meta-data
    android:name="com.google.android.gms.ads.flag.OPTIMIZE_AD_LOADING"
    android:value="true" />
```

> 若业务代码使用了 `AdManagerAdRequest`，需额外添加 `com.google.android.gms.ads.AD_MANAGER_APP = true`。

### 2.4 广告初始化与业务交互要点
1. **子线程初始化 `MobileAds`**：在 `App.onCreate()` 中放入 `CoroutineScope(Dispatchers.IO)` 调用 `MobileAds.initialize(this) {}`，避免阻塞冷启主线程。
2. **TopOn 本地兜底策略**：`TUSDK.init(...)` 后调用 `TUSDK.setLocalStrategyAssetPath(mApp, "localStrategy")`，确保弱网/首次无远端策略时仍可正常填充。
3. **播放页弹广告必须锁交互**：展示剧集解锁插屏或激励视频期间，务必**暂停视频播放 + 禁用 `ViewPager2` 滑动 + 暂停看剧时长计时**，在 `onAdDismissed` 回调中恢复并立即预加载下一条。
4. **广告点击召回联动**：AdMob / TopOn / Pangle 的开屏、插屏、激励视频点击回调需统一接入 `NotificationHelper.onAdClick()`（遵守每日 6 条上限与 8–13s 延迟规则）。

---

## 三、发版前红线检查清单（统一加 `// TODO`，上架前逐项核对）

> **推荐习惯**：开发与提测阶段若需要临时写死调试配置（如 `isDebugMode = true`、测试服域名、Adjust Sandbox、测试广告 ID 等），**务必在每一处加上 `// TODO 上架前修改`**；每次打包提审前打开 Android Studio 的 **TODO 面板** 逐条核对清理，避免漏改发上线。

| 序号 | 检查项 | 上架前确认标准 | 漏改后果 |
|---|---|---|---|
| 1 | **全局调试开关 `isDebugMode`** | 开发/提测阶段可临时设为 `true`（加 `// TODO`），**上架前务必改为 `false`（或 `BuildConfig.DEBUG`）** | 线上包直连测试服、绕过风控、全量打印日志与广告 Debug 日志 |
| 2 | **Adjust 归因环境** | 临时测试可用 `ENVIRONMENT_SANDBOX`（加 `// TODO`），**上架前改为 `ENVIRONMENT_PRODUCTION`** | 线上归因数据不上报正式后台、买量判定异常 |
| 3 | **AdMob `APPLICATION_ID`** | 替换为正式 App ID（测试阶段加 `// TODO`） | `AndroidManifest.xml` 残留 Google 测试 ID |
| 4 | **TopOn / Pangle / PSSDK 账号** | 核对正式 `appId`、`appKey`、`securityKey` 与 `.lic` 证书 | 沿用老项目或测试 Key 导致收益归错项目或 SDK 鉴权失败 |
| 5 | **微光正式环境配置** | 域名、服务端分配包名标识（`PackageName`）、解密密钥（`responseSecret`）及字段映射均已替换为本项目正式配置 | 复用测试服或老项目配置导致解密失败/无剧 |
| 6 | **AAB 多语言分包关闭** | `android.bundle.language.enableSplit = false` | Google Play 安装的 AAB 在应用内切换语言时缺资源/不生效 |
| 7 | **Firebase Crashlytics** | 取消注释插件与 `firebase-crashlytics-ndk` 依赖 | 线上崩溃无堆栈上报 |
| 8 | **FCM Service `exported`** | `FirebaseMessagingService` 子类设置 `android:exported="false"` | 暴露外部可触发风险 |
| 9 | **数盟 `dusdk` 打包配置** | `jniLibs.useLegacyPackaging = true`、`keepDebugSymbols` 含 `**/libdu.so`、ProGuard 保留 `cn.shuzilm.core.**` | 风控 SDK 初始化异常或签名校验失败 |
| 10 | **ProGuard 混淆自测** | 必须用 **Release 包**实测：① 媒体通知弹出 ② 微光剧集拉取播放 ③ Moloco/AdMob 冷启不崩 | Debug 正常，一打 Release 反射/Gson/Moloco 全挂 |
| 11 | **Google Play FGS 声明** | 若用 `specialUse` 前台服务，Play Console 已提交对应说明 | 审核被打回 |
