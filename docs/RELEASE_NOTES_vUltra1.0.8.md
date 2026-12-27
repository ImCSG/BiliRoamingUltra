# BiliRoamingUltra Ultra 1.0.8

更新日志
- 修复 9.25「我的」页改版后漫游设置不显示 / 点不开：适配 V2 Compose 我的页注入设置入口（修正菜单掩码与点击路由），并支持长按底部「我的」标签打开设置
- 修复无大会员账号无法缓存免费外区番剧（缓存鉴权被误判为不可缓存）：离线缓存鉴权一律放行（`AuthCode` / CachePlayAvRly），免费番剧可直接缓存
- 修复哔哩哔哩 HD 无法缓存外区番剧：适配 HD 端的缓存鉴权与下载播放请求处理
- 内存优化：动态正文 / 评论网页缓存各 8 → 4 篇，动态 JSON 捕获 4 → 3 条且总量上限 300 万 → 150 万字符，Moss 响应对象 4 → 3 个，Canvas / Compose 文本捕获 80 / 30 → 48 / 20 条

经测试适配：哔哩哔哩 9.24.0 - 9.25.0、哔哩哔哩 HD 2.5.1

源码来自 BiliRoaming 1.7.0：https://github.com/yujincheng08/BiliRoaming
部分修复方案来自 BiliRoaming_next 1.7.5-fix：https://github.com/ltw253/BiliRoaming_next
内置模块版方案来自 LSPatch：https://github.com/JingMatrix/LSPatch

感谢 BiliRoaming、BiliRoaming_next 与 LSPatch 的作者和所有贡献者。
