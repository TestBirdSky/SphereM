# 网赚短剧 Android 开发规范（二）：剧源接入指南（微光自有剧 + Pangle 短剧）

> **参考基准**：`SphereM` 源码实现  
> **说明**：微光接口的域名、密钥、路径及 Header/字段名均按**项目独立混淆**，本文档只写**原接口编号与原字段语义**，具体映射以各项目后端文档为准；Pangle（`PSSDK`）为固定 SDK 接口。

---

## 一、双剧源分流规则（`OWN` vs `PANGLE`）

首次冷启在 `App.onCreate()` 根据系统 `Locale` 判定剧源并写入 MMKV 锁死，后续不再切换：
- **走 Pangle（`PANGLE`）**：系统语言属于 `pt / id / in / th / es` 或国家属于 `BR / PT / ID / TH / ES`。
- **走微光自有剧（`OWN`）**：其余全部地区/语言。
- **本地数据隔离**：Room 共用历史表与收藏表，通过 `isPangle` 字段区分跳转 `PangleDramaPlayActivity` 还是 `OwnDramaPlayActivity`；已解锁集数表按 `dramaId` 共用。

---

## 二、微光（自有剧）接入说明

### 2.1 使用到的原接口与场景

| 原接口 | HTTP | 用途与调用场景 | 核心入参（原语义） | 核心出参（原语义） |
|---|---|---|---|---|
| **API1** | `GET` | **首页 `All` Tab 分页列表** | `page`、`pageSize`、`languages`、`includeFirstEpisode`、`includeTags`、可选 `dramaCodes` | 分页对象 + 剧集版本列表（封面、集数、简介、可选首集流） |
| **API2** | `GET` | **① 播放详情页拉全集播放流**<br>**② 链接过期/播放失败点重试刷新 URL** | 查法二选一：`dramaCode + language`（优先）或 `editionId`；`includePlayback`；可选受限签名（见下） | 剧集信息 + 全部分集列表 + 每集多清晰度主/备播放流 |
| **API7** | `GET` | **首页顶部分类 Tab** | `languages`、`includeDimensions=true`、`sources=["SELF_OWNED"]` | 有序标签码 + 多语言维度与标签树 |
| **API13** | `POST` | **① 首页 Banner**（资源位 `H_BANNER`）<br>**② ForYou 刷剧流 & 退出挽留**（资源位 `ForYou`） | `language`、`resourceCodes`、`page`、`pageSize`、`includeFirstEpisode`（ForYou 传 `true`）、`includeTags` | 按资源位分组的推荐剧分页列表 |
| **API14** | `POST` | **首页各标签 Tab 分页列表** | `language`、`dimensionCode`、`tagCode`、`page`、`pageSize`、`includeFirstEpisode`、`includeTags` | 分页对象 + 该标签下剧集列表 |

> **受限剧签名（API2 可选）**：`MD5(timestamp + packageName).hex().takeLast(7)`，其中 `timestamp` 必须与请求头时间戳一致。  
> **未提供的能力**：微光侧**无搜索、无解锁上报、无播放进度上报接口**；自有剧模式隐藏搜索入口，解锁与进度均存本地 Room。

### 2.2 公共请求头（原语义）

所有接口均通过 `OkHttpClient(followRedirects = false)` 发送，必带以下公共头（实际 Header 名按项目后端映射表配置）：

| 原语义 | 取值说明 |
|---|---|
| `AppVersion` | `BuildConfig.VERSION_NAME` |
| `PackageName` | **服务端按项目分配的应用标识**（切勿直接写死 `applicationId`） |
| `DeviceId` | `Settings.Secure.ANDROID_ID`（MMKV 缓存） |
| `DistinctId` | 本地持久化随机 UUID（埋点设备标识） |
| `RequestId` | 每次请求生成的随机 UUID |
| `DeviceType` | 固定 `"ANDROID"` |
| `CryptoVersion` | 固定 `"V2"` |
| `Timestamp` | 毫秒时间戳（`System.currentTimeMillis()`） |
| `Player`（可选） | 仅 API2 指定播放器时传 `"PANGLE"` |

### 2.3 响应解密与解析要点

1. **响应解密**：
   - 从响应头读取**加密密钥（`EncryptKey`）**，与本项目 `responseSecret` 拼接后做 **FNV32 + 末尾混洗**；
   - **关键坑**：混洗必须使用**有符号算术右移 `shr`**（不能用 `ushr`），结果取绝对值转 64 位 `Long`，按 **8 字节小端序（`LITTLE_ENDIAN`）** 构成掩码，与 Base64 解码后的 Body 逐字节 XOR，再按严格 UTF-8 解码。
2. **外层信封（原语义）**：`status`（`1` 表示成功）、`message`、`data`。
3. **空值清洗**：服务端存在 PHP 风格空值混用（空数组/空对象/空数字可能返回 `""`、`[]` 或 `null`），反序列化前必须先做递归 `normalize()` 归一化（数组空值转 `[]`，对象与数字空值转 `null`）；Gson 建议 ≥ `2.11`（`Strictness.STRICT`）。

### 2.4 播放引擎与业务挂接要点

