# 164 / 155 通知差异对比

分析日期：2026-11-10。

- 164：本次提供的 `DramaNow 2`，当前源码版本名 1.3.8。
- 155：当前工作区 `SphereM`，当前源码版本名 1.1.4。
- 数据：用户截图中 2026-11-05 至 2026-11-08 的点击阶段均值。
- 结论依据：通知调用链、频控、布局资源、入口和埋点的静态对比。没有运行真机实验，也没有修改业务代码。

当前源码不一定等于上述日期的线上版本，尤其 155 的 `screen_on` 分类拆分仍是工作区未提交改动。归因前应匹配实际发布 APK、版本、人群和统计查询。

## 1. 差距集中在哪里

下表沿用截图的“阶段均值”，不将其解释为原始点击总次数或点击率。

| 场景 | 164 | 155 | 164 - 155 |
| --- | ---: | ---: | ---: |
| media | 1.09 | 0.79 | +0.30 |
| app_back | 1.04 | 0.42 | +0.62 |
| fixed | 0.48 | 0.14 | +0.34 |
| noti_1 | 0.37 | 0.18 | +0.19 |
| fcm | 0.22 | 0.08 | +0.14 |
| screen_on | 0.13 | 空白 | +0.13 |
| noti_2 | 0.08 | 0.07 | +0.01 |
| noti_3 | 0.06 | 0.06 | 0 |
| unlock | 0.05 | 0.16 | -0.11 |

如果各场景使用同一分母、空白按 0 处理，则合计为 3.52 对 1.90，差 1.62；`app_back + fixed + media` 的差值合计 1.26，约占净差距 78%。优先调查这三个场景。

没有分场景触发数据，无法计算可比的点击率，也无法仅凭总触发 PV 证明哪个发送策略更有效。

## 2. 退后台通知：最值得优先测试的时机差异

| 项目 | 164 | 155 |
| --- | --- | --- |
| 从进入后台到尝试发送 | 约 2.9～3.3 秒 | 生命周期等待 1 或 3 秒，再随机等待 6/15/26/36 秒，合计约 7～39 秒 |
| 场景发送间隔 | 通常 5 分钟；SamsungPeriod 分支 6 分钟 | 6 分钟 |
| 普通通知全局防碰撞 | 5 秒 | 20 秒 |
| 临发检查 | 屏幕交互状态等 | 屏幕交互状态，而且必须仍在后台 |
| 事件类型 | `app_back` | `noti_back` |

确定的是等待时间不同。合理推测：155 较晚发送时，用户可能已经锁屏、回到应用或转入其他任务，能产生点击的召回机会减少。但需要按实际发送时的屏幕状态和前后台状态验证，不能直接认定“3 秒一定最好”。

截图给两包都展示了 `app_back`，而当前 155 上报值为 `noti_back`，应先确认 BI 是否做过正确映射。

依据：[164 后台生命周期](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/app/DramaLifecycle.kt:119>)、[164 后台发送](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/nofification/DramaNewNotificationHelper.kt:179>)、[155 生命周期](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/AppLifecycleManager.kt:29)、[155 后台发送](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/notification/NotificationHelper.kt:468)。

## 3. 常驻通知：时间戳、样式和点击统计都有差异

155 在每次构建时设置 `when = 当前时间 - 24 小时`，并隐藏时间；164 没有这个回拨设置。这是优先检查通知位置和可见性的线索，不能仅凭源码断言一定被系统排到底部。应在同机、同系统、相同通知列表下验证。

样式也不相同：164 是浅色背景、紫色金额、黑色说明；155 是深紫背景、黄色金额、白色说明。两边都有当前余额和“Is Waiting In Your Wallet.”这类说明，不能说 164 多了一个独有的提现承诺。哪种更容易点击，需要实际截图和实验。

155 更新常驻通知时直接 `notify()`，没有使用 `NotifPeriodImpl` 里的 30 秒门槛；164 更新已有卡片通常检查 30 秒 / SamsungPeriod 60 秒间隔，允许强制更新。更新次数不能直接等于新增可见卡片次数。

点击统计存在一个具体风险：155 的 `LoadingActivity` 为 `singleTop`，点击解析只在初始化执行，没有处理 `onNewIntent`。如果启动页仍位于栈顶，此时再次点常驻通知，可能复用页面而不记录本次点击。164 显式处理了新 Intent 并重新解析。该风险需要重现后量化，不能据此认定 fixed 的全部差距都是漏报。

