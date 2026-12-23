package me.iacn.biliroaming.hook

import android.net.Uri
import android.os.Bundle
import android.os.Looper
import me.iacn.biliroaming.BiliBiliPackage.Companion.instance
import me.iacn.biliroaming.utils.Log
import me.iacn.biliroaming.utils.bv2av
import me.iacn.biliroaming.utils.findClassOrNull
import me.iacn.biliroaming.utils.getObjectField
import me.iacn.biliroaming.utils.getObjectFieldOrNull
import me.iacn.biliroaming.utils.hookAfterMethod
import me.iacn.biliroaming.utils.hookBeforeMethod
import me.iacn.biliroaming.utils.runCatchingOrNull
import me.iacn.biliroaming.utils.sPrefs
import me.iacn.biliroaming.utils.setObjectField
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ShareHook(classLoader: ClassLoader) : BaseHook(classLoader) {
    companion object {
        // b23.tv 及备用短链域名
        private const val SHORT_LINK_HOSTS =
            "b23\\.tv|bili2233\\.cn|bili23\\.cn|bili33\\.cn|bili22\\.cn"

        /**
         * 短链在分享文案中的位置并不固定：可能在结尾，也可能后面还跟着其他文字
         * （9.8.0 起服务端返回的 content 已经不是「短链结尾」的形式了）。
         * 这里匹配文本中任意位置的短链，并把结尾的中文标点排除在 URL 之外。
         */
        private val shortLinkRegex = Regex(
            """(?<![\w.\-/=&?%])(?:(?:https?:)?//)?(?:[\w-]+\.)*(?:$SHORT_LINK_HOSTS)/[^\s"'<>，。；、）】》]*""",
            RegexOption.IGNORE_CASE
        )

        // 短链 -> 直链；同一次分享会多次取 getLink/getContent，缓存后不必反复联网。
        // 做 LRU 上限，避免长期使用后不同视频的短链映射无限累积。
        private val resolvedLinks = object : LinkedHashMap<String, String>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
                size > 64
        }

        // 主线程不能直接联网，放到工作线程最多等这么久
        private const val RESOLVE_TIMEOUT_MS = 1500L

        private const val HTTP_TIMEOUT_MS = 2000
    }

    private var miniProgramEnabled = false
    private var purifyShareEnabled = false

    private fun String.isShortLink(): Boolean = shortLinkRegex.containsMatchIn(this)

    private fun String.withScheme(): String = when {
        startsWith("//") -> "https:$this"
        startsWith("http://", true) || startsWith("https://", true) -> this
        else -> "https://$this"
    }

    // 解析短链时带 query/fragment 有可能不跳转，去掉后再请求
    private fun String.stripQuery(): String = substringBefore('?').substringBefore('#')

    /**
     * 把短链解析成直链：b23.tv 会返回 302 + Location，
     * 正常情况下可以直接拿到 `https://www.bilibili.com/video/BVxxx` 这样的直链。
     */
    private fun resolveShortLink(shortLink: String): String {
        val url = shortLink.trim().trimEnd('?')
        if (url.isEmpty()) return shortLink
        val requestUrl = url.stripQuery()
        synchronized(resolvedLinks) {
            resolvedLinks[url]?.let { return it }
            resolvedLinks[requestUrl]?.let { return it }
        }

        val resolved = localResolve(requestUrl) ?: networkResolve(requestUrl)
        if (resolved.isNullOrBlank() || resolved == requestUrl) return url

        synchronized(resolvedLinks) {
            resolvedLinks[url] = resolved
            resolvedLinks[requestUrl] = resolved
        }
        return resolved
    }

    /**
     * 短链路径本身就是稿件/番剧 id 时（如 b23.tv/BV1xx411c7mD），不必联网就能转换。
     */
    private fun localResolve(url: String): String? {
        val path = runCatchingOrNull { Uri.parse(url.withScheme()).path } ?: return null
        val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
        val id = segments.firstOrNull() ?: return null
        val target = when {
            id.startsWith("BV") && id.length == 12 -> "https://www.bilibili.com/video/$id"
            id.startsWith("av") && id.length > 2 -> "https://www.bilibili.com/video/$id"
            id.startsWith("ep") && id.length > 2 -> "https://www.bilibili.com/bangumi/play/$id"
            id.startsWith("ss") && id.length > 2 -> "https://www.bilibili.com/bangumi/play/$id"
            else -> return null
        }
        return if (segments.size > 1) "$target/${segments.drop(1).joinToString("/")}" else target
    }

    private fun networkResolve(url: String): String? {
        // 分享回调通常在主线程执行，直接联网会抛 NetworkOnMainThreadException，
        // 整个 hook 静默失败、短链原样保留（表现出来的现象就是「净化分享不转换短链」）
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return doResolve(url)
        }
        val latch = CountDownLatch(1)
        var result: String? = null
        val worker = Thread {
            try {
                result = doResolve(url)
            } catch (e: Throwable) {
                Log.d("ShareHook: 解析短链失败 ${e.message}")
            } finally {
                latch.countDown()
            }
        }
        worker.name = "BiliRoaming-ShareResolve"
        worker.isDaemon = true
        worker.start()
        return try {
            latch.await(RESOLVE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            result
        } catch (e: Throwable) {
            null
        }
    }

    private fun doResolve(url: String): String? = try {
        val requestUrl = url.withScheme()
        val conn = URL(requestUrl).openConnection() as? HttpURLConnection
        if (conn == null) {
            null
        } else {
            try {
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = HTTP_TIMEOUT_MS
                conn.readTimeout = HTTP_TIMEOUT_MS
                conn.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
                )
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                when {
                    code !in 300..399 || location.isNullOrBlank() -> null
                    location.startsWith("http", true) -> location
                    else -> URL(URL(requestUrl), location).toString()
                }
            } finally {
                runCatchingOrNull { conn.disconnect() }
            }
        }
    } catch (e: Throwable) {
        Log.d("ShareHook: 解析短链异常 ${e.message}")
        null
    }

    /**
     * 只做净化：去掉分享链接里的追踪参数，保留有用的 p / t / start_progress。
     * p=1 是默认分P，等价于不带 p，直接丢弃；其他分P保留。
     */
    private fun transformUrl(url: String, transformAv: Boolean): String {
        val base = url.substringBefore('?').substringBefore('#')
        val query = url.substringAfter('?', "").substringBefore('#')
        var newBase = base
        if (transformAv) {
            val bv = base.split("/").firstOrNull { it.startsWith("BV") && it.length == 12 }
            if (bv != null) {
                newBase = base.replace(bv, "av${bv2av(bv)}")
            }
        }
        if (query.isEmpty()) return newBase
        val kept = query.split("&").map {
            it.split("=", limit = 2)
        }.filter {
            it.size == 2
        }.mapNotNull {
            when {
                // p=1 是默认分P，直接丢弃；非数字或非 1 的 p 原样保留
                it[0] == "p" -> if (it[1].toIntOrNull() == 1) null else "p=${it[1]}"
                it[0] == "t" -> "t=${it[1]}"
                it[0] == "start_progress" -> it[1].toLongOrNull()?.let { t ->
                    "start_progress=${it[1]}&t=${t / 1000}"
                }
                else -> null
            }
        }.joinToString("&")
        return if (kept.isEmpty()) newBase else "$newBase?$kept"
    }

    /**
     * 把文案里出现的所有短链替换成直链（只清掉追踪参数，不追加任何额外参数）。
     * 解析不出来时保持原样，不做破坏性替换。
     */
    private fun purifyContent(content: String): String {
        if (!content.isShortLink()) return content
        var result = content
        shortLinkRegex.findAll(content).map { it.value }.distinct().forEach { matched ->
            // 文案里的短链后面可能跟着标点，解析时去掉、替换时保留
            val shortLink = matched.trim().trimEnd('?', ',', '.', ';', '!', ')', ']', '}', '"', '\'', '，', '。', '；', '、', '）', '】', '》')
            if (shortLink.isEmpty()) return@forEach
            val suffix = matched.removePrefix(shortLink)
            val resolved = resolveShortLink(shortLink)
            // 没解析成功（还是短链）就保持原样，避免破坏文案
            if (resolved.isShortLink()) return@forEach
            result = result.replace(matched, transformUrl(resolved, miniProgramEnabled) + suffix)
            Log.d("ShareHook: 短链 $shortLink -> $resolved")
        }
        return result
    }

    /**
     * 兜底：交给分享 SDK 之前再净化一次。部分入口（复制链接等）的文案来自页面自己
     * 组装的内容而不是 ShareClickResult，getLink/getContent 上的 hook 覆盖不到。
     */
    private fun handleShareBundle(target: String, bundle: Bundle) {
        val keys = runCatchingOrNull { bundle.keySet().joinToString(",") } ?: ""
        debugLog("handleShareBundle target=$target purify=$purifyShareEnabled mini=$miniProgramEnabled keys=[$keys]")
        // 9.24.0 的视频详情等页面已改用 v2 分享面板：小程序 Bundle 由页面 provider 直接构造，
        // 不再经过 ShareClickResult.getShareMode，所以在这里把 type_min_program 改成普通网页分享。
        if (miniProgramEnabled) {
            val type = runCatchingOrNull { bundle.getString("params_type") }
            if (type == "type_min_program") {
                bundle.putString("params_type", "type_web")
                runCatchingOrNull { bundle.remove("params_program_id") }
                runCatchingOrNull { bundle.remove("params_program_path") }
                val content = runCatchingOrNull { bundle.getString("params_content") }
                if (content != null) {
                    val title = runCatchingOrNull { bundle.getString("params_title") }
                    if (title == "哔哩哔哩") {
                        bundle.putString("params_title", content)
                        bundle.putString("params_content", "由哔哩漫游分享")
                    } else if (content.startsWith("已观看")) {
                        bundle.putString("params_content", "$content\n由哔哩漫游分享")
                    }
                }
                Log.d("ShareHook: v2 分享已取消小程序 ($target)")
            }
        }
        if (!purifyShareEnabled) return
        arrayOf("params_content", "share_description").forEach { key ->
            val value = runCatchingOrNull { bundle.getString(key) } ?: return@forEach
            val purified = purifyContent(value)
            if (purified != value) {
                bundle.putString(key, purified)
                Log.d("ShareHook: 已净化 $key")
            }
        }
        arrayOf("params_target_url", "share_content_url").forEach { key ->
            val value = runCatchingOrNull { bundle.getString(key) } ?: return@forEach
            val resolved = if (value.isShortLink()) {
                val r = resolveShortLink(value.trim())
                if (r.isShortLink()) return@forEach
                r
            } else value
            val purified = transformUrl(resolved, miniProgramEnabled)
            if (purified != value) {
                bundle.putString(key, purified)
                Log.d("ShareHook: 已净化 $key -> $purified")
            }
        }
    }

    /**
     * 9.24.0 新分享域（kntr.common.share）的 Bundle 由 gripper.container.share.a.b() 直接构造，
     * 再交给 l2j.shareTo(target, bundle, callback)，不经过 ShareHelper 实现类。
     * c(ShareModeV1) 负责把分享模式映射成 params_type（6/7 -> type_min_program）。
     */
    private fun hookGripperShare() {
        val gripper = "com.bilibili.gripper.container.share.a".findClassOrNull(mClassLoader) ?: return
        val contentClass = "kntr.common.share.domain.v1.ShareContent".findClassOrNull(mClassLoader)
        if (contentClass != null) {
            runCatchingOrNull {
                gripper.getDeclaredMethod("b", contentClass, String::class.java)
                    .hookAfterMethod { param ->
                        val target = param.args.getOrNull(1) as? String ?: ""
                        (param.result as? Bundle)?.let { handleShareBundle(target, it) }
                    }
            }
        }
        if (miniProgramEnabled) {
            val modeClass = "kntr.common.share.domain.v1.ShareModeV1".findClassOrNull(mClassLoader)
            if (modeClass != null) {
                runCatchingOrNull {
                    gripper.getDeclaredMethod("c", modeClass).hookAfterMethod { param ->
                        if (param.result == "type_min_program") {
                            param.result = "type_web"
                            Log.d("ShareHook: 新分享域已取消小程序")
                        }
                    }
                }
            }
        }
        Log.d("ShareHook: 已 hook 新分享域")
    }

    private fun hookShareBundle() {
        val hooked: MutableSet<Class<*>> = HashSet()

        fun hookImpl(clazz: Class<*>?) {
            if (clazz == null || !hooked.add(clazz)) return
            clazz.hookBeforeMethod("shareTo", String::class.java, Bundle::class.java) { param ->
                val target = param.args.getOrNull(0) as? String ?: ""
                (param.args.getOrNull(1) as? Bundle)?.let { handleShareBundle(target, it) }
            }
            Log.d("ShareHook: 已 hook 分享实现类 ${clazz.name}")
        }

        val v2 = "com.bilibili.lib.sharewrapper.ShareHelperV2".findClassOrNull(mClassLoader)
        if (v2 != null) {
            v2.hookBeforeMethod("shareTo", String::class.java, Bundle::class.java) { param ->
                val target = param.args.getOrNull(0) as? String ?: ""
                (param.args.getOrNull(1) as? Bundle)?.let { handleShareBundle(target, it) }
            }
            // v2 的 shareTo(String) 走的是静态代理实现类自己的 shareTo(String, Bundle)，
            // 不经过 ShareHelperV2.shareTo(String, Bundle)，所以要 hook 实现类本身。
            hookImpl(v2.getObjectFieldOrNull("a")?.javaClass)
        }
        hookImpl("com.bilibili.lib.sharewrapper.a".findClassOrNull(mClassLoader))
    }

    private fun hookPurifyShare() {
        instance.shareClickResultClass?.apply {
            hookAfterMethod("getLink") { param ->
                val link = param.result as? String ?: return@hookAfterMethod
                debugLog("ShareClickResult.getLink -> $link")
                val resolved = if (link.isShortLink()) {
                    val r = resolveShortLink(link.trim())
                    if (r.isShortLink()) return@hookAfterMethod
                    r
                } else link
                val purified = transformUrl(resolved, miniProgramEnabled)
                if (purified == link) return@hookAfterMethod
                param.result = purified
                param.thisObject.setObjectField("link", purified)
                Log.d("ShareHook: 已净化分享链接 -> $purified")
            }

            hookAfterMethod("getContent") { param ->
                val content = param.result as? String ?: return@hookAfterMethod
                debugLog("ShareClickResult.getContent -> ${content.take(120)}")
                val purified = purifyContent(content)
                if (purified == content) return@hookAfterMethod
                param.result = purified
                param.thisObject.setObjectField("content", purified)
            }
        }

        // 分享面板里的「复制链接」直接走分享 SDK 的剪贴板 handler
        hookShareCopy()
    }

    private fun hookShareCopy() {
        // 9.24.0 起「复制链接」的文本由剪贴板工具类接收：copy.a 里的协程
        // d(vg30, ShareLocalContext, Continuation) 取 ShareContent.g 后调 sg30.a(String)。
        // copy.a 中已经没有单参数 String 方法，旧扫描逻辑不会挂上任何 hook。
        val clipboardClass = "sg30".findClassOrNull(mClassLoader)
        if (clipboardClass != null) {
            runCatchingOrNull {
                clipboardClass.getDeclaredMethod("a", String::class.java).hookBeforeMethod { param ->
                    val text = param.args.getOrNull(0) as? String ?: return@hookBeforeMethod
                    debugLog("剪贴板 hook 收到文案: ${text.take(120)}")
                    val purified = purifyContent(text)
                    if (purified != text) {
                        param.args[0] = purified
                        Log.d("ShareHook: 已净化复制的分享文案")
                        debugLog("已净化剪贴板文案 -> ${purified.take(160)}")
                    }
                }
                Log.d("ShareHook: 已 hook 剪贴板工具类")
                debugLog("已 hook 剪贴板工具类")
            }
        }

        // 旧版本兼容：copy handler 自己带单参数 String 方法的实现
        val copyClass = "kntr.common.share.common.handler.copy.a".findClassOrNull(mClassLoader) ?: return
        runCatchingOrNull {
            copyClass.declaredMethods.filter { method ->
                method.parameterCount == 1 && method.parameterTypes[0] == String::class.java
            }.forEach { method ->
                method.hookBeforeMethod { param ->
                    val text = param.args.getOrNull(0) as? String ?: return@hookBeforeMethod
                    val purified = purifyContent(text)
                    if (purified != text) {
                        param.args[0] = purified
                        Log.d("ShareHook: 已净化复制的分享文案")
                    }
                }
            }
        }
    }

    private fun hookMiniProgram() {
        instance.shareClickResultClass?.hookAfterMethod("getShareMode") { param ->
            // ShareMode Definition
            // 1: PARAMS_TYPE_TEXT
            // 2: PARAMS_TYPE_AUDIO
            // 4: PARAMS_TYPE_VIDEO
            // 5: PARAMS_TYPE_IMAGE
            // 6 / 7: PARAMS_TYPE_MIN_PROGRAM
            // 21: PARAMS_TYPE_PURE_IMAGE
            // Others: PARAMS_TYPE_WEB
            if (param.result == 6 || param.result == 7) {
                param.result = 0
                param.thisObject.apply {
                    getObjectField("title")?.takeIf { it == "哔哩哔哩" }?.let {
                        setObjectField("title", getObjectField("content"))
                        setObjectField("content", "由哔哩漫游分享")
                    }
                    getObjectField("content")?.let { it as String }
                        ?.takeIf { it.startsWith("已观看") }?.let { content ->
                            setObjectField("content", "$content\n由哔哩漫游分享")
                        }
                }
            }
        }
    }

    /**
     * 9.24.0 新分享面板（v1 分享域）的小程序判断走的是服务端返回的原始 mode（int）：
     * - kntr.common.share.domain.v1.ShareContent.getMode() 返回 ShareModeV1；
     * - 各渠道 handler（QQ/微信等）在 k(gii2) 里用 tup0.c(Integer) 转成 core.model.ShareMode。
     * 这两个入口都不经过 ShareClickResult.getShareMode，所以只 hook 旧入口不够。
     */
    private fun hookNewShareMode() {
        // 1) 新分享域内容模型的 getMode()
        val contentClass = "kntr.common.share.domain.v1.ShareContent".findClassOrNull(mClassLoader)
        if (contentClass != null) {
            runCatchingOrNull {
                contentClass.getDeclaredMethod("getMode").hookAfterMethod { param ->
                    val mode = param.result as? Enum<*> ?: return@hookAfterMethod
                    if (mode.name != "QQMiniProgram" && mode.name != "WeChatMiniProgram") {
                        return@hookAfterMethod
                    }
                    val link = runCatchingOrNull {
                        mode.javaClass.getDeclaredField("Link").get(null)
                    } ?: return@hookAfterMethod
                    param.result = link
                    rewriteShareContent(param.thisObject)
                    Log.d("ShareHook: 新分享域已取消小程序(${mode.name})")
                    debugLog("ShareContent.getMode ${mode.name} -> Link")
                }
            }
        }

        // 2) 渠道 handler 的 tup0.c(Integer) -> core.model.ShareMode
        val convClass = "tup0".findClassOrNull(mClassLoader)
        if (convClass != null) {
            runCatchingOrNull {
                convClass.getDeclaredMethod("c", Integer::class.java).hookAfterMethod { param ->
                    val mode = param.result as? Enum<*> ?: return@hookAfterMethod
                    if (mode.name != "QQMiniProgram" && mode.name != "WeChatMiniProgram") {
                        return@hookAfterMethod
                    }
                    val link = runCatchingOrNull {
                        mode.javaClass.getDeclaredField("Link").get(null)
                    } ?: return@hookAfterMethod
                    param.result = link
                    Log.d("ShareHook: 渠道分享已取消小程序(${mode.name})")
                    debugLog("tup0.c raw=${param.args.getOrNull(0)} ${mode.name} -> Link")
                }
            }
        }
    }

    private fun rewriteShareContent(content: Any) {
        runCatchingOrNull {
            // ShareContent: b = title, c = content
            val oldTitle = content.getObjectFieldOrNull("b") as? String
            val oldContent = content.getObjectFieldOrNull("c") as? String
            if (oldTitle == "哔哩哔哩") {
                content.setObjectField("b", oldContent)
                content.setObjectField("c", "由哔哩漫游分享")
            } else if (oldContent != null && oldContent.startsWith("已观看")) {
                content.setObjectField("c", "$oldContent\n由哔哩漫游分享")
            }
        }
    }

    private fun debugLog(msg: String) {
        runCatching {
            val f = java.io.File("/sdcard/Android/media/tv.danmaku.bili/br-share.log")
            f.parentFile?.mkdirs()
            java.io.FileOutputStream(f, true).use {
                it.write("${System.currentTimeMillis()} $msg\n".toByteArray())
            }
        }
    }

    override fun startHook() {
        miniProgramEnabled = sPrefs.getBoolean("mini_program", false)
        purifyShareEnabled = sPrefs.getBoolean("purify_share", false)
        debugLog("startHook prefs: purify_share=$purifyShareEnabled mini_program=$miniProgramEnabled")
        if (!miniProgramEnabled && !purifyShareEnabled) return
        Log.d("startHook: ShareHook")

        debugLog("classes: ShareClickResult=${instance.shareClickResultClass != null} ShareHelperV2=${"com.bilibili.lib.sharewrapper.ShareHelperV2".findClassOrNull(mClassLoader) != null} sharewrapper.a=${"com.bilibili.lib.sharewrapper.a".findClassOrNull(mClassLoader) != null} gripper=${"com.bilibili.gripper.container.share.a".findClassOrNull(mClassLoader) != null} sg30=${"sg30".findClassOrNull(mClassLoader) != null} copy.a=${"kntr.common.share.common.handler.copy.a".findClassOrNull(mClassLoader) != null}")
        if (purifyShareEnabled) hookPurifyShare()
        if (miniProgramEnabled) {
            hookMiniProgram()
            hookNewShareMode()
        }
        hookShareBundle()
        hookGripperShare()
    }
}