- **播放器**：Media3 ExoPlayer **1.5.1**（`media3-exoplayer` + `media3-ui` + `media3-exoplayer-hls`），搭配 `ViewPager2` + `TextureView` 单实例复用；`format` 为 `hls/m3u8` 或 URL 以 `.m3u8` 结尾时显式设 `MimeTypes.APPLICATION_M3U8`。
- **选流与容错**：按“用户所选清晰度 → 高度降序 → 码率降序”展开 `primaryUrl` / `backupUrl`；`onPlayerError` 时自动切换下一条流，全部失败后提示重试，点击重试调 **API2** 刷新签名 URL 续播。
- **预加载**：使用 `DefaultPreloadManager`（`@UnstableApi`，锁定 1.5.1）仅预加载**下一集前 3000ms**（纯内存无磁盘缓存）；切页调用 `onPage + open` 期间需加 `switchingPage` 锁，防止弹窗回调误清预加载源。
- **业务挂接**：第 1 集流缺失时回退取剧信息的 `firstEpisodeStreams`；解锁插屏（展示时暂停播放并禁止滑页）、看剧时长奖励、70% 完播打点、返回挽留弹窗与 Pangle 保持一致。
- **配置与避坑**：
  - `AndroidManifest.xml` 开启 `android:usesCleartextTraffic="true"`（兼容 `http://` 流）；
  - ProGuard 保留微光模型类、`@SerializedName` 字段及 `Gson TypeToken`；
  - 热启判断 `isPrevPlayPage()` 记得同时包含自有剧播放页，避免看剧切后台回来误跳首页。

---

## 三、Pangle 短剧 SDK（`PSSDK`）固定接口与场景

> **依赖**：`com.bytedance.dramaverse:pssdk:2.1.0.1`（混淆保留 `-keep class com.bytedance.sdk.shortplay.** { *; }` 与 VOD 相关类）

### 3.1 使用到的全部固定接口清单

| 接口 | 调用位置（`SphereM` 参考） | 业务场景与作用 |
|---|---|---|
| `PSSDK.init(context, config, callback)` | `App.onCreate()` | 初始化短剧 SDK（配置 `appId`、`vodAppId`、`securityKey`、`licenseAssertPath`） |
| `PSSDK.setEligibleAudience(true)` | `App.onCreate()` | 声明受众合规（初始化后立即设置） |
| `PSSDK.setContentLanguages(list)` / `getContentLanguages()` | `App.onCreate()`、`HomeFragment` | 设置/读取内容语言白名单（`en / id / in / pt / th / es`） |
| `PSSDK.requestCategoryList(lang, listener)` | `HomeFragment` | 拉取首页顶部分类 Tab（拼接在固定 `Hot`、`New` Tab 之后） |
| `PSSDK.requestFeedList(params, listener)` | `DramaListViewModel`、`StreamViewModel` | ① 首页 **`Hot` Tab** 列表；② 底部 **ForYou 刷剧流**数据源 |
| `PSSDK.requestNewDrama(params, listener)` | `DramaListViewModel` | 首页 **`New` Tab** 新剧列表 |
| `PSSDK.requestFeedListByCategoryIds(params, listener)` | `DramaListViewModel` | 首页**各分类 Tab** 下短剧列表 |
| `PSSDK.requestPopularDrama(params, listener)` | `DramaRecommendPool` | 拉取 T-1 热门剧推荐池，供 **首页 Banner** 与 **详情页返回挽留弹窗** 共用 |
| `PSSDK.searchDrama(key, isFuzzy, page, size, listener)` | `SearchActivity` | 搜索页关键词模糊搜剧（仅 Pangle 模式开放搜索入口） |
| `PSSDK.createDetailFragment(shortPlay, config, listener)` | `PangleVideoContainerFragment`、`PangleDramaPlayActivity` | 创建播放器 Fragment：① ForYou 信息流单集试看（隐藏左上角关闭/标题）；② 全集播放详情页（接管解锁广告、播控、历史记录与看剧奖励） |
| `PSSDK.clearLocalCache()` | `ProfileFragment` | 个人中心「清理缓存」按钮 |

### 3.2 `PSSDK` 播放回调关键对接点（`ShortPlayDetailPageListener`）

| 回调方法 | 用途 |
|---|---|
| `showAdIfNeed(shortPlay, index, blockListener)` | 剧集解锁拦截点（可由业务自行控制插屏展示与解锁放行） |
| `onVideoPlayStateChanged(shortPlay, index, state)` | 监听 `PLAYBACK_STATE_PLAY` / `PLAYBACK_STATE_PAUSE`，驱动看剧时长奖励与保存播放进度 |
| `onVideoPlayCompleted(shortPlay, index)` / `onProgressChange(...)` | 统计 70% 完播打点、记录历史进度及试看结束跳全集 |
| `onPlayFailed(errorInfo)` | 播放失败上报与重试提示 |

---

## 四、微光 vs Pangle 能力对照速查

| 场景 | 微光（自有剧） | Pangle（`PSSDK`） |
|---|---|---|
| 首页 Banner | **API13** (`H_BANNER`) | `PSSDK.requestPopularDrama` |
| 首页分类 Tab | **API7** | `PSSDK.requestCategoryList` |
| 首页全部 / 热门 / 新剧 | **API1** | `requestFeedList` / `requestNewDrama` |
| 首页按分类/标签拉剧 | **API14** | `PSSDK.requestFeedListByCategoryIds` |
| ForYou 刷剧流 | **API13** (`ForYou`) | `PSSDK.requestFeedList` |
| 剧集播放页 | **API2** + Media3 ExoPlayer | `PSSDK.createDetailFragment` |
| 退出挽留推荐 | **API13** (`ForYou`) | `PSSDK.requestPopularDrama` |
| 搜索 | 暂无（隐藏入口） | `PSSDK.searchDrama` |
| 清缓存 | 无磁盘缓存 | `PSSDK.clearLocalCache` |
