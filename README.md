# XDrop (Android)

面向 **X (Twitter)** 的纯原生 Android「**分享即静默落盘**」全媒体直下小工具。**100% 零自建后端、零账号登录、零广告**——在 X 客户端点系统分享后 `< 50ms` 无感退回时间线继续刷推，后台自动提取最高画质视频（`.mp4`）、将动图端侧转码为真动图（`GIF89a .gif`）或直存高清原图。

## 为什么做它（痛点对比）

| 方案 | 操作链路 | 核心痛点 |
| :--- | :--- | :--- |
| **网页工具（如 GifNom）** | 复制链接 → 切浏览器 → 打开网页 → 粘贴 → 点下载（5 步） | 跨应用高频切换，打断刷推心流 |
| **PWA `share_target`** | X 点分享 → 拉起 WebAPK 前台窗口 → 等待加载转码 → 手动点保存 | 强制切屏接管前台；受浏览器沙箱限制无法静默落盘；受 CORS 限制无法解开 `t.co` 短链 |
| **XDrop（原生 Android）** | **X 点分享 → 选 XDrop（1 步完成）** | **零切屏打断**，自动解短链，后台静默直存相册，真 GIF 微信可直接当表情包发送 |

## 设计理念与 80/20 边界（KISS）

- **零打扰优先（Zero-UI Interruption）**：主使用路径不弹任何全屏界面。透明跳板 `Activity` 接单入队后立即销毁，状态反馈收口至轻 Toast 与系统通知。
- **标准通知，不绑定厂商白名单**：不接入强制绑定企业开发者白名单审核的小米私有超级岛协议（`miui.focus.param`）；使用标准通知双渠道（进度通知启用 Android 16+ 原生 `Notification.ProgressStyle` + `requestPromotedOngoing`，并在运行时适配 Android 16/17 不同的提升资格；保存成功和失败也以短暂保留的可提升结果态上岛，结果提醒渠道独立 ID 防止被前台服务退出时误撤回）。
- **保存成功直达微信好友**：保存完成通知/超级岛以及 XDrop 的分享按钮默认直接打开微信 `ShareImgUI` 的「发送给朋友」界面；微信未安装或组件不可用时回退系统分享。可在偏好设置中切换为「系统分享」或「打开文件」。
- **极致轻量的依赖与工程克制**：不引入 Hilt/Dagger、Room、Retrofit、FFmpegKit 及臃肿的 `material-icons-extended`；仅保留 `Jetpack Compose (Material 3)` + `WorkManager` + `OkHttp` + `kotlinx.serialization` + `Preferences DataStore`。
- **克制的非目标（Out of Scope / Won't Do）**：
  - **不做 X 账号登录与锁推（Protected）抓取**：不内嵌 WebView 抓取个人 Cookie，彻底杜绝账号风控风险；仅处理公开推文（含公开 NSFW 内容）。
  - **不引入臃肿的 `FFmpegKit` 与视频剪辑台**：不做复杂时间轴裁剪 UI，真 GIF 转码采用纯 Kotlin `GIF89a` 编码器（Zero native binary bloat）。
  - **长视频不默认强转 GIF**：仅对 X 动图（`tweet_video`）转真 `.gif`，普通视频一律直存原画 `.mp4`。

## 核心工作流与架构设计

```mermaid
flowchart LR
    A["X 客户端点分享"] -->|"ACTION_SEND (text/plain)"| B["透明 ShareReceiverActivity"]
    B -->|"< 50ms 投递并 finish()"| C["WorkManager 加急任务"]
    C -->|"1. 解 t.co 短链 (302 / HTML)"| D["api.fxtwitter.com 提取元数据"]
    D -->|"video"| E["流式直下最高清 H.264 MP4"]
    D -->|"gif"| F["MediaMetadataRetriever 抽帧 + 纯 Kotlin GIF89a 编码"]
    D -->|"photo"| P["流式直存高清原图"]
    E -->|"免权限 Scoped Storage"| G["系统相册 Movies/XDrop"]
    F -->|"免权限 Scoped Storage"| H["系统相册 Pictures/XDrop"]
    P -->|"免权限 Scoped Storage"| H
```

### 1. 系统分享拦截与短链还原（`ShareReceiverActivity` + `TweetUrlParser`）

- 注册 `Intent.ACTION_SEND`（`mimeType="text/plain"`），主题采用透明无标题样式并声明 `excludeFromRecents="true"`、`noHistory="true"`。
- 正则提取 `x.com` / `twitter.com` / `fxtwitter.com` 等链接的 `status/{id}`（兼容 `/video/{index}` / `/photo/{index}` 多媒体序号）或 `https://t.co/...` 短链（后台跟随重定向或解析 HTTP 200 HTML 跳转页还原真实推文 ID）。

### 2. 免鉴权全媒体提取（`FxTwitterClient`）

- 纯客户端直连开源 FixTweet（FxEmbed）接口：`GET {apiBaseUrl}/status/{id}`（默认 `https://api.fxtwitter.com`，支持在底部设置抽屉配置自托管域名兜底）。
- 免 API Key、免 Cookie 直出 `videos` 与 `photos`，主推文无媒体时自动穿透引用推文（`quote`）。
- 视频源按「H.264 兼容性 → 分辨率像素面积 → 码率」排序选取最优 MP4；下载阶段不携带 Cookie 与 Referer。

