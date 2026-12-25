# C164 与 C155 激励广告差异

分析日期：2026-11-11。按用户第一张截图为 C164、第二张为 C155 进行对比。

代码范围：C164 为本地 `DramaNow 2`，C155 为本地 `SphereM`。本次只分析和记录，没有修改业务代码。当前代码、本地默认配置，不代表 2026-11-05 至 2026-11-08 实际上线版本和生效配置；以下将确定的代码差异与待验证原因分开说明。

## 1. 截图反映的是广告结构差异

| 阶段均值 | C164 | C155 | 差异 |
| --- | ---: | ---: | --- |
| 人均 PV | 8.79 | 5.99 | 需确认该指标包含哪些广告类型 |
| 人均 PV—RV | 2.41 | 1.71 | C155 少 0.70，低 29.05% |
| 人均 PV—INT | 1.17 | 4.29 | C155 为 C164 的 3.67 倍 |
| RV + INT | 3.58 | 6.00 | 在分母一致的前提下，C155 两类合计更高 |
| RV 占 RV + INT 比例 | 67.3% | 28.5% | C155 明显偏向插屏 |

这些数字支持优先调查广告类型分流，但不能证明减少的 0.70 次 RV 都转为了 INT。

如果“人均 PV”是总广告 PV，则 C164 有 5.21 未落入截图的 RV、INT 两行；C155 两行合计与总数接近，差 0.01 可由四舍五入产生。需核对总数和分类规则，不能直接把 C164 的差额认定为开屏。截图底部自动生成的“总和”也不适合作为广告总 PV 使用。

## 2. 第一优先级：普通领奖弹窗的路径不同

| 用户动作 | C164 | C155 默认 `pop_ad_logic=0` |
| --- | --- | --- |
| 点击主按钮 | 普通领取，调用 RV 入口，基础奖励 | 双倍领取，调用 RV 入口，基础奖励的 2 倍 |
| 点击普通领取 | 没有单独的普通领取入口 | 调用带频控的 INT 入口，发基础奖励 |
| 关闭弹窗 | 带频控的 INT 入口 | 带频控的 INT 入口 |

C164 将主动领取集中到 `dn_video_rv`；C155 默认让用户在 `dlmsf_video_rv` 和 `dlmsf_video_int` 之间选择。这是明确的产品路径差异，可能降低普通领奖中进入 RV 的比例，实际影响需结合按钮点击数确认。

C155 已有远程配置 `Withdrawal_action.pop_ad_logic`：

- 默认值为 `0`。
- 为 `1` 时，普通领奖隐藏普通领取按钮，主按钮变成领取基础奖励并调用 RV。
- 需要核查统计期间该配置的实际值；若已经为 `1`，不能继续用默认双入口解释线上差距。

代码依据：

- [C155 普通领奖按钮和奖励倍数](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/dialogs/NormalCongratulateDialogFragment.kt:55)
- [C155 普通领奖广告路径](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/HelperRewardShow.kt:240)
- [C155 配置默认值](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/withdraw/WithdrawalActionDefault.kt:26)
- [C155 远程配置读取](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/withdraw/WithdrawalActionHelper.kt:34)
- [C164 普通领奖广告路径](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/helper/earn/DramaHelperRewardShow.kt:233>)

## 3. 第二优先级：RV 入口最终选广告的策略不同

C155 的 `dlmsf_sencebid=true` 时，RV 候选池包含激励和插屏广告位缓存，以 `bidEcpm` 比较选择。即使存在激励缓存，也可能选中插屏。在常规广告类型配置下，这次展示应按实际类型归入 INT，而业务场景仍可能是 `dlmsf_video_rv` 等 RV 场景。

C164 在 RV 广告位有可用缓存时优先展示该位；只有没有 RV 缓存且 `isSwitchIntAd` 开启时，才使用插屏兜底。其广告源比价不等同于 C155 将 RV 和 INT 广告位放在一起比价。这里“RV 广告位展示激励”仍以线上广告项正确配置为前提。

C155 也支持无 RV 缓存时用 INT 兜底，但与“有 RV 缓存时仍允许 INT 竞争”需要分开统计。

重要限制：C155 当前生效的本地默认 JSON 没有开启 `dlmsf_sencebid`，解析默认是 `false`。文件中的测试样例虽然含 `true`，但当前默认值表达式并未选用该测试样例。不能据此断言线上已开启。应取对应渠道广告配置和实验分组。

代码依据：

- [C155 开关解析](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdUtils.kt:53)
- [C155 RV 展示与插屏兜底](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdUtils.kt:136)
- [C155 RV 候选池和比价](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdUtils.kt:268)
- [C155 当前本地默认值入口](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/GlobalConstants.kt:23)
- [C164 优先展示 RV 缓存](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/AdHelper.kt:193>)

## 4. 主要场景两边都有

表中 RV、INT 指业务调用入口，最终素材类型还取决于配置、比价和兜底。

