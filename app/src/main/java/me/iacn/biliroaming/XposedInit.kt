package me.iacn.biliroaming

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.res.Resources
import android.content.res.XModuleResources
import android.os.Build
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.future.future
import me.iacn.biliroaming.hook.*
import me.iacn.biliroaming.hook.KotlinxJsonHook
import me.iacn.biliroaming.utils.*
import java.util.concurrent.CompletableFuture


/**
 * Created by iAcn on 2019/3/24
 * Email i@iacn.me
 */
class XposedInit : IXposedHookLoadPackage, IXposedHookZygoteInit {
    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        modulePath = startupParam.modulePath
        moduleRes = getModuleRes(modulePath)
    }

    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        if (BuildConfig.APPLICATION_ID == lpparam.packageName) {
            MainActivity.Companion::class.java.name.replaceMethod(
                lpparam.classLoader,
                "isModuleActive"
            ) { true }
            return
        }
        if (!Constant.BILIBILI_PACKAGE_NAME.containsValue(lpparam.packageName) &&
            "tv.danmaku.bili.MainActivityV2".findClassOrNull(lpparam.classLoader) == null
        ) return
        CrashLogger.install(
            "/sdcard/Android/media/tv.danmaku.bili/crash.log",
            lpparam.processName ?: lpparam.packageName
        )
        Instrumentation::class.java.hookBeforeMethod(
            "callApplicationOnCreate",
            Application::class.java
        ) { param ->
            // Hook main process and download process
            FeatureTracker.reset()
            // 未接受使用承诺：只挂主进程的承诺输入弹窗，其余功能 hook 一律不装
            if (!PledgeGate.isAccepted()) {
                if (!lpparam.processName.contains(":")) {
                    Log.d("Pledge not accepted, showing pledge dialog")
                    PledgeGate.install()
                }
                return@hookBeforeMethod
            }
            when {
                !lpparam.processName.contains(":") -> {
                    val hooksBeginAt = android.os.SystemClock.elapsedRealtime()
                    if (shouldSaveLog) {
                        startLog()
                    }
                    Log.d("BiliBili process launched ...")
                    Log.d("BiliRoaming version: ${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) from $modulePath${if (isBuiltIn) "(BuiltIn)" else ""}")
                    Log.d("Bilibili version: ${getPackageVersion(lpparam.packageName)} (${if (is64) "64" else "32"}bit)")
                    Log.d("SDK: ${Build.VERSION.RELEASE}(${Build.VERSION.SDK_INT}); Phone: ${Build.BRAND} ${Build.MODEL}")
                    Log.d("Config: ${sPrefs.all}")
                    XposedBridge.log(
                        "BiliRoaming ${BuildConfig.VERSION_NAME} loaded in ${lpparam.processName}, " +
                                "bilibili ${getPackageVersion(lpparam.packageName)}"
                    )
                    Log.toast(
                        "哔哩漫游已激活${
                            if (sPrefs.getBoolean("main_func", false) &&
                                (!sPrefs.getString("hk_server", null).isNullOrEmpty() ||
                                        !sPrefs.getString("th_server", null).isNullOrEmpty() ||
                                        !sPrefs.getString("tw_server", null).isNullOrEmpty() ||
                                        !sPrefs.getString("cn_server", null).isNullOrEmpty())
                            ) ""
                            else "。\n但未启用番剧解锁功能，请检查解析服务器设置。"
                        }\n请勿在B站任何地方宣传漫游。\n漫游插件开源免费，谨防被骗。"
                    )

                    country = MainScope().future(Dispatchers.IO) {
                        when (fetchJson(Constant.zoneUrl)?.optJSONObject("data")?.optInt("country_code", 0)?.or(0)) {
                            86 -> "cn"
                            852, 853 -> "hk"
                            886 -> "tw"
                            else -> "global"
                        }.also { Log.d("当前地区: $it") }
                    }

                    BiliBiliPackage(lpparam.classLoader, param.args[0] as Context)
                    
                    // 按用户开关裁剪 hook：关闭的功能不安装，减少启动与运行期开销
                    val mainEnabled = sPrefs.getBoolean("main_func", false)
                    val copyEnabled = sPrefs.getBoolean("comment_copy", false) ||
                            sPrefs.getBoolean("comment_copy_enhance", false) ||
                            sPrefs.getBoolean("copy_comment", false)
                    if (BuildConfig.DEBUG) {
                        startHook { SSLHook(lpparam.classLoader) }
                    }
                    startHook { KillDelayBootHook(lpparam.classLoader) }
                    startHook { HintHook(lpparam.classLoader) }
                    if (mainEnabled) {
                    startHook { BangumiSeasonHook(lpparam.classLoader) }
                    startHook { BangumiPlayUrlHook(lpparam.classLoader) }
                    startHook { OfflineAuthHook(lpparam.classLoader) }
                    startHook { PegasusHook(lpparam.classLoader) }
                    startHook { CustomThemeHook(lpparam.classLoader) }
                    startHook { TeenagersModeHook(lpparam.classLoader) }
                    startHook { JsonHook(lpparam.classLoader) }
                    startHook { GsonHook(lpparam.classLoader) }
                    startHook { KotlinxJsonHook(lpparam.classLoader) }
                    }
                    
                    startHook { SettingHook(lpparam.classLoader) }
                    // 自动点赞、净化分享/小程序分享都是高级设置里的独立开关，不跟主功能开关绑定
                    startHookDeferred { AutoLikeHook(lpparam.classLoader) }
                    startHookDeferred { ShareHook(lpparam.classLoader) }
                    
                    // 自由复制/长按自由复制是独立开关（copy_comment / comment_copy_enhance），
                    // 不应依赖主功能开关 main_func，否则只开复制功能的用户完全不会挂载。
                    if (copyEnabled) {
                        startHook { CopyHook(lpparam.classLoader) }
                        startHookDeferred { CopyCommentHook(lpparam.classLoader) }
                    }
                    if (mainEnabled) {
                    startHook { SplashHook(lpparam.classLoader) }
                    startHook { AdBlockHook(lpparam.classLoader) }
                    startHook { EnvHook(lpparam.classLoader) }
                    startHook { DownloadThreadHook(lpparam.classLoader) }
                    startHookDeferred { MusicNotificationHook(lpparam.classLoader) }
                    startHookDeferred { DrawerHook(lpparam.classLoader) }
                    startHookDeferred { CoverHook(lpparam.classLoader) }
                    startHook { SubtitleHook(lpparam.classLoader) }
                    startHook { LiveRoomHook(lpparam.classLoader) }
                    startHook { QualityHook(lpparam.classLoader) }
                    startHook { DynamicHook(lpparam.classLoader) }
                    startHook { ProtoBufHook(lpparam.classLoader) }
                    startHook { PlayArcConfHook(lpparam.classLoader) }
                    startHook { TryWatchVipQualityHook(lpparam.classLoader) }
                    startHook { AllowMiniPlayHook(lpparam.classLoader) }
                    startHook { StartActivityHook(lpparam.classLoader) }
                    startHook { FullStoryHook(lpparam.classLoader) }
                    startHook { DialogBlurBackgroundHook(lpparam.classLoader) }
                    startHook { PlayerLongPressHook(lpparam.classLoader) }
                    startHook { BlockUpdateHook(lpparam.classLoader) }
                    startHook { VipSectionHook(lpparam.classLoader) }
                    startHookDeferred { CommentImageHook(lpparam.classLoader) }
                    startHook { WebViewHook(lpparam.classLoader) }
                    startHook { P2pHook(lpparam.classLoader) }
                    startHook { DanmakuHook(lpparam.classLoader) }
                    startHook { BangumiPageAdHook(lpparam.classLoader) }
                    startHook { VideoQualityHook(lpparam.classLoader) }
                    startHook { PublishToFollowingHook(lpparam.classLoader) }
                    startHook { UposReplaceHook(lpparam.classLoader) }
                    startHook { SpeedHook(lpparam.classLoader) }
                    startHook { MultiWindowHook(lpparam.classLoader) }
                    startHook { LiveQualityHook(lpparam.classLoader) }
                    startHook { StoryPlayerAdHook(lpparam.classLoader) }
                    startHook { LongPressSpeed(lpparam.classLoader) }
                    }
                    // 自动检查更新（异步，不阻塞启动）
                    runCatching { AutoUpdateChecker.checkIfNeeded() }.onFailure { Log.e(it) }
                    Log.d("HookTime: 全部 hook 安装耗时 = " + (android.os.SystemClock.elapsedRealtime() - hooksBeginAt) + "ms")
                }

                lpparam.processName.endsWith(":web") -> {
                    BiliBiliPackage(lpparam.classLoader, param.args[0] as Context)
                    CustomThemeHook(lpparam.classLoader).insertColorForWebProcess()
                    startHook { WebViewHook(lpparam.classLoader) }
                    startHook { ShareHook(lpparam.classLoader) }
                    startHook { DialogBlurBackgroundHook(lpparam.classLoader) }
                    startHook { RewardAdHook(lpparam.classLoader) }
                }

                lpparam.processName.endsWith(":download") -> {
                    // 下载进程也要把模块日志写进同一个 log.txt，否则 KPlayerMoss 相关日志全部看不到
                    startLogAppend()
                    Log.d("BiliRoaming download process started: ${lpparam.processName}")
                    BiliBiliPackage(lpparam.classLoader, param.args[0] as Context)
                    startHook { BangumiPlayUrlHook(lpparam.classLoader) }
                    Log.d("BiliRoaming download process hooks done")
                }
            }
        }
        lateInitHook = Activity::class.java.hookBeforeMethod("onResume") {
            startLateHook()
            lateInitHook?.unhook()
        }
    }

    @Deprecated(
        "Use startHook(hookerCreater: () -> BaseHook) instead",
        ReplaceWith("startHook { hooker }")
    )
    private fun startHook(hooker: BaseHook) {
        startHook { hooker }
    }

