package me.iacn.biliroaming

import android.os.Build
import me.iacn.biliroaming.utils.FeatureTracker
import me.iacn.biliroaming.utils.UposReplaceHelper
import me.iacn.biliroaming.utils.getPackageVersion
import me.iacn.biliroaming.utils.qualityPrefValue
import me.iacn.biliroaming.utils.sPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 功能检测：把「这个功能在当前 B 站版本到底有没有适配、有没有生效」变成能直接看的清单。
 *
 * 数据来源：
 *  - 各功能对应的 Hook 类标签（FeatureTracker 统计安装尝试/成功/失败次数与运行期触发次数）
 *  - 各 Hook startHook 里的开关判断（这里用相同的偏好键复现「是否启用」）
 *
 * 判定：
 *  - 未启用：开关没开，不参与检测
 *  - 已生效：Hook 安装成功且运行期触发过
 *  - 已适配 · 待触发：Hook 安装成功，但还没有触发过（比如还没进对应页面）
 *  - 部分适配 · 待触发：部分方法安装成功，部分失败（版本结构变化）
 *  - 不适配：启用了但所有 Hook 都安装失败，或一个都没装上
 */
object FeatureCheck {
    enum class State(val label: String, val icon: String) {
        ACTIVE("已生效", "✓"),
        PENDING("已适配 · 待触发", "○"),
        PARTIAL("部分适配 · 待触发", "◐"),
        FAILED("不适配", "✗"),
        NOT_INSTALLED("未挂载", "?"),
        DISABLED("未启用", "－")
    }

    class Feature(
        val category: String,
        val name: String,
        val tags: List<String>,
        val desc: String = "",
        val enabled: () -> Boolean
    )

    class Result(
        val feature: Feature,
        val state: State,
        val attempted: Int,
        val installed: Int,
        val failed: Int,
        val hits: Int,
        val errors: List<String>
    ) {
        val detail: String
            get() = when (state) {
                State.DISABLED -> "未启用（在设置中打开后才会挂载）"
                State.NOT_INSTALLED -> "已启用，但未检测到 Hook 安装记录（当前版本可能已改动）"
                else -> buildString {
                    append("安装成功 ").append(installed).append("/").append(attempted)
                    if (failed > 0) append("，失败 ").append(failed)
                    append("，运行触发 ").append(hits).append(" 次")
                    if (feature.desc.isNotEmpty()) {
                        append("\n")
                        append(feature.desc)
                    }
                    if (errors.isNotEmpty()) {
                        append("\n")
                        errors.take(2).forEach { append("! ").append(it).append("  ") }
                    }
                }
            }
    }

    // 与 Hook 里读取偏好完全一致，避免类型不一致时崩溃
    private fun spBool(key: String, default: Boolean = false): Boolean =
        runCatching { sPrefs.getBoolean(key, default) }.getOrDefault(default)

    private fun spInt(key: String, default: Int): Int =
        runCatching { sPrefs.getInt(key, default) }.getOrDefault(default)

    private fun spStr(key: String, default: String): String =
        runCatching { sPrefs.getString(key, default) }.getOrNull() ?: default

    private fun spSet(key: String): Set<String> =
        runCatching { sPrefs.getStringSet(key, emptySet()) }.getOrNull() ?: emptySet()

    private fun mainOn() = spBool("main_func")

    private fun hiddenOn() = mainOn() && spBool("hidden")

    private fun quality(key: String): Int = runCatching { qualityPrefValue(key) }.getOrDefault(0)

    private val dynamicAny: () -> Boolean = {
        spBool("customize_dynamic_all_rm_topic") || spBool("customize_dynamic_all_rm_up") ||
                spBool("customize_dynamic_all_rm_live") || spBool("customize_dynamic_video_rm_up") ||
                spBool("customize_dynamic_rm_blocked") || spBool("customize_dynamic_rm_ad_link") ||
                spBool("filter_apply_to_video") || spBool("prefer_video_tab") ||
                spBool("dynamic_content_regex_mode") ||
                spSet("customize_dynamic_keyword_content").isNotEmpty() ||
                spSet("customize_dynamic_keyword_upname").isNotEmpty() ||
                spSet("customize_dynamic_keyword_uid").isNotEmpty() ||
                spSet("customize_dynamic_type").isNotEmpty()
    }