### 3. 全媒体智能分流与真 GIF 转码（`MediaDownloadWorker` + `Gif89aEncoder`）

- **普通视频（`video`）**：始终流式直写 `Movies/XDrop/*.mp4`（`MediaStore.Video.Media`），写入过程中通过 `Mp4BoxSanitizer.copySanitizedMp4Stream` 流式净化顶层 `moov`（修复 X `Twitter-vork muxer` 非法 `ctts flags=1`，`mdat` 画面数据零拷贝透传）。
- **动图（`gif`）**：支持 4 档自由切换（普通视频不受影响，始终直存原画 MP4）：
  - **动图转真 GIF（微信表情包档，默认）**：`480p · 12fps`，超 `4.8 MB` 自动降档重压，直存 `Pictures/XDrop/*.gif`；
  - **动图转真 GIF（高清档）**：`640p · 15fps`，画质优先；
  - **一律保留原画 MP4（不转 GIF）**：动图也直存无损原画 `.mp4` 至 `Movies/XDrop/`，极速零转码；
  - **动图同时存 GIF + 原画 MP4**：一次下载同时保存真 GIF（发微信表情）与无损原画 MP4。
  转码管线使用原生 `MediaMetadataRetriever` 抽帧缩放 + 纯 Kotlin `Gif89aEncoder`（15-bit RGB555 Median Cut 256 色调色板量化 + 标准 LZW 编码 + Netscape 2.0 无限循环块）。
- **静态原图（`photo`）**：按原始格式（`jpg`/`png`/`webp`）流式直写 `Pictures/XDrop/`。
- 全程基于 Android 10+ Scoped Storage `IS_PENDING = 1 -> 0` 机制，**零运行时存储权限弹窗**。

### 4. 极简现代单页界面（`MainActivity`）

桌面图标打开为单页纯净控制台（Jetpack Compose · Material 3 动态取色 · Edge-to-Edge），**无底部导航栏、无二级页面**：
- 顶部 Header（含按需通知授权胶囊与极简设置按钮）；
- 剪贴板粘贴与链接直下主卡片；
- 最近保存任务流（`MP4` / `GIF` / `IMG` 类型徽标、进度条、按真实 MIME 打开预览、直调系统分享面板发微信、失败一键重试）；
- 底部极简设置抽屉（`ModalBottomSheet`）：切换 GIF 导出画质档位（微信表情包档 / 高清动图档）与自定义解析服务域名。

## 技术栈选型

- **基础平台**：JDK `17` · AGP `9.0` · Kotlin `2.3` · `minSdk 29`（Android 10）/ `targetSdk 36`（Android 16）
- **UI 框架**：Jetpack Compose（Material 3 动态取色 · Edge-to-Edge）
- **网络与调度**：OkHttp `4.12` · WorkManager `2.10`（Expedited Work） · kotlinx.serialization `1.8` · Preferences DataStore `1.1`
- **动图转码**：Android 原生 `MediaMetadataRetriever` + 纯 Kotlin `Gif89aEncoder`

## 迭代路线图（Roadmap）

- [x] **Phase 1 — 分享直下 MP4 最小闭环与单页极简 UI**
  - 透明 `ShareReceiverActivity` + `TweetUrlParser` 分享文本/短链解析
  - `FxTwitterClient` 免用户名解析、`t.co` 还原、`quote` 穿透与最优 H.264 MP4 筛选
  - `WorkManager` 加急下载、`MediaStore` 免权限落盘与原生通知（`ProgressStyle` + 可提升的进度/成功/失败态）
  - Compose Material 3 动态取色单页控制台
- [x] **Phase 2 — 端侧真 GIF 表情包转码与静态原图保存**
  - 纯 Kotlin `Gif89aEncoder`（Median Cut 256 色量化 + LZW + 无限循环）与 `Mp4ToGifTranscoder`
  - 微信表情包档 `< 4.8 MB` 自动降档兜底与 `image/gif` 直发微信分享
  - 推文高清静态原图（`photo`）直存 `Pictures/XDrop`
- [x] **Phase 3 — 极简偏好设置抽屉**
  - GIF 导出画质档位切换（微信表情包档 / 高清动图档）
  - 自定义 FxEmbed 解析域名配置与一键恢复默认
- [x] **Phase 4 — 体验打磨与正式签名包**
  - 极简现代自适应矢量桌面图标（含 Android 13+ `monochrome` 主题色图标）
  - 保留原画 MP4 下载与 GIF 四档策略自由切换（微信 GIF / 高清 GIF / 原画 MP4 / GIF + MP4 双存）
  - 普通 MP4 视频流式 `moov/ctts` 净化，确保全系相册播放器兼容
  - 底部设置抽屉直达系统通知与悬浮横幅设置
  - 本地正式签名与 R8 收缩构建 `v1.0.0` Release APK

## 本机构建与本地签名约定

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export ANDROID_HOME=/Users/haidaibuyaoqiandema/Library/Android/sdk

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
