package me.iacn.biliroaming

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.app.ProgressDialog
import android.widget.Toast
import java.io.File
import me.iacn.biliroaming.utils.callMethodOrNull
import me.iacn.biliroaming.utils.getObjectFieldOrNullAs

/**
 * 在宿主（哔哩哔哩）进程内打开关注管理界面：
 * Cookie 直接取宿主当前登录账号（BiliAccounts.getAccountCookie），
 * 取不到时用宿主 WebView Cookie 兜底，因此无需再次登录。
 */
object FollowManageHost {
    private const val WEB_COOKIE_URL = "https://www.bilibili.com"

    fun show(activity: Activity) {
        val mainHandler = Handler(Looper.getMainLooper())
        val loading = ProgressDialog(activity).apply {
            setMessage("正在读取哔哩哔哩账号信息…")
            setCancelable(false)
        }
        runCatching { loading.show() }

        // WebView Cookie 需在主线程取
        val webCookie = runCatching {
            CookieManager.getInstance().getCookie(WEB_COOKIE_URL)
        }.getOrNull()

        Thread {
            val accountCookie = runCatching { readAccountCookie() }.getOrNull()
            val cookie = mergeCookies(accountCookie, webCookie)
            FollowDebug.log(
                "show: web=${cookieNames(webCookie)} account=${cookieNames(accountCookie)} " +
                    "merged=${cookieNames(cookie)}"
            )
            mainHandler.post {
                runCatching { loading.dismiss() }
                if (cookie.isEmpty() || !cookie.contains("SESSDATA=")) {
                    Toast.makeText(
                        activity,
                        "未能读取到哔哩哔哩登录信息，请先在哔哩哔哩登录",
                        Toast.LENGTH_LONG
                    ).show()
                    return@post
                }
                showPanel(activity, cookie)
            }
        }.start()
    }

    private fun showPanel(activity: Activity, cookie: String) {
        val dialog = Dialog(activity, android.R.style.Theme_Material_Light_NoActionBar)
        val panel = FollowManagePanel(
            host = activity,
            cookieProvider = { cookie },
            loginRequester = null,
            cookieClearer = {},
            onExitRequest = { runCatching { dialog.dismiss() } },
            showLogout = false,
        )
        dialog.setContentView(panel.createView())
        dialog.setOnShowListener {
            dialog.window?.setLayout(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            dialog.window?.setBackgroundDrawable(ColorDrawable(Color.WHITE))
        }
        dialog.setOnDismissListener {
            runCatching { panel.destroy() }
        }
        runCatching { dialog.show() }.onFailure {
            FollowDebug.log("dialog.show failed: $it")
            Toast.makeText(activity, "打开关注管理失败：${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** 反射读取 B站当前登录账号的 CookieInfo.cookies（List<CookieBean>）。 */
    private fun readAccountCookie(): String {
        val accounts = BiliBiliPackage.instance.biliAccounts ?: return ""
        val info = accounts.callMethodOrNull("getAccountCookie") ?: return ""
        val cookies = info.getObjectFieldOrNullAs<List<*>>("cookies") ?: return ""
        return cookies.mapNotNull { bean ->
            val name = bean?.getObjectFieldOrNullAs<String>("name")
            val value = bean?.getObjectFieldOrNullAs<String>("value")
            if (!name.isNullOrEmpty() && value != null) "$name=$value" else null
        }.joinToString("; ")
    }

    private fun cookieNames(header: String?): String =
        header?.split(';')?.mapNotNull { it.trim().substringBefore('=').takeIf(String::isNotEmpty) }?.joinToString(",") ?: ""

    /** 账号 Cookie 优先，WebView Cookie 补缺。 */
    private fun mergeCookies(primary: String?, fallback: String?): String {
        val map = LinkedHashMap<String, String>()
        fun putAll(header: String?) {
            header?.split(';')?.forEach { part ->
                val p = part.trim()
                if (p.isEmpty()) return@forEach
                val eq = p.indexOf('=')
                if (eq <= 0) return@forEach
                val name = p.substring(0, eq).trim()
                val value = p.substring(eq + 1).trim()
                map.putIfAbsent(name, value)
            }
        }
        putAll(primary)
        putAll(fallback)
        return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }
}

/** 关注管理排障日志（写到 external media 目录，便于出问题时直接读取）。 */
internal object FollowDebug {
    private const val TAG = "BiliRoamingFollow"
    private val files = listOf(
        File("/sdcard/Android/media/tv.danmaku.bili/follow-debug.log"),
        File("/sdcard/Android/media/me.iacn.biliroaming/follow-debug.log")
    )

    fun log(msg: String) {
        val line = "${System.currentTimeMillis()} $msg"
        runCatching { android.util.Log.e(TAG, msg) }
        for (file in files) {
            val ok = runCatching {
                file.parentFile?.mkdirs()
                file.appendText(line + "\n")
            }.isSuccess
            if (ok) break
        }
    }
}
