# BiliRoamingUltra Ultra 1.0.7

更新日志
- 外区番剧缓存（下载）适配 9.24：拦截新 `KPlayerMoss`（kotlinx.proto）播放/下载请求和 `KViewMoss`（`SeasonSections`）剧集权限响应，带 `download=1` 的请求可获得缓存地址，下载列表与浮层权限正常
- 修复外区番剧缓存后无法播放（提示「暂不支持该内容的播放」）：离线播放请求不携带 `ep_id` / `season_id`，按 cid 记住下载时对应的番剧集数并在播放时回退识别，走解析代理播放
- 外区番剧首次进入播放/缓存时，主线程回调中的网络解析放到工作线程执行，完成后回主线程回调；解析服务器失败时回退到原回包
- 仅凭 `ep_id` 请求剧集信息时不再要求 `season_id`，并按最近播放/下载上下文补全 `season_id` / `ep_id`

另附内置模块版：哔哩哔哩 9.25.0 内置模块 APK（`BiliBili_9.25.0_BuiltIn_Ultra1.0.7.apk`，可直接覆盖安装，无需 LSPosed）

源码来自 BiliRoaming 1.7.0：https://github.com/yujincheng08/BiliRoaming
部分修复方案来自 BiliRoaming_next 1.7.5-fix：https://github.com/ltw253/BiliRoaming_next
内置模块版方案来自 LSPatch：https://github.com/JingMatrix/LSPatch

感谢 BiliRoaming、BiliRoaming_next 与 LSPatch 的作者和所有贡献者。
