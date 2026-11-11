# C164 / C155 广告预加载与加载细节对比

分析日期：2026-11-11。C164 指本地 `DramaNow 2`，C155 指本地 `SphereM`。只新增分析文档，没有修改业务代码。

范围：应用层开屏、插屏、激励的加载调度、缓存、比价和补库存，不把聚合 SDK 内部缓存等同于应用层缓存。以下结论来自当前源码，未运行设备广告实验，也没有统计期间线上配置快照。

## 1. 主要结论

1. C164 开启 `dn_flag=1` 时按广告源分组并行加载，每个源各保留一份缓存；C155 是主队列和可选的 `dlmsf_scene_bid` 队列分别加载，每条队列内部串行，成功一项就停止。相同广告项列表不代表相同加载行为。
2. C164 在准备展示开屏前已经发起 RV / INT 预加载；C155 的启动等待链路在开屏关闭或等待超时后才发起，首轮库存准备较晚。两边展示过程中都会补当前被消耗的队列。
3. C155 存在明确的配置字段复用问题：展示会改写 `position.aliasName`，而重新解析广告配置又拿这个值查 JSON。展示之后若有效广告 JSON 改变，可能把已展示过的主广告位及其附加队列的请求列表清空。
4. C164 的缓存检查包含有效期和部分 SDK 的 ready 状态；C155 的“有缓存”和比价只看列表，过期清理只在预加载入口执行。C155 可能把不可展示的库存当作可用库存。
5. C155 的失败退避调用已注释，配置中的 `fail_times`、`request_interval` 目前不实际阻止请求；C164 对 Pangle 特定失败累计后会暂停 20～60 秒再推进队列。

以上能够解释部分“请求、填充、展示之间的转化差异”，不能仅凭源码推算人均 PV 或收入差额。

## 2. 串行、并行与库存数量

| 项目 | C155 | C164 |
| --- | --- | --- |
| 基础分组 | Launch / INT / RV，各一个主 Holder | Launch / INT / RV，各一个 Manager |
| 不同源如何加载 | 同一个 Holder 中按权重从高到低串行；成功即停 | `dn_flag=0` 时串行；`dn_flag=1` 时按 `source` 拆 Runner，各源独立发起 |
| 同源多个 ID | 在当前队列中逐个尝试 | 同一源的 Runner 内逐个尝试 |
| 附加库存 | `dlmsf_scene_bid` 内三个附加 Holder，可与主 Holder 同时加载 | 比价模式下每个配置源各一份库存 |
| 正常成功路径下的应用层库存 | 每条队列一份，同一广告位主队列与附加队列合计最多两份 | 瀑布模式一份；比价模式每个源一份，四个源可有四份 |
| 权重作用 | 决定队列请求顺序，最终价格相同时没有显式权重比较 | 决定请求顺序，源间比价还在价格、入库时间相同后比较权重 |

示例：配置 TopOn、Pangle、AdMob 三个源。

- C155 如果都放主列表，TopOn 成功后就不会请求后两个源；即使 TopOn 最终价格较低，也不会继续加载其他项来竞争。
- C155 把 Pangle 放到附加列表时，两个队列可分别加载；这仍然不是对每个源自动拆队列。
- C164 开启比价后，三个源均有机会独立加载。展示只比较当时已有的可用缓存，不等待所有源到齐。

注意：C155 的 `dlmsf_sencebid` 控制 INT 是否加入开屏 / RV 的展示候选池，不是附加队列的加载开关。只要附加列表非空，相应 `preload*()` 就会请求它。

依据：[155 串行加载](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdHolder.kt:126)、[155 两组队列](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdUtils.kt:187)、[164 分组和请求](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/AdPositionManager.kt:40>)。

## 3. 预加载时机与启动等待

| 场景 | C155 | C164 |
| --- | --- | --- |
| SDK 初始化 | Application 中启动 AdMob、TopOn、Pangle 初始化 | Application 中启动 AdMob、TopOn、Pangle、CloudX 初始化 |
| 首次开屏请求 | UMP 流程返回后先请求，再进入通知权限及广告等待 | UMP 流程返回后先请求，再进入权限及广告等待 |
| 等待已有开屏缓存 | 最早约 1.6 秒；最长约 15 秒 | 最早约 1 秒；debug 最长约 5 秒，release 分支约 15 秒 |
| 等待时再次检查加载 | 约每秒调用一次，Holder 阻止重复在途请求 | 约每 100ms 调用一次，Runner 阻止重复在途请求 |
| 启动时的 RV / INT 首轮加载 | 开屏关闭回调，或开屏等待结束后触发 | 开屏等待结束、实际展示开屏前触发；进入主页前再检查一次 |
| 主页、播放页、领奖、切集 | 均有补库存入口 | 均有补库存入口 |

