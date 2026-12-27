# BiliRoamingUltra Ultra 1.0.7

更新日志
- 外区番剧缓存（下载）适配 9.24：拦截新 `KPlayerMoss`（kotlinx.proto）播放/下载请求和 `KViewMoss`（`SeasonSections`）剧集权限响应，带 `download=1` 的请求可获得缓存地址，下载列表与浮层权限正常
- 修复外区番剧缓存后无法播放（提示「暂不支持该内容的播放」）：离线播放请求不携带 `ep_id` / `season_id`，按 cid 记住下载时对应的番剧集数并在播放时回退识别，走解析代理播放

另附内置模块版安装建议：安装内置版前，请先卸载设备上的旧版本；若未卸载，可能会出现闪退、黑屏或无法打开等问题。

内置模块版：哔哩哔哩 9.25.0 内置模块 APK（`BiliBili_9.25.0_BuiltIn_Ultra1.0.7.apk`，可直接覆盖安装，无需 LSPosed）

经测试适配：哔哩哔哩 9.24.0 - 9.25.0、哔哩哔哩 HD 2.5.1

源码来自 BiliRoaming 1.7.0：https://github.com/yujincheng08/BiliRoaming
部分修复方案来自 BiliRoaming_next 1.7.5-fix：https://github.com/ltw253/BiliRoaming_next
内置模块版方案来自 LSPatch：https://github.com/JingMatrix/LSPatch

感谢 BiliRoaming、BiliRoaming_next 与 LSPatch 的作者和所有贡献者。
