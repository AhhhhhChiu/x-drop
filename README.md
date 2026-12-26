# XDrop (Android)

面向 **X (Twitter)** 的纯原生 Android「**分享即静默落盘**」媒体直下小工具。**100% 零自建后端、零账号登录、零广告**——在 X 客户端点系统分享后 `< 50ms` 无感退回时间线继续刷推，后台自动提取最高画质视频（`.mp4`）或转码真动图（`GIF89a .gif`）直存系统相册。

## 为什么做它（痛点对比）

| 方案 | 操作链路 | 核心痛点 |
| :--- | :--- | :--- |
| **网页工具（如 GifNom）** | 复制链接 → 切浏览器 → 打开网页 → 粘贴 → 点下载（5 步） | 跨应用高频切换，打断刷推心流 |
| **PWA `share_target`** | X 点分享 → 拉起 WebAPK 前台窗口 → 等待加载转码 → 手动点保存 | 强制切屏接管前台；受浏览器沙箱限制无法静默落盘；受 CORS 限制无法解开 `t.co` 短链 |
| **XDrop（原生 Android）** | **X 点分享 → 选 XDrop（1 步完成）** | **零切屏打断**，自动解短链，后台静默直存相册，微信可直接当表情包发送 |

## 设计理念与 80/20 边界（KISS）

- **零打扰优先（Zero-UI Interruption）**：主使用路径不弹任何全屏界面。透明跳板 `Activity` 接单入队后立即销毁，状态反馈收口至一句轻量 Toast 与系统通知栏进度（后续可选适配 Android 16+ Live Updates / HyperOS 超级岛）。
- **克制的非目标（Out of Scope / Won't Do）**：
  - **不做 X 账号登录与锁推（Protected）抓取**：坚决不内嵌 WebView 抓取个人 Cookie 调用私有 GraphQL，彻底杜绝账号风控风险；仅处理公开推文（含公开 NSFW 内容）。
  - **不引入臃肿的 `FFmpegKit` 与视频剪辑台**：拒绝为简单转码塞入几十 MB 的全量 FFmpeg 动态库，不做复杂时间轴裁剪 UI，正式包体积目标控制在 `< 4 MB`。
  - **长视频不默认强转 GIF**：超过 10~15 秒的视频转 `.gif` 极易突破微信自定义表情体积上限（5~10 MB），仅对 X 动图（`tweet_video`）转真 `.gif`，普通长视频一律直存原画 `.mp4`。

## 核心工作流与架构设计

```mermaid
flowchart LR
    A["X 客户端点分享"] -->|"ACTION_SEND (text/plain)"| B["透明 ShareReceiverActivity"]
    B -->|"< 50ms 投递并 finish()"| C["WorkManager 加急任务"]
    C -->|"1. OkHttp 解 t.co 短链"| D["api.fxtwitter.com 提取元数据"]
    D -->|"type == video"| E["流式直下最高清 MP4"]
    D -->|"type == gif"| F["MediaCodec 抽帧 + 量化编码 GIF89a"]
    E -->|"免权限 Scoped Storage"| G["系统相册 Movies/XDrop"]
    F -->|"免权限 Scoped Storage"| H["系统相册 Pictures/XDrop"]
```

### 1. 系统分享拦截与短链还原（`ShareReceiverActivity`）

- 注册 `Intent.ACTION_SEND`（`mimeType="text/plain"`），主题采用 `Theme.Translucent.NoTitleBar` 并声明 `excludeFromRecents="true"`、`noHistory="true"`。
- 从分享文本中正则提取 `x.com` / `twitter.com` 的 `status/{id}`（同时识别 `/video/{index}` 多媒体序号）或 `https://t.co/...` 短链（在后台由 `OkHttp` 跟随 `301/302` 重定向还原真实推文 ID）。
- 校验存在合法链接后弹出轻提示并立即 `finish()`，全程不离开 X 时间线。

### 2. 免鉴权媒体元数据提取（`FxTwitterClient`）

- 纯客户端直连开源 FixTweet（FxEmbed）公共接口：
  `GET https://api.fxtwitter.com/{user}/status/{id}`