冷启动且没有历史库存时，C164 可以利用开屏展示的时间准备首个 RV / INT；C155 在这条启动链路中会晚一个开屏展示时段。实际差多少取决于开屏是否展示、持续多久、其他页面是否已存在及请求耗时。

C155 首次启动还有 `RiskHelper.isDoLimit()` 分支：即使开屏有缓存，也可能等待到接近结束后跳过，不能把所有“有填充但无开屏展示”都归因为加载失败。

依据：[155 启动等待](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/vm/LoadingViewModel.kt:38)、[164 启动等待](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/guide/DramaGuideActivity.kt:282>)、[164 debug / release 等待长度](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/guide/GuideViewModel.kt:16>)。

## 4. 缓存有效性与展示后补库存

| 项目 | C155 | C164 |
| --- | --- | --- |
| “有缓存”判断 | `cacheList.isNotEmpty()` | 调用 `admobEnable()`，检查对象、有效期、适用 SDK 的 ready |
| 比价时校验 | 直接取第一份缓存，没有过期过滤 | 每个候选调用 `admobEnable()` |
| 展示前校验 | Holder 没有再次校验有效期；Pangle Controller 另查 `isReady`，TopOn 没有对应统一检查 | `showMix()` 再查 `admobEnable()` |
| 过期清理 | 仅 `preloadIfCan()`，每次检查列表第一项 | 查库存、加载和展示入口会校验并清空无效对象 |
| 缓存时间字段 | `gqqvwedz`，按秒转毫秒；为 0 时永不过期 | `ywekb`，按秒转毫秒；为 0 时不满足缓存有效条件 |
| 消耗与补库存 | 调用展示前从列表移除，调用 SDK 展示后立即补当前 Holder | 通常在展示成功回调清空当前缓存，由场景的 `admobShowing` 触发补库 |
| RV 关闭后 | 再检查 RV / INT 库存 | 再检查 RV / INT 库存 |
| 点击时完全无缓存 | RV 本次直接结束并安排补库 | RV 本次直接结束并安排补库 |

因此不能说 C155 “等广告关闭才加载下一条”：它已在调用展示后补当前 Holder。启动时其他广告类型的首轮预加载，和展示后补当前类型，是两件不同的事。

也不能把配置字段 `timeout` 理解成请求超时。C155 的 `adBean.timeout` 实际控制缓存寿命，加载成功后才开始计算。

依据：[155 缓存与补库](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdHolder.kt:35)、[155 有效期](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/BaseController.kt:59)、[164 库存校验](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/BaseDramaAdmob.kt:40>)、[164 展示校验](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/DramaAdmob.kt:691>)。

## 5. 失败重试、超时与前后台

| 项目 | C155 | C164 |
| --- | --- | --- |
| 单项失败 | 立即尝试队列下一项 | 通常立即推进同一 Runner 的下一项 |
| 整轮失败后自动重试 | 非主开屏 Holder 随机 2～6 秒，届时在前台才重试 | 安装失败监听后，RV / INT 随机 3～5 秒，届时在前台才重试 |
| 主开屏整轮失败 | 不走上述自动重试，启动等待轮询会再次请求 | 启动等待轮询会再次请求；部分格式还有首轮失败后立即再跑一轮 |
| Pangle 连续无填充 | 没有相同的错误码累计退避 | 20005 / 20006 累计到开屏 10、INT 20、RV 30 次后，先等 20～60 秒再推进；成功清零，其他错误使计数递减 |
| 配置失败次数 / 间隔 | 记录了配置和失败次数，但实际拦截调用已注释 | 没有这套同构配置，使用上述监听及 Pangle 分支 |
| 加载状态卡住 | 4 分钟内阻止重入，超过后下次调用可重新加载 | `doing=true` 时直接返回，没有同等的应用层超时恢复 |
| AdMob 请求参数 | `AdRequest.Builder().build()`，未显式设置 HTTP 超时 | 开屏 / 插屏 / 激励显式设 30000ms；激励用 `AdManagerAdRequest` |
| TopOn 开屏超时参数 | 构造时未显式指定 | 构造时传 10000ms |
| 后台 | 手动预加载入口不统一禁止后台；失败后定时重试检查前台状态 | 手动预加载入口不统一禁止后台；失败后定时重试检查前台状态 |

三个容易误判的细节：

