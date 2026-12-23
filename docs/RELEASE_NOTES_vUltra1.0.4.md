# BiliRoamingUltra Ultra 1.0.4

更新日志
- 修复 9.24 分享：适配新分享域（v1/v2 分享面板、gripper 分享 Bundle、复制链接与短链解析），「净化分享」和「去你大爷的小程序」重新生效；QQ / 微信分享改为普通网页链接卡片，不再发小程序卡片，短链会解析成直链
- 修复「净化竖屏模式广告 / 推广」点击设置时闪退，以及净化后仍闪退 / 无响应：用新列表替换参数，兼容 ArrayList.subList / 只读集合；选择实时生效，无需重启客户端；适配 9.24 的追剧条和合集判断
- 修复哔哩哔哩 HD 全屏清晰度：设置了 8K 但云配置开启「优先杜比/HDR」时会被 HDR 覆盖，现按用户选择的清晰度优先
- 修复版权番剧无法缓存：为 9.24 下载浮层使用的 SeasonSections 响应补上剧集下载权限，点缓存不再提示「页面加载失败，请重试」
- 内存优化：动态正文 / 评论缓存加 LRU 上限（最多各 8 篇），动态 JSON 捕获限制为 4 条且总量不超过 300 万字符，Moss 响应对象 6 → 4，离开动态页立即释放重型捕获缓存；Canvas 绘制探针先在非动态页短路，减少滚动时的字符串分配与 GC；分享短链缓存加 64 条上限

源码来自 BiliRoaming 1.7.0：https://github.com/yujincheng08/BiliRoaming
部分修复方案来自 BiliRoaming_next 1.7.5-fix：https://github.com/ltw253/BiliRoaming_next
内置模块版方案来自 LSPatch：https://github.com/JingMatrix/LSPatch

感谢 BiliRoaming、BiliRoaming_next 与 LSPatch 的作者和所有贡献者。
