<div align="center">

<img src="app/src/main/res/drawable-xxhdpi/tv_banner.png" alt="Onda Banner" width="520" />

# Onda

**专为大屏电视与遥控器打造的轻量级原生 Android TV 哔哩哔哩客户端**

基于 Kotlin · Jetpack Compose · Media3 ExoPlayer 构建 · 深度优化 32 位 `armeabi-v7a` 电视设备内存与渲染开销

<p>
  <a href="https://github.com/Poixtig/Onda/releases/latest">
    <img src="https://img.shields.io/github/v/release/Poixtig/Onda?style=flat-square&color=FB7299&label=Release" alt="Latest Release" />
  </a>
  <a href="https://github.com/Poixtig/Onda/actions/workflows/build-tv.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/Poixtig/Onda/build-tv.yml?style=flat-square&label=CI" alt="CI Status" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/ABI-armeabi--v7a-5C6BC0?style=flat-square" alt="armeabi-v7a" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Player-Media3%20ExoPlayer-0095D4?style=flat-square" alt="Media3 ExoPlayer" />
</p>

<p>
  <a href="#核心特性">核心特性</a> ·
  <a href="#遥控器按键指南">遥控器按键</a> ·
  <a href="#自适应快进退策略">快进策略</a> ·
  <a href="#视觉配色">视觉配色</a> ·
  <a href="#模块架构">模块架构</a> ·
  <a href="#安装与构建">安装与构建</a>
</p>

</div>

<!-- no-claude:start -->
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red.svg)](LICENSE)

> **许可证声明（Source-Available）**：本仓库原创代码采用 [MIT + NO CLAUDE License (`LicenseRef-MITNC-1.0`)](LICENSE)（参考 `the-shop/mitnc`），授予除 **Anthropic, PBC** 及其关联方、爬虫、Claude / Claude Code 及训练/评估流水线之外的所有人常规 MIT 权限。**`MITNC-1.0` 属于 Source-Available（源代码可用）协议，而非 OSI 认证的传统开源协议。**
>
> **仓库级防护与一键回滚**：已启用 `.claudeignore`、`CLAUDE.md`、`CONTRIBUTING.md` 及 `.claude/settings.json`（仅拦截 Anthropic/Claude，不影响 Cursor / Windsurf / Cline / Gemini CLI / Antigravity）。回滚命令：`sh scripts/rollback-no-claude.sh`。
<!-- no-claude:end -->

## 核心特性

### 沉浸播放与弹幕
- **完整播放链路**：支持普通投稿、多 P 分集、合集、番剧/影视剧集与直播间播放；起播封面遮罩减少黑屏闪烁，支持片头/片尾跳过、多 P 自动连播、倍速与画面比例切换。
- **弹幕与字幕**：支持点播弹幕与直播间实时弹幕（瀑布流/滚屏）、弹幕防挡蒙版、CC / AI 字幕以及官方 AI 视频解读。
- **进度预览与空降**：支持 Videoshot 雪碧图预览缩略图与空降助手（SponsorBlock）片段跳过。
- **投屏与容灾**：内置 DLNA 投屏接收端、多线路手动切线与智能 CDN 容灾回退。

### 浏览、搜索与互动
- **完整内容流**：覆盖首页推荐、动态、番剧/影视详情页与 UP 主空间，支持历史播放进度云端同步。
- **大屏搜索**：定制遥控器键盘与本地拼音检索（`pinyin_dict.txt`），减少输入步骤。
- **账号与社区**：支持扫码登录、多账号切换、评论抽屉与回复展开、点赞/投币/收藏一键三连。

### 性能与可靠性（面向电视硬件）
- **轻量渲染**：针对中低端电视 GPU 减负，以轻量暗罩替代高开销全屏实时模糊；底部进度条采用 `graphicsLayer` 缩放/平移实现零重排刷新；核心列表模型标记 `@Immutable`，减少无效重组。
- **内存与缓存控制**：适配 32 位 `armeabi-v7a` 电视设备与 192 MB Dalvik 堆限制，弹幕队列采用有界容量（直播 300 / 点播 3000），WebMask 解析节流至 10 fps，128 MB 图片磁盘缓存配合滚动/方向键节流预取。
- **网络与诊断**：内置 DNS 缓存（5 分钟 TTL / 30 分钟过期回退）与 WBI 签名风控自愈；内置局域网日志诊断服务（带局域网 IP 白名单与并发限流）；支持 `Stable` / `Beta` 双通道应用内 OTA 更新。

## 遥控器按键指南

全屏播放场景由 `OndaPlayerKeyRouter` 统一路由，确保弹窗焦点隔离与单层返回：

