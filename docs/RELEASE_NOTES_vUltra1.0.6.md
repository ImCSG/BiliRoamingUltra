# BiliRoamingUltra Ultra 1.0.6

更新日志
- 修复外区番剧首次进入点击播放时报错、需要切换一次剧集才正常播放的问题：解析服务器请求在 Moss 回调主线程中执行网络请求触发 `NetworkOnMainThreadException`，现在改为在工作线程解析，完成后再回到主线程回调原 handler

本版本未包含外区番剧缓存相关修改。

- 另附内置模块版：哔哩哔哩 9.24.0 内置模块 APK（`BiliBili_9.24.0_BuiltIn_Ultra1.0.6.apk`）

源码来自 BiliRoaming 1.7.0：https://github.com/yujincheng08/BiliRoaming
部分修复方案来自 BiliRoaming_next 1.7.5-fix：https://github.com/ltw253/BiliRoaming_next
内置模块版方案来自 LSPatch：https://github.com/JingMatrix/LSPatch

感谢 BiliRoaming、BiliRoaming_next 与 LSPatch 的作者和所有贡献者。
