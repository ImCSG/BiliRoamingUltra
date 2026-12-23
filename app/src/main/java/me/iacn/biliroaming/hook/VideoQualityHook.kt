package me.iacn.biliroaming.hook

import me.iacn.biliroaming.BiliBiliPackage.Companion.instance
import me.iacn.biliroaming.Constant
import me.iacn.biliroaming.utils.*

class VideoQualityHook(classLoader: ClassLoader) : BaseHook(classLoader) {
    companion object {
        private const val AUTO_SWITCH_KEY = "pref_player_mediaSource_quality_auto_switch"
    }

    override fun startHook() {
        if (!sPrefs.getBoolean("main_func", false)) return

        fun halfQnRaw() = qualityPrefValue("half_screen_quality")
        fun fullQnRaw() = qualityPrefValue("full_screen_quality")
        // half_screen_quality == 1 是"跟随全屏/默认"的哨兵值，不是真实 qn。
        fun effectiveHalfQn(): Int = halfQnRaw().let { if (it == 1) fullQnRaw() else it }
        val halfScreenQuality = halfQnRaw()
        val fullScreenQuality = fullQnRaw()
        val effectiveHalfQuality = effectiveHalfQn()
        Log.d(
            "startHook: VideoQuality half=$halfScreenQuality full=$fullScreenQuality " +
                    "effectiveHalf=$effectiveHalfQuality"
        )
        // 全屏与半屏都是默认：什么都不做，完全走 B 站原始逻辑。
        // 这里不能 return 前先装东西，否则「默认」会被误判成未挂载。
        if (fullScreenQuality == 0 && effectiveHalfQuality == 0) return

        val settingCompanion = "tv.danmaku.biliplayerv2.service.setting.IPlayerSettingService\$Companion"
            .findClassOrNull(mClassLoader)
        Log.d("VideoQuality settingCompanion=${settingCompanion != null}")
        // 9.24.0+：新播放器（Theseus）初始化清晰度时 pin1.a() 先看
        // PlayerSettingHelper.isQualityAutoSwitch()，为 true 时直接选“自动”，
        // 不再走 getDefaultQuality()，导致全屏清晰度设置被无视。
        val playerSettingHelper =
            "com.bilibili.playerbizcommon.utils.PlayerSettingHelper"
                .findClassOrNull(mClassLoader)
        Log.d("VideoQuality isQualityAutoSwitch=${playerSettingHelper != null}")

        if (fullScreenQuality == 0) {
            // 全屏清晰度 = 默认：应保持 B 站的“自动画质”。
            // 修复「改回默认后卡 480p、不再自动」：旧实现只要半屏设了值也会强制关闭自动开关，
            // 而且 putBoolean 拦截会把 false 持久化写回 B 站设置，导致改回默认后自动一直关着。
            // 这里默认时反过来确保自动画质为开（并顺带修复被写坏的持久化值）。
            settingCompanion?.hookBeforeMethod(
                "putBoolean", String::class.java, Boolean::class.java
            ) { param ->
                if (param.args[0] == AUTO_SWITCH_KEY) {
                    param.args[1] = true
                }
            }
            settingCompanion?.hookAfterMethod(
                "getBoolean", String::class.java, Boolean::class.javaPrimitiveType
            ) { param ->
                if (param.args[0] == AUTO_SWITCH_KEY) {
                    param.result = true
                }
            }
            playerSettingHelper?.replaceMethod("isQualityAutoSwitch") { true }
        } else {
            // 全屏指定了清晰度：关闭自动画质，并把默认清晰度改成设定值。
            settingCompanion?.hookBeforeMethod(
                "putBoolean", String::class.java, Boolean::class.java
            ) { param ->
                if (param.args[0] == AUTO_SWITCH_KEY) {
                    param.args[1] = false
                }
            }
            settingCompanion?.hookAfterMethod(
                "getBoolean", String::class.java, Boolean::class.javaPrimitiveType
            ) { param ->
                if (param.args[0] == AUTO_SWITCH_KEY) {
                    param.result = false
                }
            }
            playerSettingHelper?.replaceMethod("isQualityAutoSwitch") { false }
            // 9.8.0+: 播放器画质为“自动”时会调用 setUserQn(0)，这里强制成设定值；
            // 同时关闭自动画质切换，避免随后又被 ABR 改回
            val abrClass = "tv.danmaku.videoplayer.coreV2.ABRManagerKt"
                .findClassOrNull(mClassLoader)
            Log.d("VideoQuality ABRManagerKt=${abrClass != null}")
            abrClass?.hookBeforeMethod("setUserQn", Int::class.java) { param ->
                if (param.args[0] == 0) param.args[0] = fullScreenQuality
            }
            instance.playerSettingHelperClass?.replaceMethod(instance.getDefaultQn()) { fullScreenQuality }
            // HD 2.5.0 的播放策略有一项「优先使用杜比/HDR」：云配置开启时会用
            // [杜比视界, HDR Vivid, HDR] 覆盖掉默认清晰度，导致设了 8K 仍选 HDR。
            // 模块明确指定了清晰度时应优先保证用户选择，这里在 HD 上关闭该优先级。
            if (packageName == Constant.HD_PACKAGE_NAME) {
                val priorityDolbyHdr = "com.bilibili.playerbizcommon.utils.h"
                    .findClassOrNull(mClassLoader)
                val targetMethod = priorityDolbyHdr?.declaredMethods?.firstOrNull {
                    it.name == "e" && it.returnType == Boolean::class.javaPrimitiveType &&
                            it.parameterTypes.contentEquals(
                                arrayOf<Class<*>>(Boolean::class.javaPrimitiveType!!)
                            )
                }
                Log.d("VideoQuality priorityDolbyHdr=$priorityDolbyHdr method=${targetMethod?.name}")
                targetMethod?.let {
                    it.replaceMethod { false }
                }
            }
        }

        // 半屏清晰度（旧播放器钩子；9.24 新播放器类已改名，找不到时静默跳过）
        if (effectiveHalfQuality != 0) {
            instance.playerPreloadHolderClass?.replaceAllMethods(instance.getPreload()) { null }
            instance.playerQualityServices().forEach { (clazz, getDefaultQnThumb) ->
                clazz?.replaceAllMethods(getDefaultQnThumb) { effectiveHalfQuality }
            }
        }

        // 9.8.0：旧版 AutoSupremumQuality 已从 APK 移除，"默认/自动画质的最高值"
        // 改由 bp.video.default_quality_max_qn(_small) 控制。
        // 这里不持久化改写 B 站设置，只覆盖播放器设置服务的读取结果，
        // 禁用模块后立即恢复原值。
        if (settingCompanion != null) {
            val overriddenMaxQnKeys = HashSet<String>()
            runCatching {
                fun overrideQn(key: String?): Int = when (key) {
                    "bp.video.default_quality_max_qn" -> fullQnRaw()
                    "bp.video.default_quality_max_qn_small" -> effectiveHalfQn()
                    else -> 0
                }
                settingCompanion.hookAfterMethod(
                    "getInt", String::class.java, Int::class.javaPrimitiveType
                ) { param ->
                    val key = param.args[0] as? String ?: return@hookAfterMethod
                    val qn = overrideQn(key)
                    if (qn <= 0) return@hookAfterMethod
                    param.result = qn
                    if (overriddenMaxQnKeys.add(key)) {
                        Log.d("VideoQuality: 已覆盖 $key 的读取值 = $qn")
                    }
                }
                settingCompanion.hookAfterMethod(
                    "getLong", String::class.java, Long::class.javaPrimitiveType
                ) { param ->
                    val key = param.args[0] as? String ?: return@hookAfterMethod
                    val qn = overrideQn(key)
                    if (qn <= 0) return@hookAfterMethod
                    param.result = qn.toLong()
                    if (overriddenMaxQnKeys.add(key)) {
                        Log.d("VideoQuality: 已覆盖 $key 的读取值 = $qn(long)")
                    }
                }
                settingCompanion.hookAfterMethod(
                    "getString", String::class.java, String::class.java
                ) { param ->
                    val key = param.args[0] as? String ?: return@hookAfterMethod
                    val qn = overrideQn(key)
                    if (qn <= 0) return@hookAfterMethod
                    param.result = qn.toString()
                    if (overriddenMaxQnKeys.add(key)) {
                        Log.d("VideoQuality: 已覆盖 $key 的读取值 = $qn(string)")
                    }
                }
                Log.d(
                    "VideoQuality: default_quality_max_qn 覆盖已安装" +
                            " (full=$fullScreenQuality half=$effectiveHalfQuality)"
                )
            }.onFailure { Log.e("VideoQuality: default_quality_max_qn 覆盖安装失败: $it") }
        } else {
            Log.d("VideoQuality: IPlayerSettingService Companion 缺失，跳过 default_quality_max_qn 覆盖")
        }

        instance.autoSupremumQualityClass?.hookBeforeConstructor(
            *Array(6) { Int::class.javaPrimitiveType }
        ) { param ->
            if (effectiveHalfQuality != 0) {
                param.args[0] = effectiveHalfQuality    // loginHalf

                param.args[3] = effectiveHalfQuality    // unloginHalf
                param.args[4] = effectiveHalfQuality    // unloginFull
                param.args[5] = effectiveHalfQuality    // unloginMobileFull
            }
            if (fullScreenQuality != 0) {
                param.args[1] = fullScreenQuality       // loginFull
                param.args[2] = fullScreenQuality       // loginMobileFull
            }
        }
        instance.qualityStrategyProviderClass?.hookBeforeMethod(
            instance.selectQuality(),
            instance.autoSupremumQualityClass,
            Boolean::class.javaPrimitiveType,           // isFullscreen
            Boolean::class.javaPrimitiveType            // isVideoPortrait
        ) { param ->
            // videoQuality = when {
            //     isVideoPortrait && isFullscreen -> loginFull
            //     isVideoPortrait && !isFullscreen -> unloginFull
            //     isFullscreen -> loginHalf
            //     else -> unloginHalf
            // }
            param.args[2] = true
        }
    }
}
