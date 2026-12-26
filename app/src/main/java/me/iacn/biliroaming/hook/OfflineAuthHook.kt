package me.iacn.biliroaming.hook

import me.iacn.biliroaming.utils.Log
import me.iacn.biliroaming.utils.from
import me.iacn.biliroaming.utils.hookBeforeAllConstructors
import me.iacn.biliroaming.utils.hookBeforeMethod

/**
 * 9.24 离线缓存鉴权放行。
 *
 * 9.24 开始，下载/缓存任务开始前会单独调用缓存鉴权接口
 * （pgc/player/api/v2/cache/play、KViewMoss.cacheAuthentication），
 * 地区限制的外区番剧会返回 EpAreaLimited，任务直接失败并显示
 * “该视频在当前地区无法下载”，与播放 playurl 是否解锁无关。
 *
 * 漫游已解锁外区播放，这里把鉴权结果统一改写为 Pass：
 * 1. okb 数据类（id + AuthCode + 是否为充电）的两个构造器，把 AuthCode 换成 Pass；
 * 2. AuthCode 的 code→枚举映射（model/model/a.a(int)）兜底一律返回 Pass，
 *    修复已写入数据库的错误 authCode。
 */
class OfflineAuthHook(classLoader: ClassLoader) : BaseHook(classLoader) {
    override fun startHook() {
        val authCodeClass = runCatching {
            mClassLoader.loadClass("video.biz.offline.base.model.model.AuthCode")
        }.getOrNull() ?: run {
            Log.d("OfflineAuthHook: AuthCode 类不存在，跳过")
            return
        }
        val pass = runCatching { authCodeClass.getField("Pass").get(null) }.getOrNull() ?: run {
            Log.d("OfflineAuthHook: AuthCode.Pass 不存在，跳过")
            return
        }
        val mapper = "video.biz.offline.base.model.model.a".from(mClassLoader)
        mapper?.hookBeforeMethod("a", "int") { param ->
            val code = param.args[0]
            if (code != 0) Log.d("OfflineAuthHook: authCode($code) -> Pass")
            param.result = pass
        } ?: Log.d("OfflineAuthHook: AuthCode 映射类不存在")

        val okb = runCatching { mClassLoader.loadClass("okb") }.getOrNull()
        if (okb != null) {
            okb.hookBeforeAllConstructors { param ->
                val args = param.args
                for (i in args.indices) {
                    val arg = args[i]
                    if (arg != null && authCodeClass.isInstance(arg) && arg !== pass) {
                        val id = args.firstOrNull { it is Long }
                        Log.d("OfflineAuthHook: 缓存鉴权 $arg -> Pass (id=$id)")
                        args[i] = pass
                    }
                }
            }
            Log.d("OfflineAuthHook: Okb 鉴权结果放行已安装")
        } else {
            Log.d("OfflineAuthHook: okb 类不存在，跳过")
        }
    }
}
