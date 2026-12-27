# BiliRoamingUltra Ultra 1.0.9

更新日志
- 修复 9.25 点底部「我的」标签很多次都不跳转：1.0.8 的长按入口给标签文字 View 设置 longClick 会抢走文字区域的点击事件，现在长按改用触摸观察实现，不再改动 View 树
- 修复平板（普通版哔哩哔哩）无法长按底部「我的」标签弹出漫游设置：长按区域改为按实际找到的「我的」标签视图位置计算（不限底部 / 右侧，兼容大屏布局），并保留平板底部区域兜底
- 新增「我的」页路由诊断日志

经测试适配：哔哩哔哩 9.24.0 - 9.25.0、哔哩哔哩 HD 2.5.1

内置模块版安装建议：安装内置版前，请先卸载设备上的旧版本；若未卸载，可能会出现闪退、黑屏或无法打开等问题。

内置模块版：哔哩哔哩 9.25.0 内置 Ultra1.0.9，无需 root / LSPosed，可直接覆盖安装。

源码来自 BiliRoaming 1.7.0：https://github.com/yujincheng08/BiliRoaming
部分修复方案来自 BiliRoaming_next 1.7.5-fix：https://github.com/ltw253/BiliRoaming_next
内置模块版方案来自 LSPatch：https://github.com/JingMatrix/LSPatch

感谢 BiliRoaming、BiliRoaming_next 与 LSPatch 的作者和所有贡献者。