    private val protoBufHiddenAny: () -> Boolean = {
        spBool("purify_search") || spBool("purify_city") || spBool("purify_campus") ||
                spBool("remove_video_cmd_dms") || spBool("block_comment_guide") ||
                spBool("remove_video_honor") || spBool("remove_video_UgcSeason") ||
                spBool("remove_up_vip_label") || spBool("block_live_order") ||
                spBool("block_word_search") || spBool("block_modules") ||
                spBool("block_upper_recommend_ad", true) || spBool("block_video_comment") ||
                spBool("replace_story_video") || spBool("disable_main_page_story")
    }

    private val features: List<Feature> by lazy {
        listOf(
            // ---------- 解锁与播放 ----------
            Feature("解锁与播放", "番剧 / 影视解锁", listOf("BangumiSeasonHook", "BangumiPlayUrlHook"),
                "解析服务器解锁港澳台及海外番剧、影视", { mainOn() }),
            Feature("解锁与播放", "解除播放限制", listOf("PlayArcConfHook"),
                "解除部分视频的试看 / 区域播放限制", { mainOn() && spBool("play_arc_conf") }),
            Feature("解锁与播放", "小窗播放限制解除", listOf("AllowMiniPlayHook"),
                "", { mainOn() && spBool("allow_mini_play") }),
            Feature("解锁与播放", "禁用试看大会员清晰度", listOf("TryWatchVipQualityHook"),
                "", { mainOn() && spBool("disable_try_watch_vip_quality") }),
            Feature("解锁与播放", "禁止长按加速", listOf("PlayerLongPressHook"),
                "长按画面不再 3 倍速播放", { mainOn() && spBool("forbid_player_long_click_accelerate") }),
            Feature("解锁与播放", "字幕增强", listOf("SubtitleHook"),
                "自定义字幕样式 / 自动生成字幕",
                { mainOn() && (spBool("custom_subtitle") || spBool("auto_generate_subtitle")) }),
            Feature("解锁与播放", "关闭青少年模式弹窗", listOf("TeenagersModeHook"),
                "", { mainOn() && spBool("teenagers_mode_dialog") }),
            Feature("解锁与播放", "禁用多窗口检测", listOf("MultiWindowHook"),
                "", { mainOn() && spBool("fake_non_multiwindow") }),

            // ---------- 画质与倍速 ----------
            Feature("画质与倍速", "视频清晰度增强", listOf("VideoQualityHook"),
                "默认清晰度 / 清晰度列表增强",
                { mainOn() && (quality("half_screen_quality") != 0 || quality("full_screen_quality") != 0) }),
            Feature("画质与倍速", "直播清晰度", listOf("LiveQualityHook"),
                "", { mainOn() && quality("live_quality") > 0 }),
            Feature("画质与倍速", "默认播放倍速", listOf("SpeedHook"),
                "", { mainOn() && spInt("default_speed", 100) != 100 }),
            Feature("画质与倍速", "长按倍速", listOf("LongPressSpeed"),
                "", { mainOn() && spInt("long_press_speed", 300) != 300 }),

            // ---------- 界面美化 ----------
            Feature("界面美化", "自定义主题", listOf("CustomThemeHook"),
                "", { mainOn() && spBool("custom_theme") }),
            Feature("界面美化", "自定义开屏", listOf("SplashHook", "JsonHook"),
                "自定义开屏图 / Logo / 深色开屏",
                {
                    mainOn() && (spBool("custom_splash") || spBool("custom_splash_logo") ||
                            spBool("full_splash") || spBool("auto_dark_splash"))
                }),
            Feature("界面美化", "侧边栏定制", listOf("DrawerHook", "JsonHook"),
                "", { mainOn() && spBool("drawer") }),
            Feature("界面美化", "原生音乐通知", listOf("MusicNotificationHook"),
                "", { mainOn() && spBool("music_notification") }),
            Feature("界面美化", "对话框背景模糊", listOf("DialogBlurBackgroundHook"),
                "", { mainOn() && spBool("dialog_blur_background") }),
            Feature("界面美化", "隐藏首页竖屏故事入口", listOf("FullStoryHook"),
                "", { mainOn() && spBool("disable_story_full") }),
            Feature("界面美化", "隐藏大会员横幅", listOf("VipSectionHook", "JsonHook"),
                "", { mainOn() && spBool("hidden") && spBool("remove_vip_section") }),

            // ---------- 互动与杂项 ----------
            Feature("互动与杂项", "去除长按复制", listOf("CopyHook"),
                "禁用长按直接复制；再开「长按自由复制」可长按自由选择",
                { spBool("comment_copy") || spBool("comment_copy_enhance") }),
            Feature("互动与杂项", "长按评论自由复制", listOf("CopyCommentHook"),
                "评论菜单里的「自由复制」", { spBool("copy_comment") }),
            Feature("互动与杂项", "净化分享", listOf("ShareHook"),
                "去除小程序分享 / 净化分享面板", { spBool("mini_program") || spBool("purify_share") }),
            Feature("互动与杂项", "自动点赞", listOf("AutoLikeHook"),
                "", { spBool("auto_like") }),
            Feature("互动与杂项", "显示 AV 号", listOf("EnvHook"),
                "", { mainOn() && spBool("enable_av") }),
            Feature("互动与杂项", "自定义下载线程数", listOf("DownloadThreadHook"),
                "", { mainOn() && spBool("custom_download_thread") }),
            Feature("互动与杂项", "阻止检查更新", listOf("BlockUpdateHook"),
                "", { mainOn() && spBool("block_update") }),
            Feature("互动与杂项", "保存评论图片", listOf("CommentImageHook"),
                "", { mainOn() && spBool("save_comment_image") }),
            Feature("互动与杂项", "外部浏览器打开链接", listOf("StartActivityHook"),
                "", { mainOn() && spBool("force_browser") }),
            Feature("互动与杂项", "禁止自动勾选转动态", listOf("PublishToFollowingHook"),
                "", { mainOn() && spBool("disable_auto_select") }),
            Feature("互动与杂项", "阻止 PCDN", listOf("P2pHook"),
                "", { mainOn() && (spBool("block_pcdn") || spBool("block_pcdn_live")) }),
            Feature("互动与杂项", "替换 UPOS 服务器", listOf("UposReplaceHook"),
                "",
                {
                    mainOn() && runCatching {
                        UposReplaceHelper.enableUposReplace &&
                                (UposReplaceHelper.forceUpos || UposReplaceHelper.enablePcdnBlock ||
                                        UposReplaceHelper.enableLivePcdnBlock)
                    }.getOrDefault(false)
                }),

            // ---------- 净化（隐藏功能） ----------
            Feature("净化（隐藏功能）", "移除暂停广告", listOf("AdBlockHook"),
                "", { mainOn() && spBool("remove_pause_ad", true) }),
            Feature("净化（隐藏功能）", "视频详情页广告屏蔽", listOf("BangumiPageAdHook"),
                "", { mainOn() && spBool("block_view_page_ads") }),
            Feature("净化（隐藏功能）", "首页 / 推荐净化", listOf("PegasusHook", "JsonHook"),
                "去首页广告 / 自动刷新 / 封面比例",
                { mainOn() && (spBool("hidden") || spBool("remove_home_ads", true) ||
                        spBool("disable_auto_refresh") || spStr("pegasus_cover_ratio", "0") != "0") }),
            Feature("净化（隐藏功能）", "直播净化", listOf("LiveRoomHook", "JsonHook"),
                "去水印 / 禁止切换直播间 / 双击等",
                {
                    mainOn() && (spBool("hide_live_watermark") || spBool("forbid_switch_live_room") ||
                            spBool("disable_live_room_double_click") || spBool("revert_live_room_feed"))
                }),
            Feature("净化（隐藏功能）", "弹幕净化", listOf("DanmakuHook"),
                "弹幕关键词过滤 / 去 VIP 彩色弹幕",
                { mainOn() && (spInt("danmaku_filter_weight", 0) > 0 || spBool("disable_vip_dm_colorful")) }),
            Feature("净化（隐藏功能）", "动态净化", listOf("DynamicHook"),
                "", { hiddenOn() && dynamicAny() }),
            Feature("净化（隐藏功能）", "搜索 / 城市 / 详情页净化", listOf("ProtoBufHook", "JsonHook"),
                "搜索联想、城市、荣誉卡片、评论引导等",
                { hiddenOn() && protoBufHiddenAny() }),
            Feature("净化（隐藏功能）", "竖屏故事广告净化", listOf("StoryPlayerAdHook"),
                "", { mainOn() && spSet("purify_story_video_ad_tags").isNotEmpty() })
        )
    }