点击落地也不同：155 常驻通知进入钱包，164 进入推荐流。但点击事件在落地前记录，落地页不能直接解释第一次点击 PV；它可能影响后续观看与重复回访。

依据：[155 常驻构建与时间戳](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/notification/NotificationHelper.kt:430)、[164 常驻构建与更新](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/nofification/DramaNewNotificationHelper.kt:527>)、[155 点击解析](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/activity/LoadingActivity.kt:102)、[164 新 Intent 处理](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/guide/DramaGuideActivity.kt:258>)。

## 4. 媒体通知：164 有冷启动特例，155 存在文案配对问题

| 项目 | 164 | 155 |
| --- | --- | --- |
| 初始化尝试 | 约 2.5 秒后；三星在特定条件下等待退后台 | 类似 |
| 初始化频控特例 | 非三星初始化调用可绕过媒体发送间隔 | 仍检查持久化发送间隔 |
| 常规间隔 | 有权限通常 8 分钟，SamsungPeriod 10 分钟；无权限 1/3 分钟 | 有权限且已有媒体卡片时 10 分钟，否则 2 分钟 |
| 启动 / 亮屏媒体文案 | 标题与正文使用同一组配对资源 | 标题和正文分别随机，可能错配 |
| 普通场景调用顺序 | 先检查普通场景间隔，再尝试媒体通知 | 先尝试媒体通知，再检查普通场景间隔 |
| 常见媒体渠道设置 | 有权限时 DEFAULT | 应用外 MAX，应用内 DEFAULT |

这里有两类影响：164 的非三星冷启动更容易再次尝试发出媒体通知；155 可能在普通通知被频控挡住前，已经更新了媒体卡片。后者可能增加发送埋点，却没有增加同等数量的独立点击机会，需要看新增卡片与原卡片更新的占比。

155 的 `.random()` 是两次独立抽取，即使总文案列表已经按配对打乱，分别随机取出时依然可能不对应。这个问题只应定位到相应调用点，不能说所有普通通知都错配。

不能归因为“164 优先级更高”：从创建渠道的代码看，155 应用外的媒体渠道反而更高。也没有证据证明 155 的反射媒体样式失效；两边都有激活媒体会话、设置播放状态和点击 Intent，155 也有相应混淆保留规则。

依据：[164 初始化](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/nofification/DramaNewNotificationHelper.kt:132>)、[164 媒体发送](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/nofification/DramaNewNotificationHelper.kt:448>)、[155 初始化文案](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/notification/NotificationHelper.kt:193)、[155 通用发送顺序](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/notification/NotificationHelper.kt:481)、[155 媒体频控](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/notification/NotifPeriodImpl.kt:25)。

## 5. 当前在用的展示模板确实不同

这里比较的是新通知助手实际使用的模板，没有把旧版 A/B/C 布局当成当前差距的原因。

| 展示部分 | 164 | 155 |
| --- | --- | --- |
| 72dp 中间 / 悬浮布局 | 左侧 72dp 插图，右侧 16sp 标题，最多两行 | 左侧 14sp 单行标题与 13sp 正文，右侧 80dp 按钮区域 |
| 展开大布局 | 约 170dp，浅色插图背景、黑字 | 约 189dp，深紫图片背景、白字 |
| 展开按钮英文 | `START` | `START` |
| 按钮背景 | 静态资源 | v28+ 动图资源，低版本形状资源 |

155 单行标题更难完整容纳长标题，右侧按钮也占用文字空间；164 给标题两行和较大字号，可能更容易被扫读。但 164 同样有插图占宽，不能简单断言其总文字宽度一定更大。

动图是否在实际 SystemUI 内持续播放、展开内容是否裁剪、深浅色是否清晰，都需要真机验证。`START` 是双方共同点，换成 `WATCH` 可以单独实验，但不是当前点击差距的解释。

当前目录中的英语和印尼语通知文案也不完全相同，只能确认差异，不能从源码直接认定 164 文案效果更好。

依据：[164 中间布局](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/res/layout/notif_layout_mid.xml:1>)、[155 中间布局](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/res/layout/layout_notif_center.xml:1)、[164 实际模板绑定](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/nofification/DramaNewNotificationHelper.kt:405>)、[155 实际模板绑定](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/notification/NotificationHelper.kt:505)。

## 6. 为什么触发 PV 更多，点击仍可能更少

