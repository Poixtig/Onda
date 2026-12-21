# Onda — 原生 Android TV 哔哩哔哩客户端

专为大屏电视与遥控器打造的轻量级原生 **Android TV** 哔哩哔哩客户端（Jetpack Compose + Media3 ExoPlayer，32-bit `armeabi-v7a` 深度内存优化，适配 192 MB Dalvik 堆限制电视设备）。

## 核心特性

- **自适应线性变速快进引擎**：
  - 点按 `←` / `→`：按视频时长自适应 **2s / 5s / 10s / 15s** 精准步进，不误触发倍速。
  - 长按 `←` / `→`（> 220 ms）：从 `1s/s` 平滑线性加速至按视频时长分级的上限（`≤ 60s` 封顶 `4s/s`，`1–15 min` 动态 `时长/8` 最高 `90s/s`，`> 15 min` 动态 `时长/10` 最高 `300s/s`）。
  - **三重硬锁保护**：时长分级封顶、尾部 1 秒边界锁（绝不因长按误跳下一集）、反方向或松手即刻归零并无缝续播。
- **方案 1A 沉浸式遥控器交互**：
  - 全屏播放普通/番剧视频时，单击 `↓` 不暂停呼出底部半透明控制/选集/接下来播放栏（5 秒无操作自动收起），单击 `↑` 不暂停滑出右侧半透明评论抽屉；**双击 `↓` / `↑`（260 ms 判别窗口）**直接切换下一条 / 上一条视频，兼顾防误触与快速连刷。
  - 直播间保留 `↑` / `↓` 快速上下切台，并支持瀑布流/滚屏实时弹幕。
  - `OK` 短按暂停/继续，长按触发一键三连蓄力；`Menu` 呼出 Apple tvOS 毛玻璃快捷设置栏；`Back` 严格单层收起并恢复焦点。
- **影音与大屏体验优化**：
  - 首帧封面防黑屏遮罩（消除 0.8–1.3s 起播黑屏闪断）。
  - 修复官方 Videoshot 进度条雪碧图裁切与 `Referer` 校验。
  - 支持番剧/剧集云端观看进度同步、弹幕防挡蒙版、CC/AI 字幕、空降助手（SponsorBlock）、官方 AI 视频解读、智能 CDN 容灾与双通道（`Stable` / `Beta`）OTA 应用内更新。

## 架构说明（完整解耦）

播放器核心已按职责拆分为独立模块：
- `OndaPlayerScreen.kt`：生命周期、媒体与弹幕/字幕/心跳编排壳
- `OndaPlayerState.kt`：响应式状态容器与自适应线性快进引擎
- `OndaPlayerKeyRouter.kt`：方案 1A 遥控器按键路由
- `OndaPlayerPauseBar.kt`：底部控制与接下来播放栏
- `OndaPlayerDetailSheet.kt`：视频详情、简介与相关推荐弹窗
- `OndaPlayerMenuOverlay.kt`：毛玻璃设置栏与竖向选项抽屉
- `OndaPlayerSheetOverlays.kt`：分 P、合集、章节、评论、投币收藏与 AI 解读弹窗

## 构建与发布

通过 GitHub Actions (`.github/workflows/build-tv.yml`) 支持 `stable` 与 `beta` 双通道自动构建 32-bit `armeabi-v7a` Release APK 并发布至 GitHub Releases。