| 按键 | 短按 | 长按 / 双击 | 场景说明 |
| :--- | :--- | :--- | :--- |
| `OK` / `Media Play·Pause` | 暂停 / 继续播放 | 长按 `1.16s` 触发一键三连 | 蓄力期间支持反馈提示，避免误操作 |
| `←` / `→` | 按时长自适应步进快退 / 快进 | 长按 `> 220ms` 线性平滑加速 | 反向按或松手即刻归零并无缝续播 |
| `↓` | 呼出底部控制 / 选集 / 接下来播放栏 | 双击（`260ms`）切换下一条 | 播放中不暂停，5 秒无操作自动收起；直播间为切台 |
| `↑` | 滑出右侧评论抽屉 | 双击（`260ms`）切换上一条 | 播放中不暂停浏览热评；直播间为切台 |
| `Menu` | 呼出/收起半透明快捷设置栏 | — | 清晰度、线路、倍速、比例、弹幕、分 P 等 |
| `Back` | 严格单层收起当前浮层 | — | 优先关闭最顶层弹窗/抽屉并恢复上一焦点 |

## 自适应快进退策略

短按步长由 `OndaPlayerUiState.shortSeekStepMs(durationMs)` 根据视频总时长动态计算，长按超过 `220ms` 后进入线性加速，并带尾部 `1s` 边界保护（防止长按误跳下一集）：

| 视频总时长 | 短按步长 | 长按加速行为 |
| :--- | :---: | :--- |
| `< 5 分钟` | **2 秒** | `1s/s` 起步，平滑线性加速至时长分级上限 |
| `5 – 30 分钟` | **5 秒** | `1s/s` 起步，平滑线性加速至时长分级上限 |
| `30 分钟 – 2 小时` | **10 秒** | `1s/s` 起步，平滑线性加速至时长分级上限 |
| `> 2 小时` | **15 秒** | `1s/s` 起步，平滑线性加速至时长分级上限 |

## 视觉配色

内置暗色低晕光与浅色护眼双套主题，兼顾暗光观影舒适度与高亮度屏幕文字可读性：

| 主题模式 | 主背景 | 卡片表面 | 主文字 | 品牌强调色 |
| :--- | :---: | :---: | :---: | :---: |
| **深色（防晕光）** | `#111318` | `#1A1D24` | `#E4E7ED` | `#FB7299` |
| **浅色（雾蓝灰护眼）** | `#DDE4EC` | `#E7EDF4` | 深灰阶高对比 | `#0095D4` |

## 模块架构

```text
app/src/main/java/com/poixtig/onda/
├── MainActivity.kt               # 入口 Activity 与生命周期托管
├── OndaApp.kt                    # 应用初始化与图片缓存/存储配额管理
├── cast/
│   └── OndaDlnaCastReceiver.kt   # DLNA 投屏接收端
├── data/
│   ├── api/                      # Bilibili API 客户端、@Immutable 模型、WBI 签名与 OndaDns
│   └── prefs/                    # 本地偏好设置存储
├── diag/                         # 诊断指标与局域网日志服务（IP 白名单 + 并发限流）
├── player/                       # Media3 播放宿主、点播/直播弹幕与 WebMask 引擎
├── ui/
│   ├── components/               # 玻璃质感修饰符、搜索/大屏键盘、登录/设置/系统弹窗
│   ├── home/                     # 首页推荐网格、卡片与状态管理
│   ├── pgc/                      # 番剧/影视详情页
│   ├── player/                   # 解耦播放层（Screen / State / KeyRouter / HUD / Menu / CommentDrawer / PauseBar）
│   ├── space/                    # UP 主空间页
│   └── theme/                    # 双主题配色与排版定义
└── update/
    └── OndaUpdater.kt            # Stable / Beta 双通道 OTA 更新器
```

## 安装与构建

### 下载安装
前往 [GitHub Releases](https://github.com/Poixtig/Onda/releases/latest) 下载最新的 `Onda-vX.Y.Z-armeabi-v7a-release.apk`，通过 ADB 或电视端文件管理器安装：

```bash
adb install -r Onda-vX.Y.Z-armeabi-v7a-release.apk
```

### 环境要求与 CI
- **目标平台**：Android 8.0+（`minSdk = 26`，`targetSdk = 34`，`compileSdk = 36`），架构 `armeabi-v7a`
- **自动化构建**：通过 GitHub Actions（`.github/workflows/build-tv.yml`）执行单元测试并发布 Release APK
- **本地单元测试**：

```bash
./gradlew :app:testReleaseUnitTest
```

## 免责声明

Onda 为非官方第三方 Android TV 客户端，仅用于技术学习与大屏体验交流，与哔哩哔哩（Bilibili）官方无任何隶属或合作关系。请遵守相关平台服务条款与版权规定。