- C164 的 `loadCount=2` 不是缓存两条广告，是失败处理的轮次参数。部分开屏 / 插屏分支在 `loadCount==1` 且整轮耗尽时会立即用 2 再请求，不能理解为所有类型都固定请求两轮。
- C155 的附加开屏是 `SceneBidPosition`，不等于 `LaunchPosition`，因此整轮失败后也会进入非主开屏的自动重试分支。
- C155 的 4 分钟恢复没有请求代次隔离。如果旧请求晚到成功，新旧请求可能都入库；“正常一份缓存”并非严格容量上限。C164 缺少相同恢复，反过来存在无回调时长期停留在 `doing` 的风险。两者均需通过超时和晚回调场景验证，不能称任一方全面更稳。

依据：[155 退避调用被注释](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdHolder.kt:50)、[164 整轮失败处理](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/BaseDramaAdmob.kt:148>)、[164 失败重试监听](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/AdHelper.kt:105>)、[164 Pangle 退避](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/DramaAdmob.kt:342>)、[164 AdMob 请求参数](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/DramaAdmob.kt:543>)。

## 6. 广告源就绪、比价和风控

两边对 AdMob 的初始化判断都是 initialization status 的 adapter map 非空，并非等待所有 adapter 均初始化完成。C155 对未就绪的 AdMob 直接跳过该项，不产生 Controller 的 `ad_request`；C164 会记录 `admob_not_initialized` 的加载失败再推进，没有对应的请求事件。这会影响请求与失败事件的比例。

C155 虽记录 `isInitPAGSuccess`，加载入口没有使用它；TopOn 和 Pangle 在就绪判断中直接返回 true。C164 也没有统一等待 TopOn / Pangle 初始化成功，但单独校验 CloudX 是否初始化。两边 SDK 初始化完成回调都没有统一触发全部广告补库，初始化时序仍依赖启动轮询及后续页面调用。

| 比价项 | C155 | C164 |
| --- | --- | --- |
| AdMob 加载时价格 | `AdmobFullAd` 未写入 `cachedBidEcpm`，维持默认 0 | 尝试用本地反射适配器取加载时价格，失败视为未知 |
| TopOn 价格 | publisherRevenue，否则 ecpm / 1000；可在取价时补读 | 另有本地反射取价兜底 |
| Pangle 价格 | revenue，否则 cpm / 1000 | 类似，但显式筛选有限正值 |
| 价格相同 | 只比较价格，没有显式 FIFO / 权重规则 | 优先较早入库，再比较权重 |
| 特殊规则 | 没有对应规则 | TopOn 内 AdMob 广告无有效价格时，有优先选择特例 |
| RV 与 INT 竞争 | 开启 `dlmsf_sencebid` 后，RV 即使有缓存也可能让 INT 获胜；开屏也可选 INT | RV 有缓存时先用 RV 广告位，只在无缓存且开关开启时用 INT 兜底 |

两边取到的 publisherRevenue / revenue 及归一化值实际按单次展示收入比较，不能因为字段叫 `bidEcpm` 就再随意乘除 1000。

C155 每个 Holder 的预加载入口均检查风控，且包含行为风控；C164 的 `preLoadRVAndIntAd()` 检查设备等风控，但 `requestMix()` 本身没有统一加载风控检查，开屏等直接请求路径与 C155 不同。是否影响线上，需要看生效风控配置和命中事件。

依据：[155 广告源检查](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdHolder.kt:172)、[155 AdMob Controller](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/BaseController.kt:137)、[164 取价与请求](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/DramaAdmob.kt:181>)、[164 比价特例](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/AdPositionManager.kt:94>)、[164 同价排序](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/admob/AdBidSelector.kt:10>)。

## 7. 优先核查：展示后配置更新可能停止补库存

C155 的路径如下：

1. 启动时用 `LaunchPosition.aliasName == "dlmsf_launch"` 读取 JSON，得到广告列表。
2. 主开屏展示时，`AdHolder.showFullAd()` 把同一对象的 aliasName 改为场景 `"dlmsf_launch_cold"`。
3. 远程广告 JSON 更新或 Adjust 归因导致渠道广告 JSON 改变，再次进入 `AdUtils.initData()`。
4. 解析使用 `LaunchPosition.aliasName`，实际查 `"dlmsf_launch_cold"`；正常 JSON 只有 `"dlmsf_launch"`，因此得到空列表。
5. `initHolder(emptyList())` 清空原请求列表。已有缓存可能暂时还能展示，但用完后 `preloadIfCan()` 因列表空直接返回。

RV、INT 主 Holder 也复用同一类字段；主字段被改写后，相应附加列表解析也会用错 key。只展示附加 Holder 时，改的是它自己的 `SceneBidPosition.aliasName`，不一定触发主字段问题。