private fun startHook(hookerCreater: () -> BaseHook) {
    var tag = ""
    try {
        val beginAt = android.os.SystemClock.elapsedRealtime()
        val hooker = hookerCreater()
        hookers.add(hooker)
        tag = hooker.javaClass.simpleName
        FeatureTracker.withTag(tag) { hooker.startHook() }
        val cost = android.os.SystemClock.elapsedRealtime() - beginAt
        if (cost >= 10L) {
            Log.d("HookTime: ${tag} = ${cost}ms")
        }
    } catch (e: Throwable) {
            FeatureTracker.failed(tag, e)
            Log.e(e)
            Log.toast("出现错误\n${e.message}\n部分功能可能失效。${e.stackTrace.joinToString("\n")}")
        }
    }

    /** 延迟到首次 Activity.onResume 后再安装（减少启动期安装耗时）。 */
    private fun startHookDeferred(hookerCreater: () -> BaseHook) {
        deferredHookCreators.add(hookerCreater)
    }

    private fun startLateHook() {
        hookers.forEach {
            try {
                FeatureTracker.withTag(it.javaClass.simpleName) { it.lateInitHook() }
            } catch (e: Throwable) {
                FeatureTracker.failed(it.javaClass.simpleName, e)
                Log.e(e)
                Log.toast("出现错误\n${e.message}\n部分功能可能失效。${e.stackTrace.joinToString("\n")}")
            }
        }

    if (deferredHookCreators.isNotEmpty()) {
        val pending = ArrayList(deferredHookCreators)
        deferredHookCreators.clear()
        pending.forEach { creator -> runCatching { startHook(creator) } }
        Log.d("HookTime: 延迟安装 ${pending.size} 个 hook")
    }
    }

    /** 不截断/不轮转日志文件，仅供 :download 等子进程追加写入主进程已建好的 log.txt。 */
    private fun startLogAppend() {
        try {
            if (!shouldSaveLog) return
            logFile.parentFile?.mkdirs()
            if (!logFile.exists()) logFile.createNewFile()
            Log.fileLoggingEnabled = true
            Log.startPeriodicFlush()
        } catch (e: Throwable) {
            null
        }
    }

    private fun startLog() = try {
        // 日志直接写入文件，不依赖 logcat 子进程（部分机型/新系统上 logcat exec 会静默失败）
        if (logFile.exists()) {
            if (oldLogFile.exists()) {
                oldLogFile.delete()
            }
            logFile.renameTo(oldLogFile)
        }
        logFile.parentFile?.mkdirs()
        logFile.delete()
        logFile.createNewFile()
        Log.fileLoggingEnabled = true
        Log.startPeriodicFlush()
        XposedBridge.log("BiliRoaming log file: ${logFile.absolutePath}")
    } catch (e: Throwable) {
        Log.e(e)
        null
    }

    companion object {
        lateinit var modulePath: String
        lateinit var moduleRes: Resources
        lateinit var country: CompletableFuture<String>

        private val hookers = ArrayList<BaseHook>()
        private val deferredHookCreators = ArrayList<() -> BaseHook>()
        private var lateInitHook: XC_MethodHook.Unhook? = null


        @JvmStatic
        fun getModuleRes(path: String): Resources {
            return XModuleResources.createInstance(path, null)
        }
    }
}
