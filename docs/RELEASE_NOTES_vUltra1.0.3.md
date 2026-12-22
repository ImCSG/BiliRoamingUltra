# BiliRoamingUltra Ultra 1.0.3

更新日志
- 修复「我的」页面消除大会员横幅不彻底：接口层直接清空大会员横幅字段（`modularVipSection` / `vipSectionV2` / `vipSectionRight`，并关闭 `useModularVipSection`），布局按无横幅渲染；视图层也整块隐藏容器，不留空白和箭头
- 修复分享日志时闪退：确保分享缓存目录存在，FileProvider URI 使用当前宿主包名，并捕获异常提示
- 修复搜索框输入时因 `Resources$NotFoundException` 闪退：取不到模块资源配色时使用内置兜底配色
- 修复清晰度选择「默认」后变成 480p、不会自动：默认时强制开启自动画质并修正被误写入的自动开关；只有指定具体清晰度才关闭自动切换
- 修复半屏清晰度设置影响全屏自动画质
- 修复单独开启「去除长按复制」不生效
- 优化功能检测：未设置清晰度时不再显示未挂载；复制相关项按各自开关判断；为实际由 JsonHook 实现的净化项补充检测来源，减少「未挂载」误报

源码来自 BiliRoaming 1.7.0：https://github.com/yujincheng08/BiliRoaming
部分修复方案来自 BiliRoaming_next 1.7.5-fix：https://github.com/ltw253/BiliRoaming_next
内置模块版方案来自 LSPatch：https://github.com/JingMatrix/LSPatch

感谢 BiliRoaming、BiliRoaming_next 与 LSPatch 的作者和所有贡献者。
