# BiliRoamingUltra Ultra 1.0.5

更新日志
- 修复 9.24 首页标签净化概率失效、重启后恢复默认：适配新首页框架的 kotlinx.serialization 解析（`HomeTabResponse`，覆盖网络与本地缓存），净化顶部标签、底部导航和右上角游戏中心入口
- 修复外区番剧首次进入报错、切换一次剧集才能播放，以及免费剧集无法缓存的问题：补齐 9.24 下载浮层 `KViewMoss` 的剧集下载权限

- 另附内置模块版：哔哩哔哩 9.24.0 内置模块 APK（`BiliBili_9.24.0_BuiltIn_Ultra1.0.5.apk`）

源码来自 BiliRoaming 1.7.0：https://github.com/yujincheng08/BiliRoaming
部分修复方案来自 BiliRoaming_next 1.7.5-fix：https://github.com/ltw253/BiliRoaming_next
内置模块版方案来自 LSPatch：https://github.com/JingMatrix/LSPatch

感谢 BiliRoaming、BiliRoaming_next 与 LSPatch 的作者和所有贡献者。