| 业务场景 | C164 | C155 | 判断 |
| --- | --- | --- | --- |
| 普通领奖 | `dn_video_rv` | `dlmsf_video_rv`、默认另有 `dlmsf_video_int` | 最值得先拆数 |
| 转盘倍数领奖 | `dn_wheel_rv` | `dlmsf_wheel_rv` | 两边都有 |
| 转盘普通领取 | `dn_wheel_int` | `pop_ad_logic=1` 时提供 `dlmsf_wheel_int` | 默认模式下，反而是 C164 多一条 INT 路径 |
| 任务页、任务进度弹窗看广告 | `dn_task_rv` | `dlmsf_task_rv` | 两边都有 |
| 提现进度跳过等待 | `dn_withdraw_skip_rv` | `dlmsf_withdraw_skip_rv` | 两边都有 |
| 提现插队 | `dn_withdraw_cut_in_rv` | `dlmsf_withdraw_cut_in_rv` | 两边都有 |
| 短剧章节广告解锁 | `dn_switch_int` | `dlmsf_switch_int` | 两边调用 INT 入口，不属于独有 RV 场景 |

转盘差异说明不能概括为“164 所有领奖都走激励”。`pop_ad_logic=1` 既改变普通领奖，也会在 C155 转盘提供普通领取，评估时要看两个弹窗的合计结果。

提现跳过等待还有结果处理差异：C155 要求回调奖励成功后进入下一阶段，失败则恢复原进度；C164 在广告关闭回调直接进入下一阶段，没有根据 `rewarded` 分支。它影响用户后续体验，但本身不证明首次展示次数不同。

两边生产配置中的基础进度都是每轮 15 秒、三轮一个弹窗节点，默认 `ad_interval` 都为 `[2,4,2,1]`，用于决定普通领奖与转盘的分布。因此目前没有证据说明 C155 因基础定时周期更长而少 RV。真实弹窗次数还取决于用户有效停留、计时暂停、弹窗调度和线上奖励配置。

补充代码：

- [C155 任务广告入口](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/view/ViewKtx.kt:83)
- [C164 任务广告入口](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/main/ui/TaskFragment.kt:100>)
- [C155 提现跳过等待](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/dialogs/withdraw/WithdrawApplyTransitionDialogFragment.kt:206)
- [C164 提现跳过等待](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/dialog/appli/DramaWithdrawalApplicationAnimDialogFragment.kt:72>)

## 5. 条件性因素：C155 多一层行为风控

C155 的 `isAdLimit()` 除设备和数盟检查，还调用行为检查。开启 `ui.behavior` 后，短时间展示、过快关闭、累计或次数条件可能阻止加载和展示。C164 对应入口只有数盟和设备检查，没有相同的行为门槛。

这需要看线上配置和 `risk_chance`、`ad_impression_fail(reason=risk_limit)` 才能确认影响。不能仅凭存在这段代码判断它就是当前主因，也不建议在没有命中数据时直接关闭。

- [C155 行为风控](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/risk/RiskHelper.kt:80)
- [C164 广告风控](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/helper/earn/risk/DramaRiskHelper.kt:49>)

## 6. 数据怎么拆，才能定位这 0.70 次 RV

先固定同一时间段、渠道、国家、应用版本、用户口径及配置分组，再按业务场景拆下面的漏斗：

1. 场景曝光 UV/PV，例如 `money_pop`，并计算每活跃用户的曝光次数。
2. 各按钮点击 UV/PV：RV 领取、普通领取、关闭。
3. RV 请求入口调用次数和可用缓存；最终选中 RV 还是 INT。
4. 实际展示成功次数，按广告实际类型和广告源拆分。
5. 无缓存、风控、SDK 展示失败次数。
6. 奖励完成次数，以及该场景的人均收入。

普通领奖优先对照 `dn_video_rv`、`dlmsf_video_rv`，同时加入 `dlmsf_video_int`，不能只对比带 `_rv` 后缀的广告位。

判断方式：

- 场景曝光就低：查进入播放的比例、有效停留、弹窗调度与线上周期。
- 曝光接近，但 RV 按钮点击少：查普通领取分流、奖励和弹窗表达。
- RV 调用接近，但实际 RV 少、INT 多：查跨场景比价和无缓存兜底。
- RV 调用接近，两种实际展示都少：查填充、缓存、风控与展示失败。

统计需要注意：

- C155 收入事件中的场景字段是 `hadamard`，格式字段是 `neva`；C164 对应为 `york`、`nco`。
- 两包常见插屏类型字符串分别为 `interstitial`、`inter`，需在 BI 中统一映射。不能只按场景名包含 `_rv` 认定素材是激励。
- C155 `ds_ad_impression` 在调用 SDK 展示之后立即发出，不保证实际展示成功。不能未经校验就与 C164 的展示成功事件直接当作同一口径；应核实截图 PV 所用事件，并统一到同一定义。
- 当前没有线上分场景报表、配置快照和截图对应构建，暂时无法给出每个原因对 0.70 次差距的贡献比例。

代码依据：

- [C155 广告格式和场景上报](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/RevenueHelper.kt:42)
- [C164 广告格式和场景上报](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/DramaAdRevenueReporter.kt:185>)
- [C155 展示调用事件位置](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdHolder.kt:107)
- [C164 展示成功事件定义](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/BaseDramaAdmob.kt:89>)
