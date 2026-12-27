package me.iacn.biliroaming.hook

import me.iacn.biliroaming.utils.Log
import me.iacn.biliroaming.utils.hookBeforeAllConstructors
import me.iacn.biliroaming.utils.hookBeforeMethod

/**
 * 离线缓存鉴权放行（9.24+ 手机版 / HD 2.5.x）。
 *
 * 下载/缓存任务开始前会单独调用缓存鉴权接口
 * （pgc/player/api/v2/cache/play、ViewMoss.cacheAuthentication 等），
 * 地区限制的外区番剧会返回 EpAreaLimited / ChargeError，任务直接失败并显示
 * “该视频在当前地区无法下载”，与播放 playurl 是否解锁无关。
 *
 * 漫游已解锁外区播放，这里把鉴权结果统一改写为 Pass：
 * 1. AuthCode 的 code→枚举映射：各版本方法名不同（9.24 model/model/a.a(int)、
 *    HD model/model/a.c(int) → AuthCode$a.a(int)），统一扫单 int 参数返回 AuthCode
 *    的方法，兜底一律返回 Pass（修复已写入数据库的错误 authCode）；
 * 2. AuthCode 结果数据类构造器：9.24 为 okb，HD 为 video.biz.offline.list.logic.model.b，
 *    构造时把 AuthCode 换成 Pass；
 * 3. HD 的 VerificationCode 鉴权路径：OfflineServiceManager 的校验方法与结果类构造器、
 *    viewunite.v1.CachePlayAvRly.getCode() 一律放行。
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
        hookAuthCodeMapper(authCodeClass, pass)
        hookAuthCodeHolders(authCodeClass, pass)
        hookVerificationCode()
    }

    /** 把 code→AuthCode 的映射方法统一改成返回 Pass。 */
    private fun hookAuthCodeMapper(authCodeClass: Class<*>, pass: Any) {
        var hooked = 0
        listOf(
            "video.biz.offline.base.model.model.a",
            "video.biz.offline.base.model.model.AuthCode\$a"
        ).forEach { name ->
            val clazz = runCatching { mClassLoader.loadClass(name) }.getOrNull()
                ?: return@forEach
            clazz.declaredMethods.filter {
                it.parameterCount == 1 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        authCodeClass.isAssignableFrom(it.returnType)
            }.forEach { method ->
                runCatching {
                    method.hookBeforeMethod { param ->
                        val code = param.args[0]
                        if (code != 0) Log.d("OfflineAuthHook: authCode($code) -> Pass")
                        param.result = pass
                    }
                    hooked++
                    Log.d("OfflineAuthHook: mapper ${clazz.name}.${method.name}(int) hooked")
                }.onFailure { Log.e("OfflineAuthHook: hook ${clazz.name}.${method.name} failed: $it") }
            }
        }
        if (hooked == 0) Log.d("OfflineAuthHook: AuthCode 映射方法不存在")
    }

    /** 把携带 AuthCode 的鉴权结果类构造器里的 AuthCode 换成 Pass。 */
    private fun hookAuthCodeHolders(authCodeClass: Class<*>, pass: Any) {
        listOf(
            "okb",
            "video.biz.offline.list.logic.model.b"
        ).forEach { name ->
            val clazz = runCatching { mClassLoader.loadClass(name) }.getOrNull()
                ?: return@forEach
            runCatching {
                clazz.hookBeforeAllConstructors { param ->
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
                Log.d("OfflineAuthHook: ${clazz.name} 鉴权结果放行已安装")
            }.onFailure { Log.e("OfflineAuthHook: hook ${clazz.name} 构造器失败: $it") }
        }
    }

    /** HD 2.5.x 的 VerificationCode 鉴权路径。 */
    private fun hookVerificationCode() {
        val codeClass = runCatching {
            mClassLoader.loadClass("com.bilibili.videodownloader.model.VerificationCode")
        }.getOrNull() ?: return
        val pass = runCatching { codeClass.getField("Pass").get(null) }.getOrNull() ?: return

        val managerName = "tv.danmaku.bili.ui.offline.api.OfflineServiceManager"
        val manager = runCatching { mClassLoader.loadClass(managerName) }.getOrNull()
        if (manager != null) {
            // 校验方法（HD 2.5.0 为 e(VerificationCode): Boolean）：一律返回 true
            manager.declaredMethods.filter {
                it.parameterCount == 1 && it.parameterTypes[0] == codeClass &&
                        (it.returnType == Boolean::class.javaPrimitiveType ||
                                it.returnType == java.lang.Boolean::class.java)
            }.forEach { method ->
                runCatching {
                    method.hookBeforeMethod { param ->
                        Log.d("OfflineAuthHook: ${manager.simpleName}.${method.name}(${param.args[0]}) -> true")
                        param.result = true
                    }
                }.onFailure { Log.e("OfflineAuthHook: hook ${method.name} failed: $it") }
            }
            // 结果类构造器（HD 2.5.0 为 OfflineServiceManager$a(J, VerificationCode)）：ChargeError -> Pass
            val resultClass = runCatching {
                mClassLoader.loadClass("$managerName\$a")
            }.getOrNull()
            resultClass?.let { result ->
                runCatching {
                    result.hookBeforeAllConstructors { param ->
                        val args = param.args
                        for (i in args.indices) {
                            val arg = args[i]
                            if (arg != null && codeClass.isInstance(arg) && arg !== pass) {
                                Log.d("OfflineAuthHook: verification $arg -> Pass")
                                args[i] = pass
                            }
                        }
                    }
                    Log.d("OfflineAuthHook: ${result.name} 鉴权结果放行已安装")
                }.onFailure { Log.e("OfflineAuthHook: hook ${result.name} 构造器失败: $it") }
            }
        }

        // ViewMoss.cacheAuthentication 的回复解析后，CachePlayAvRly.getCode() 一律返回 PLAY
        // （OfflineServiceManager 依据它决定 Pass / ChargeError）
        val play = runCatching {
            mClassLoader.loadClass("com.bapis.bilibili.app.viewunite.v1.CacheCode")
                .getField("PLAY").get(null)
        }.getOrNull()
        val rlyClass = runCatching {
            mClassLoader.loadClass("com.bapis.bilibili.app.viewunite.v1.CachePlayAvRly")
        }.getOrNull()
        if (play != null && rlyClass != null) {
            rlyClass.declaredMethods.firstOrNull {
                it.name == "getCode" && it.parameterCount == 0
            }?.let { method ->
                runCatching {
                    method.hookBeforeMethod { param -> param.result = play }
                    Log.d("OfflineAuthHook: CachePlayAvRly.getCode -> PLAY 已安装")
                }.onFailure { Log.e("OfflineAuthHook: hook CachePlayAvRly.getCode failed: $it") }
            }
        } else {
            Log.d("OfflineAuthHook: VerificationCode/CachePlayAvRly 不存在，跳过 HD 路径")
        }
    }
}
