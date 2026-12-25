# Android 奖励与加钱动效 Demo 需求文档

面向 Android 客户端的奖励动效通用方案，包含两部分：
1. **多倍奖励弹窗全屏落钱动效**（Lottie 全屏覆盖层）；
2. **双轨 S 型钞票彩带加钱动效（方案 B）**（全 App 统一飞钱、3D 翻飞、星点拖尾、胶囊扫光、命中滚数字、广告后安全触发）。

---

## 一、需求规格（Demo 设计）

### 1. 多倍奖励弹窗全屏落钱
- **触发时机**：打开多倍奖励弹窗时自动播放，弹窗关闭/销毁时取消释放。
- **展示要求**：
  - 弹窗窗口需设为沉浸全屏（`MATCH_PARENT × MATCH_PARENT`，非 floating 悬浮框），确保钞票从屏幕最顶部自然飘落到底部出屏，不被卡片高度裁切；
  - `LottieAnimationView` 铺满全屏（`scaleType="centerCrop"`、`loop=true`），必须设置 `clickable="false"`、`focusable="false"`，不拦截弹窗内按钮点击。

### 2. 加钱动效：双轨 S 型钞票彩带（方案 B）
- **起飞轨迹**：
  - 根据起点（进度圈 / 任务图标，不可见时自动回退至屏幕中右侧）与终点（钱包图标 / 余额栏）的法向量自动构造**上下两条交错的三次贝塞尔 S 型彩带轨迹**，适配对角线（播放页）和近纵向（For You / 任务页）两种布局。
- **钞票视觉与两档力度**：
  - 使用 4 角度弯曲钞票位图轮换，飞行中叠加 3D 水平翻转（`cos` 缩放并限制最小绝对值 `0.2` 防止纸片消失）、自转、中段放大（`0.52 → 1.20 → 0.58`），仅在最后 12% 行程淡出；
  - 飞行路径伴随金色星点粒子拖尾，命中终点时爆开 3 颗星点；
  - 起点上方同步上浮带深色描边的金色 `+金额` 飘字；
  - **两档强度**：小额奖励（看剧进度、普通插屏、气泡任务）发 **10 张**；大额奖励（激励广告、多倍奖励、欢迎奖）发 **18 张**。
- **目标钱包反馈**：
  - 首批钞票命中时，给金额胶囊播放**斜向金色扫光**（基于 `ViewOverlay`，无需改动布局 XML）；
  - 每波命中（节流 75ms）触发钱包图标与余额文本的**弹性缩放连击**；
  - **余额数字滚动**与首批钞票命中同步启动，而非提前跳变。

### 3. 广告后触发时序规范（关键）
- **严格约束**：必须在**广告完全关闭且目标页面回到前台 `RESUMED` 状态**后再起飞，避免在广告页关闭过渡期间被遮挡或提前消耗。
- **安全机制**：
  1. 广告发奖回调后先将金额持久化落盘（防止强杀丢钱），但先不刷新 UI 余额；
  2. 生成一次性 `DemoPendingReward` 事件，前台页面通过 `repeatOnLifecycle(Lifecycle.State.RESUMED)` 监听并在收到后原子消费，再延迟 `60ms` 等窗口过渡稳定后启动飞钱；
  3. 仅当前可见页面能消费该事件，后台 Activity 或 ViewPager2 非当前 Tab 不会抢消费；
  4. 增加 3 秒兜底定时器：若用户在广告结束后立刻切后台导致无页面消费，3 秒后自动刷新 UI 余额。

---

## 二、Android Demo 结构参考（通用命名）

```text
com.example.demo.rewardanim/
├── DemoRewardRibbonView.kt      // 单层全屏 Canvas 覆盖层：双轨 S 曲线 + 3D 翻飞 + 星点 + 飘字
├── DemoWalletFeedback.kt        // 钱包弹性连击 + ViewOverlay 斜向金色扫光 Drawable
├── DemoRewardCoordinator.kt     // 一次性 StateFlow 事件 + RESUMED 安全消费 + 金额落盘与同步滚数字
└── DemoMultiRewardDialog.kt     // 全屏沉浸 DialogFragment + 顶层透传 Lottie 落钱层
```

### 核心调用方式（Demo 示例）