    fun check(feature: Feature): Result {
        val enabled = runCatching { feature.enabled() }.getOrDefault(false)
        val stats = feature.tags.mapNotNull { FeatureTracker.statsOrNull(it) }
        var attempted = 0
        var installed = 0
        var failed = 0
        var hits = 0
        val errors = mutableListOf<String>()
        stats.forEach {
            attempted += it.attempted.get()
            installed += it.installed.get()
            failed += it.failed.get()
            hits += it.hits.get()
            errors.addAll(it.errors())
        }
        val state = when {
            !enabled -> State.DISABLED
            hits > 0 -> State.ACTIVE
            installed > 0 && failed > 0 -> State.PARTIAL
            installed > 0 -> State.PENDING
            attempted == 0 -> State.NOT_INSTALLED
            else -> State.FAILED
        }
        return Result(feature, state, attempted, installed, failed, hits, errors)
    }

    fun checkAll(): List<Result> = features.map { check(it) }

    fun summaryLine(results: List<Result>): String {
        val counts = results.groupingBy { it.state }.eachCount()
        return "已生效 ${counts[State.ACTIVE] ?: 0} · 已适配待触发 ${counts[State.PENDING] ?: 0}" +
                " · 部分适配 ${counts[State.PARTIAL] ?: 0} · 不适配 ${counts[State.FAILED] ?: 0}" +
                " · 未挂载 ${counts[State.NOT_INSTALLED] ?: 0} · 未启用 ${counts[State.DISABLED] ?: 0}"
    }

