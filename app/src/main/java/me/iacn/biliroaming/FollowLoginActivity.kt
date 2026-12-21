@file:Suppress("DEPRECATION")

package me.iacn.biliroaming

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 内嵌 WebView 登录页：登录哔哩哔哩后，把 Cookie 存到 SharedPreferences，
 * 供 FollowManageActivity 调用关注相关的 Web API。
 */
class FollowLoginActivity : Activity() {
    companion object {
        const val PREFS_NAME = "follow_manager"
        const val KEY_COOKIE = "cookie"
        const val RESULT_LOGIN_OK = 10
        private const val LOGIN_URL = "https://passport.bilibili.com/login"
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }

    private lateinit var webView: WebView
    private val handler = Handler(Looper.getMainLooper())
    private var finished = false

    private val pollCookie = object : Runnable {
        override fun run() {
            if (finished) return
            val cookie = buildCookie()
            if (cookie != null) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                    .putString(KEY_COOKIE, cookie).commit()
                finished = true
                setResult(RESULT_LOGIN_OK)
                finish()
                return
            }
            handler.postDelayed(this, 500)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildCookie(): String? {
        val cm = CookieManager.getInstance()
        val domains = listOf(
            "https://www.bilibili.com",
            "https://api.bilibili.com",
            "https://passport.bilibili.com",
            "https://passport.bilibili.com/login",
            "https://m.bilibili.com",
        )
        val merged = LinkedHashMap<String, String>()
        for (d in domains) {
            val c = cm.getCookie(d) ?: continue
            for (part in c.split(';')) {
                val kv = part.trim()
                val idx = kv.indexOf('=')
                if (idx <= 0) continue
                merged[kv.substring(0, idx)] = kv.substring(idx + 1)
            }
        }
        val sess = merged["SESSDATA"]
        val csrf = merged["bili_jct"]
        if (sess.isNullOrEmpty() || csrf.isNullOrEmpty()) return null
        val sb = StringBuilder()
        for ((k, v) in merged) {
            if (sb.isNotEmpty()) sb.append("; ")
            sb.append(k).append('=').append(v)
        }
        return sb.toString()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            removeAllCookies(null)
            flush()
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(12), dp(6))
            setBackgroundColor(Color.WHITE)
        }
        topBar.addView(Button(this).apply {
            text = "返回"
            textSize = 13f
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), dp(4), dp(10), dp(4))
            isAllCaps = false
            setOnClickListener { finish() }
        })
        topBar.addView(TextView(this).apply {
            text = "登录哔哩哔哩"
            textSize = 16f
            setTextColor(Color.parseColor("#1A1A1A"))
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(topBar)

        webView = WebView(this)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            userAgentString = MOBILE_UA
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return true
                return !(url.startsWith("http://") || url.startsWith("https://"))
            }

            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                return !(url?.startsWith("http://") == true || url?.startsWith("https://") == true)
            }
        }
        root.addView(webView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(0, bars.top, 0, bars.bottom)
                insets
            }
        }
        webView.loadUrl(LOGIN_URL)
        handler.postDelayed(pollCookie, 800)
    }

    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        finished = true
        handler.removeCallbacksAndMessages(null)
        if (this::webView.isInitialized) {
            try {
                webView.stopLoading()
                webView.destroy()
            } catch (_: Throwable) {
            }
        }
        super.onDestroy()
    }
}