1. `all_noti_t` 反映发送调用链，不能证明用户实际看到了卡片。相同 ID 的多次发送会更新已有卡片，发送次数与独立可见卡片数不相等。
2. 两边口径并不完全一致。155 在 `notify()` 无异常返回后记媒体发送事件；164 媒体事件在 `notify()` 之前记录，后续失败也可能留下事件。不能把两者直接当成同一种成功展示统计。
3. 在本次核对的常驻通知链路中，双方都没有统一上报 fixed 的 `all_noti_t`。164 的 `NotifPeriodImpl.showEvent()` 只是记录频控时间，不是分析埋点。155 更新常驻更频繁，并不能直接解释其总触发埋点更高。
4. 两边普通定时通知均可能在前台发送。155 的 noti_3 首次等待 13 分钟，164 为 57 分钟；之后均为 79 分钟循环。更早触发可能改变前台发送占比，但占比必须用日志确认。
5. 155 有屏幕不交互且当地时间在 23:00～05:59 时的抑制逻辑；164 对应频控类没有该判断。这会改变发送人群与时段构成，不能只比较总量。

依据：[155 发送埋点](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/notification/NotificationHelper.kt:578)、[164 媒体埋点位置](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/nofification/DramaNewNotificationHelper.kt:492>)、[155 首次调度](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/notification/NotificationHelper.kt:299)、[164 首次调度](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/nofification/DramaNewNotificationHelper.kt:168>)。

## 7. 亮屏 / 解锁与其他点击入口

155 原先把亮屏与解锁都记成 `unlock`；当前未提交改动才拆出 `screen_on`。如果截图对应旧映射，应合并后比较：164 是 0.13 + 0.05 = 0.18，155 是 0.16，差 0.02。不能把空白直接解释为缺失 0.13 的召回能力。

实际逻辑也不同：155 没有媒体卡片时，亮屏优先尝试媒体通知；有卡片时等待 10 秒再尝试亮屏普通通知，期间收到解锁会取消共享任务。164 亮屏等待约 1 秒；亮屏尝试成功后，会在 1 分钟 / SamsungPeriod 5 分钟内抑制解锁分支，以减少重叠。最终是否发出仍受权限及全局频控约束。

155 普通 / 媒体点击使用 `NEW_TASK | CLEAR_TASK`，164 使用 `NEW_TASK | CLEAR_TOP`。155 会重新建立任务，可能影响返回体验及后续回访；双方点击事件都在启动入口、广告等待之前上报，所以不能把首次点击 PV 差距直接归因于短视频预加载或开屏耗时。

FCM 差距需要服务器发送量、送达量、国家、版本和 payload 数据。两边当前 data 消息均走各自通用通知方法，没有证据支持“164 的旧 BigPicture 模板或额外前台服务让它点击更高”。

## 8. 建议排查顺序

| 优先级 | 动作 | 要验证的问题 |
| --- | --- | --- |
| P0 | 对齐历史 APK 与查询；核实 `noti_back/app_back`、`screen_on/unlock` 映射 | 差距是否包含分类和版本偏差 |
| P0 | 复现启动页栈顶时再次点击常驻通知；补全新 Intent 统计并按通知实例去重 | fixed 是否漏记点击 |
| P0 | 统一发送尝试、无异常提交、失败、更新已有卡片的事件含义；补全 fixed 发送记录 | 触发 PV 是否可比 |
| P1 | 单独实验 app_back 约 3 秒与当前随机延迟，保持其他变量一致 | 召回时机是否解释最大差距 |
| P1 | 单独实验取消 fixed 的回拨时间戳，并拍摄同机通知列表 | 是否改善可见性与点击 |
| P1 | 修正媒体标题正文配对；核对首次发送频控与媒体卡片生命周期 | 媒体内容与新增点击机会是否改善 |
| P2 | 对比双行大标题与现有标题正文按钮布局；文案实验另行分组 | 标题可读性是否影响点击 |

每条通知建议贯穿同一个实例 ID，记录场景、版本、时间、前后台、屏幕状态、权限、实际渠道状态、新增还是更新、发送结果及点击入口。卡片更新时明确沿用还是更换实例 ID，避免将点击归给被覆盖的旧文案。

同时观察点击 PV / 活跃用户、点击 UV / 提交通知用户 UV、召回后的有效观看。按场景、国家、系统、权限、版本分层，再评估发送频次；仅增加发送量不足以证明召回效果改善。