必要条件是：主 Holder 展示改过 aliasName，而且后续有效 JSON 与 `lastAdJson` 不同。相同 JSON 会被提前返回，不能称“每次 fetch 都会清空”。配置不改变时也不能用此原因解释库存不足。

C164 用固定的 `"dn_launch"` / `"dn_rv"` / `"dn_int"` 读取配置，展示场景另放在 `mAdPosId`，没有这条字段复用路径。

另外，两边更新配置都没有把所有旧缓存和旧在途请求统一取消或隔离，可能短暂使用旧广告项。C164 在源分组模式下会限制展示候选为当前有效源；C155 不按新列表重新过滤旧库存。

依据：[155 改写字段](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdHolder.kt:108)、[155 用可变字段解析配置](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdUtils.kt:53)、[155 清空请求列表](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/ad/AdHolder.kt:39)、[155 归因后更新配置](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/FbAndAdjustHelper.kt:58)、[164 固定配置键](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/firebase/DramaFirebase.kt:509>)。

## 8. 默认配置和依赖版本不能直接当线上事实

| 项目 | C155 当前本地回退配置 | C164 当前 debug 回退配置 |
| --- | --- | --- |
| 配置广告源 | 三类广告各一个 AdMob 测试项 | 三类广告各有 AdMob / TopOn / Pangle / CloudX |
| 源间并行 | 没有附加列表时只有主队列 | `dn_flag=1`，按源并行 |
| RV 无库存 INT 兜底 | false | true |
| 主 / 附加队列 | 附加列表缺失；文件中另有未被默认表达式选用的测试样例 | 当前按源分组 |

C164 的 release 回退另有配置，`dn_flag=0`，每类只有一个 AdMob 项。C155 和 C164 都可能使用已激活的远程配置覆盖本地回退，因此上述四源与单源差异不能直接套到线上。

两边还按归因选择不同远程键：C155 有 mtg / fb / tt 分支；C164 有 mtg / tt，fb 当前走默认键。比较时必须拿同渠道实际下发 JSON。

依赖声明也不同：C155 TopOn core 为 6.6.22.3、Pangle 聚合 SDK 为 8.4.6.1；C164 分别为 6.5.73.4、8.2.6.1，另接 CloudX 4.7.0。C155 显式强制 AdMob 25.4.0；C164 主声明为 25.3.0，但其他 adapter 可能影响最终解析版本。此处未执行依赖解析，不能把声明差异直接解释为某方填充更好。

依据：[155 默认配置](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/GlobalConstants.kt:23)、[164 两套默认配置](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/firebase/DefaultConfigure.kt:7>)、[155 渠道配置选择](/Users/jxx/AndroidStudioProjects/网赚短剧/SphereM/app/src/main/java/com/sphere/shortvideos/helper/RemoteConfHelper.kt:73)、[164 渠道配置选择](</Users/jxx/AndroidStudioProjects/网赚短剧/DramaNow 2/app/src/main/java/com/qualitysnacks/shorty/onions/firebase/DramaFirebase.kt:487>)。

## 9. 如何用数据确认影响

建议按以下顺序排查：

1. 检查展示后发生渠道归因 / 配置变化时，C155 是否出现请求列表为空、请求量持续中断。优先验证第 7 节的确定代码路径。
2. 核对线上 JSON：164 是否开启按源并行，155 是否配置附加队列；记录每类广告各源的在途数、有效缓存数和首个有效缓存到达时间。
3. 比较冷启动进入主页时 RV / INT 库存率，以及用户第一次点击领奖时无库存比例，检验预加载时机差异。
4. 对照过期、SDK notready、SDK show_failed，区分“列表有对象”与“真正能展示”。
5. 比较按广告源拆分的请求、成功、无填充、失败重试间隔与实际展示，确认请求增加是否换来了有效库存。
6. 按实际广告类型拆 RV / INT，避免把跨场景比价或插屏兜底误判为 RV 加载失败。

埋点不能直接对名相除：C155 加载成功事件是 `ad_return`，失败是 `ad_return_fail`；C164 对应为 `ad_fill` / `ad_fill_fail`。C164 的 AdMob RV 失败分支没有调用 `adLoadFailedEvent()`，只推进队列，不能用它的失败事件直接计算完整 RV 失败率。

C155 的 `ds_ad_impression` 在调用 SDK 展示后立即记录；C164 的 `dn_ad_impression` 通常在展示成功回调记录。比较填充到展示转化前，应统一成实际展示成功或一致的收入回调口径。C155 已有 `return_time`，但这是单项成功请求耗时，不包含前面失败项耗时和重试等待，不能直接当整轮等待时间。