```kotlin
// 1. 广告看完发奖回调中触发（只落盘并发事件，不提前播动画）
DemoRewardCoordinator.dispatchReward(
    amount = rewardAmount,
    isLarge = true, // 激励广告大额 18 张；普通进度/小任务传 false（10 张）
)

// 2. 任意前台页面绑定（播放页 / For You / 首页 / 任务页 / 提现页）
DemoRewardCoordinator.bind(
    owner = viewLifecycleOwner,
    originProvider = { binding.rewardOriginView },   // 可为 null，自动回退屏幕中右侧
    targetIconProvider = { binding.walletIcon },
    capsuleProvider = { binding.walletCapsule },     // 承载斜向扫光
    amountTextProvider = { binding.tvBalance },      // 命中时同步弹性跳动
)

// 3. 页面余额统一监听滚动流（避免直接跳变）
DemoRewardCoordinator.displayBalance.observe(viewLifecycleOwner) { text ->
    binding.tvBalance.text = text
}
```

### 弹窗全屏落钱要点（Demo XML 结构）

```xml
<FrameLayout
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:background="#99000000">

    <!-- 居中弹窗卡片主体 -->
    <androidx.constraintlayout.widget.ConstraintLayout
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:layout_gravity="center" />

    <!-- 全屏落钱动效层：不拦截触摸 -->
    <com.airbnb.lottie.LottieAnimationView
        android:id="@+id/demo_lottie_rain"
        android:layout_width="match_parent"
        android:layout_height="match_parent"
        android:clickable="false"
        android:focusable="false"
        android:scaleType="centerCrop"
        app:lottie_autoPlay="true"
        app:lottie_fileName="demo_money_rain.json"
        app:lottie_loop="true" />
</FrameLayout>
```

---

## 三、本项目实际改动清单

### A. 多倍奖励弹窗全屏落钱动画
- **新增资源**：`app/src/main/assets/anim_falling_money.json`（全屏纸钞散落 Lottie JSON）
- **新增依赖**：
  - `gradle/libs.versions.toml`、`app/build.gradle.kts`：引入 `com.airbnb.android:lottie:6.6.6`
- **样式与弹窗改造**：
  - `app/src/main/res/values/themes.xml`：新增全屏沉浸透明弹窗主题 `FullScreenTransparentDialog`
  - `app/src/main/res/layout/dialog_luck_challenge.xml`：外层改为全屏 `FrameLayout`，叠加不拦截点击的 `lottie_falling_money`
  - `app/src/main/java/com/sphere/shortvideos/dialogs/LuckChallengeDialogFragment.kt`：切至全屏样式、`MATCH_PARENT` 沉浸窗口，并在 `onDestroyView` 释放动画

### B. 方案 B 双轨 S 型钞票彩带与全 App 接入
- **核心动效与调度**：
  - **新增** `app/src/main/java/com/sphere/shortvideos/view/MoneyRibbonAnimView.kt`：单层 `Canvas` 实现双轨 S 型彩带、3D 翻飞、星点拖尾与 `+金额` 飘字
  - **修改** `app/src/main/java/com/sphere/shortvideos/view/AnimViewHelper.kt`：新增 `playMoneyRibbonAnim` 与 `playWalletShineSweep`（胶囊斜向金色扫光）
  - **修改** `app/src/main/java/com/sphere/shortvideos/helper/HelperRewardShow.kt`：新增一次性 `FlyMoneyEvent`、`prepareMoneyRoll` / `commitFlyMoneyRoll` 与基于 `RESUMED` 状态的 `observeFlyMoney`，确保看完广告回到前台才播动画并同步滚数字
- **播放页 & For You（Pangle + 自有剧双端）**：
  - `app/src/main/java/com/sphere/shortvideos/activity/PangleDramaPlayActivity.kt`：替换旧飞钱为方案 B（进度圈 → 左上角金额胶囊）
  - `app/src/main/java/com/sphere/shortvideos/activity/OwnDramaPlayActivity.kt`：补齐自有剧播放页飞钱监听（进度圈 → 左上角金额胶囊）
  - `app/src/main/java/com/sphere/shortvideos/fragment/PangleVideoContainerFragment.kt`：替换旧飞钱为方案 B（进度圈 → 顶部余额条）
  - `app/src/main/java/com/sphere/shortvideos/fragment/OwnForYouFragment.kt`：补齐自有剧 For You 飞钱监听（进度圈 → 顶部余额条）
- **任务页与其余主页面**：
  - `app/src/main/java/com/sphere/shortvideos/fragment/TaskFragment.kt`：气泡/看广告/看剧时长/7 日签到领奖改为广告结束后 `withResumed` 播方案 B，并监听全局飞钱
  - `app/src/main/java/com/sphere/shortvideos/dialogs/TaskInfoDialogFragment.kt`：任务弹窗领奖改为 `withResumed` 播方案 B 飞向进度条图标
  - `app/src/main/java/com/sphere/shortvideos/fragment/HomeFragment.kt`、`ProfileFragment.kt`、`WithdrawFragment.kt`：切为监听 `curGetMoneyAnimLiveData` 平滑滚数字，并接入 `observeFlyMoney` 响应全局领奖