    fun buildReport(): String {
        val results = checkAll()
        val sb = StringBuilder()
        sb.append("哔哩漫游功能检测报告\n")
        sb.append("模块版本: ").append(BuildConfig.VERSION_NAME).append("(").append(BuildConfig.VERSION_CODE).append(")\n")
        sb.append("B站版本: ").append(runCatching { getPackageVersion("tv.danmaku.bili") }.getOrNull() ?: "未知").append("\n")
        sb.append("设备: ").append(Build.BRAND).append(" ").append(Build.MODEL)
            .append(" / Android ").append(Build.VERSION.RELEASE).append("(").append(Build.VERSION.SDK_INT).append(")\n")
        sb.append("检测时间: ")
            .append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())).append("\n")
        sb.append("汇总: ").append(summaryLine(results)).append("\n\n")
        results.groupBy { it.feature.category }.forEach { (category, list) ->
            sb.append("【").append(category).append("】\n")
            list.forEach { r ->
                sb.append(r.state.icon).append(" ").append(r.feature.name)
                    .append("：").append(r.state.label)
                if (r.state != State.DISABLED) {
                    sb.append("（安装 ").append(r.installed).append("/").append(r.attempted)
                        .append("，触发 ").append(r.hits)
                    if (r.failed > 0) sb.append("，失败 ").append(r.failed)
                    sb.append("）")
                }
                sb.append("\n")
                if (r.feature.desc.isNotEmpty() && r.state != State.DISABLED) {
                    sb.append("    ").append(r.feature.desc).append("\n")
                }
                r.errors.take(3).forEach { sb.append("    ! ").append(it).append("\n") }
            }
            sb.append("\n")
        }
        sb.append("【全部 Hook 安装统计】\n")
        FeatureTracker.allStats().toSortedMap().forEach { (tag, s) ->
            sb.append(tag).append(": 安装 ").append(s.installed.get()).append("/").append(s.attempted.get())
                .append("，失败 ").append(s.failed.get()).append("，触发 ").append(s.hits.get()).append("\n")
            s.errors().take(2).forEach { sb.append("    ! ").append(it).append("\n") }
        }
        return sb.toString()
    }
}
