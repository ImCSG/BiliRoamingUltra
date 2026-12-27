<div align="center">

<img width="160" src="imgs/icon.png" alt="logo">

# BiliRoamingUltra

哔哩哔哩（Bilibili）Android 客户端 Xposed 模块

[![Android CI](https://github.com/ImCSG/BiliRoamingUltra/actions/workflows/android.yml/badge.svg?branch=main)](https://github.com/ImCSG/BiliRoamingUltra/actions/workflows/android.yml)
[![Release](https://img.shields.io/github/v/release/ImCSG/BiliRoamingUltra?label=release)](https://github.com/ImCSG/BiliRoamingUltra/releases/latest)

</div>

> 本项目是第三方维护的衍生版本，并非哔哩漫游官方版本。

# 简介

BiliRoamingUltra 基于 **BiliRoaming 1.7.0** 原版源码适配维护，经测试适配哔哩哔哩 Android **9.24.0 - 9.25.0** 与哔哩哔哩 HD **2.5.1**。

# 功能

- 解除番剧区域限制（需在设置中配置解析服务器）
- 港澳台 CDN 加速、缓存番剧
- 广告过滤：开屏广告、首页广告、暂停广告、推荐广告等
- 视频全屏 / 半屏与直播清晰度设置（WiFi 与移动网络可分别设置）
- 长按复制增强：动态正文、动态评论、视频标题 / 简介
- 自定义主题色、启动图、底部栏、抽屉等
- **功能检测**：查看各功能在当前哔哩哔哩版本是否适配、是否生效
- **自动检查更新**：启动时自动检查模块新版本（约 12 小时一次）
- 首次使用承诺确认
- 其他界面净化与功能增强

# 下载

前往 [Releases](https://github.com/ImCSG/BiliRoamingUltra/releases) 页面下载最新的 Xposed 模块 APK（`BiliRoamingUltra_*.apk`）。

- 需要 root + LSPosed 环境；无 root 可使用 LSPatch 等方式将模块集成进哔哩哔哩后使用。
- 经测试适配的客户端：哔哩哔哩 Android **9.24.0 - 9.25.0**（`tv.danmaku.bili`）、哔哩哔哩 HD **2.5.1**（`tv.danmaku.bilibilihd`）。
- Releases 中同时提供内置模块版 APK（`BiliBili_9.25.0_BuiltIn_Ultra*.apk`，哔哩哔哩 9.25.0 内置模块），无需 root / LSPosed。
  - **建议：安装内置版前，请先卸载设备上的旧版本；若未卸载，可能会出现闪退、黑屏或无法打开等问题。**

# 使用说明

1. 安装模块，在 LSPosed 中启用并将作用域勾选哔哩哔哩。
2. 打开哔哩哔哩，进入「哔哩漫游设置」。
3. 首次使用需阅读并手动输入使用承诺。
4. 打开主功能开关，按需配置解析服务器与其他功能，部分选项需重启客户端生效。

# 更新日志

见 [CHANGELOG.md](CHANGELOG.md)。

# 反馈

遇到 bug 或有功能建议，欢迎在本仓库的 [Issues](https://github.com/ImCSG/BiliRoamingUltra/issues) 中反馈。提交问题时请尽量附上客户端版本、模块版本、复现步骤与日志（`Android/data/tv.danmaku.bili/cache/log.txt`）。

# 源码与致谢

- 本项目源码来自 [yujincheng08/BiliRoaming](https://github.com/yujincheng08/BiliRoaming) 的 **1.7.0** 版本（原版哔哩漫游）。
- 部分修复方案来自 [ltw253/BiliRoaming_next](https://github.com/ltw253/BiliRoaming_next) 的 **1.7.5-fix** 版本，详见其 [v1.7.5-fix 发布页](https://github.com/ltw253/BiliRoaming_next/releases/tag/v1.7.5-fix)。
- 内置模块版（哔哩哔哩 9.25.0 内置 Ultra1.0.9）使用 [JingMatrix/LSPatch](https://github.com/JingMatrix/LSPatch) 打包制作。

感谢 [BiliRoaming](https://github.com/yujincheng08/BiliRoaming) 的原作者与所有贡献者；感谢 [BiliRoaming_next](https://github.com/ltw253/BiliRoaming_next) 的维护者与贡献者，本项目的部分修复方案参考自他们的工作；感谢 [JingMatrix/LSPatch](https://github.com/JingMatrix/LSPatch) 的作者与贡献者提供内置模块方案。也感谢 Logo 原出处 [哔哩哔哩漫游娘](https://www.weibo.com/p/230418139a6f1100102vlj6)。

# 许可证

本项目代码派生自 BiliRoaming，遵循 **GNU General Public License v3.0 (GPL-3.0)**，详见 [LICENSE](LICENSE)。

# 免责声明

本项目仅供学习与技术研究使用，请勿用于商业用途。请勿在哔哩哔哩站内或任何公开场合宣传本项目。使用本项目的风险由使用者自行承担。