- 免 API Key、免 Cookie 直出 `tweet.media.all[]`，天然支持穿透引用推文（`quote`）与公开敏感标记推文。
- 对 `video.twimg.com` 候选源按「H.264 (`avc1`) 硬件兼容性 → 分辨率像素面积 → 码率」排序选取最优源；下载阶段不携带 Cookie 与 Referer，支持 `Range` 分片校验与断点续传。
- **自托管兜底**：设置页支持自定义解析 Endpoint（底层 `FxEmbed` 基于开源 Cloudflare Workers，若公共域名偶发限流可零成本切换私人 Worker）。

### 3. 视频与真 GIF 智能分流（`MediaDownloadWorker`）

X 服务端并不存储真正的 `.gif` 文件，所有动图均被转码为无音轨循环 H.264 `.mp4`（`tweet_video`）。若直接保存为 `.mp4`，发送到微信/QQ 会变成带播放按钮的小视频，**无法作为表情包直接发送或添加至自定义表情**。

因此后台 `WorkManager`（`setExpedited()` 加急任务）按媒体类型自动分流：

- **普通视频（`type == "video"`）**：`OkHttp` 流式直写 `MediaStore.Video.Media`（`Movies/XDrop/`），零转码、零画质损失。
- **动图（`type == "gif"` / `animated_gif`）**：先拉取体积很小的源 `tweet_video` MP4，通过 Android 原生硬件解码抽帧 + 轻量 NDK / 原生 GIF 编码器（按长边 `480~640px`、`12~15 fps`、`192~256 色` 调色板量化）生成标准循环 `GIF89a` 文件，写入 `MediaStore.Images.Media`（`Pictures/XDrop/`）。
- **免存储权限原子落盘**：基于 Android 10+ Scoped Storage `IS_PENDING = 1 -> 0` 机制，无需申请任何运行时存储权限；落盘后通知栏支持一键「查看」或「直接分享至微信」。

### 4. 极简控制台主页（`MainActivity`）

桌面图标打开为单页纯净控制台（Jetpack Compose）：
- 剪贴板 X 链接一键粘贴下载；
- 最近下载任务状态列表（支持失败重试与快捷分享）；
- GIF 导出画质档位（表情包紧凑档 / 高清档）与自定义解析域名配置。

## 技术栈选型

- **基础平台**：Kotlin `2.1` · JDK `17` · AGP `8.7+` · `minSdk 29`（Android 10）/ `targetSdk 35`（Android 15）
- **UI 框架**：Jetpack Compose（Material 3）
- **网络与调度**：OkHttp `4.12` · WorkManager `2.10`（Expedited Work） · Kotlinx Serialization `1.7` · Preferences DataStore
- **媒体解码与 GIF 编码**：Android 原生 `MediaExtractor` / `MediaCodec` / `MediaMetadataRetriever` + 轻量 C++/Kotlin GIF LZW 量化编码器

## 迭代路线图（Roadmap）

- [ ] **Phase 1 — 分享直下 MP4 最小闭环（MVP）**
  - 透明 `ShareReceiverActivity` + 分享文本/短链解析
  - `FxTwitterClient` 元数据提取与最优 `video.twimg.com` 源筛选
  - `WorkManager` 加急下载、`MediaStore` 免权限落盘与通知栏进度/快捷分享
- [ ] **Phase 2 — 端侧真 GIF 表情包转码**
  - `type == "gif"` 自动抽帧、像素预算缩放与调色板量化编码 `GIF89a`
  - 微信发送表情包兼容性与文件体积上限（`< 5 MB`）实机验证
- [ ] **Phase 3 — 极简控制台与体验打磨**
  - 单页最近下载历史、剪贴板快捷识别与自定义 FxEmbed 域名设置
  - R8 资源收缩与正式签名构建
  - （可选）Android 16+ Live Updates / 小米 HyperOS 4 超级岛下载进度适配

## 本机构建与本地签名约定

正式开工初始化 Gradle 工程后，需配置 OpenJDK 17 与 Android SDK：

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
./gradlew assembleRelease
```

切勿将正式签名密钥提交至 Git 仓库（已加入 `.gitignore`）。构建正式签名包时在项目根目录放置本地 `keystore.properties`（权限 `600`）：

```properties
storeFile=release.keystore
storePassword=<your-store-password>
keyAlias=<your-key-alias>
keyPassword=<your-key-password>
```
