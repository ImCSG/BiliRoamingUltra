# 更新日志

## Ultra 1.0.3

### 其他

- 提供哔哩哔哩 9.24.0 内置模块版（`BiliBili_9.24.0_BuiltIn_Ultra1.0.3.apk`），内置模块方案来自 [JingMatrix/LSPatch](https://github.com/JingMatrix/LSPatch)。

### 修复

- 修复「我的」页面消除大会员横幅不彻底：接口层直接清空大会员横幅字段（`modularVipSection` / `vipSectionV2` / `vipSectionRight`，并关闭 `useModularVipSection`），布局按无横幅渲染；视图层也整块隐藏容器，不留空白和箭头。
- 修复分享日志时闪退：确保分享缓存目录存在，FileProvider URI 使用当前宿主包名，并捕获异常提示。
- 修复搜索框输入时因 `Resources$NotFoundException` 闪退：取不到模块资源配色时使用内置兜底配色。
- 修复全屏清晰度 / 半屏清晰度不生效问题。
- 优化功能检测：未设置清晰度时不再显示未挂载；复制相关项按各自开关判断；为实际由 JsonHook 实现的净化项补充检测来源，减少「未挂载」误报。

## Ultra 1.0.1

### 新增

- **关注管理**（漫游设置 → 关注管理）：
  - 多选、全选、按分组筛选与昵称 / UID 搜索。
  - 批量取关、加入分组、移出分组、新建与删除分组。
  - 点击头像查看 UP 空间，点整行勾选。
  - 支持在哔哩哔哩 App 的漫游设置中直接打开，内置登录窗口。

### 修复

- 修复开启「修复 UP 主空间」后，正常 UP 地址打不开、只有已注销 / 被屏蔽 UP 能打开的问题（响应流读取后未写回）。
- 修复关注管理大量下拉时因头像大图缓存与列表不复用 View 导致的卡顿 / 崩溃。
- 取关加入限速（约 1.2~2.0 秒随机间隔），遇到 -352 风控时自动停止并提示剩余项，避免继续触发风控。
- 新增崩溃日志记录（`/sdcard/Android/media/tv.danmaku.bili/crash.log` 与模块包名目录），便于排查闪退。

### 其他

- 提供哔哩哔哩 9.24.0 内置模块版，内置模块方案来自 [JingMatrix/LSPatch](https://github.com/JingMatrix/LSPatch)。

## Ultra 1.0.0

首个公开版本：基于 BiliRoaming 1.7.0 源码适配哔哩哔哩 9.24.0。

### 适配

- 适配哔哩哔哩 Android **9.24.0**（`tv.danmaku.bili`）：
  - 适配新版评论长按菜单（`CommentMoreMenuDialog`、`CommentMoreMenuKt`），支持长按复制增强。
  - 「修复 UP 主空间」适配 9.24.0 的流式响应（`x/v2/space`），被屏蔽的 UP 主空间可修复。
  - 番剧 / 影视区域限制相关逻辑适配新版客户端。
- 兼容哔哩哔哩 HD **2.5.1**（`tv.danmaku.bilibilihd`）：
  - 修复点击「哔哩漫游设置」时崩溃（`Dependency "hidden" not found`）。
  - 修复 `homeUserCenterList` 为空时的崩溃。

### 新增

- **功能检测**（设置 → 功能检测）：查看各功能在当前 B 站版本是否适配、是否生效，以及 Hook 安装 / 触发情况。
- **自动检查更新**：启动时自动检查新版本（约 12 小时一次），可在设置中关闭。
- **首次使用承诺确认**：首次使用需阅读并手动输入承诺内容（禁止粘贴），确认后才会加载模块功能。

### 修复

- 修复接受承诺确认后重启哔哩哔哩仍反复弹出承诺框的问题。
- 修复部分设置项依赖的 `hidden` 开关被提前移除导致的崩溃。
- 修复错误弹窗只显示「哔哩漫游更新了」、看不到具体异常信息的问题。

### 其他

- 项目更名为 **BiliRoamingUltra**，版本号 Ultra1.0.0。
- 应用内项目地址、更新地址等链接改为本仓库（`ImCSG/BiliRoamingUltra`）。
- 作者列表新增 `ImCSG`。
