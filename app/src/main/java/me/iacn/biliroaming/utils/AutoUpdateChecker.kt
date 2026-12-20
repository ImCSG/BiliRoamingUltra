package me.iacn.biliroaming.utils

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import me.iacn.biliroaming.BuildConfig
import me.iacn.biliroaming.R
import me.iacn.biliroaming.XposedInit

/**
 * B 站进程内的自动检查更新。
 *
 * 启动后异步请求最新 release；发现新版本时用 Activity 弹窗提示。
 * 检查结果写入 sPrefs 做 12 小时节流，避免每次启动都请求网络。
 * 仓库为私有或没有 release 时匿名请求拿不到 tag_name，会静默跳过。
 */
object AutoUpdateChecker {
    private const val KEY_AUTO = "auto_check_update"
    private const val KEY_LAST = "auto_update_last_check"
    private const val KEY_SKIP = "auto_update_skip_version"
    private const val INTERVAL_MS = 12L * 60 * 60 * 1000
    private const val DEFAULT_UPDATE_URL =
        "https://github.com/ImCSG/BiliRoamingUltra/releases/latest"

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    @Volatile
    private var pending: UpdateInfo? = null
    @Volatile
    private var resumeHookInstalled = false
    @Volatile
    private var dialogShowing = false

    private data class UpdateInfo(val version: String, val key: String, val body: String)

    private fun normalizeVersion(v: String): String = v.trim()
        .removePrefix("v")
        .removePrefix("V")
        .removePrefix("Ultra")
        .removePrefix("ultra")

    fun checkIfNeeded() {
        if (!sPrefs.getBoolean(KEY_AUTO, true)) return
        val now = System.currentTimeMillis()
        val last = sPrefs.getLong(KEY_LAST, 0L)
        if (last > 0 && now >= last && now - last < INTERVAL_MS) return
        sPrefs.edit().putLong(KEY_LAST, now).apply()
        CurrentActivity.install()
        MainScope().launch {
            val json = runCatching {
                fetchJson(XposedInit.moduleRes.getString(R.string.version_url))
            }.getOrNull() ?: return@launch
            val rawName = json.optString("tag_name").trim().ifEmpty {
                json.optString("name").trim()
            }
            if (rawName.isEmpty()) return@launch
            val newestKey = normalizeVersion(rawName)
            val currentKey = normalizeVersion(BuildConfig.VERSION_NAME)
            if (newestKey.isEmpty() || newestKey == currentKey) return@launch
            if (sPrefs.getString(KEY_SKIP, null) == newestKey) return@launch
            val fullBody = json.optString("body").trim()
            val body = fullBody.substringAfterLast("更新日志\r\n").trim().ifEmpty { fullBody }
            pending = UpdateInfo(rawName.removePrefix("v"), newestKey, body)
            mainHandler.post { showPending() }
        }
    }

    private fun showPending() {
        val info = pending ?: return
        val activity = CurrentActivity.activity
        if (activity != null) {
            showDialog(activity, info)
        } else {
            ensureResumeHook()
        }
    }

    private fun ensureResumeHook() {
        if (resumeHookInstalled) return
        resumeHookInstalled = true
        runCatching {
            Activity::class.java.hookAfterMethod("onResume") { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfterMethod
                val info = pending ?: return@hookAfterMethod
                mainHandler.post { showDialog(activity, info) }
            }
        }.onFailure { Log.e(it) }
    }

    private fun showDialog(activity: Activity, info: UpdateInfo) {
        if (dialogShowing || activity.isFinishing || activity.isDestroyed) return
        dialogShowing = true
        val updateUrl = runCatching {
            XposedInit.moduleRes.getString(R.string.update_url)
        }.getOrNull() ?: DEFAULT_UPDATE_URL
        val message = buildString {
            append("当前版本：").append(BuildConfig.VERSION_NAME).append('\n')
            append("最新版本：").append(info.version)
            if (info.body.isNotEmpty()) {
                append("\n\n").append(info.body.take(800))
            }
        }
        runCatching {
            AlertDialog.Builder(activity)
                .setTitle("发现新版本")
                .setMessage(message)
                .setCancelable(false)
                .setPositiveButton("前往更新") { _, _ ->
                    runCatching {
                        activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(updateUrl)))
                    }.onFailure { Log.e(it) }
                }
                .setNeutralButton("忽略此版本") { _, _ ->
                    sPrefs.edit().putString(KEY_SKIP, info.key).apply()
                }
                .setNegativeButton("稍后再说", null)
                .setOnDismissListener {
                    dialogShowing = false
                    pending = null
                }
                .show()
        }.onFailure {
            Log.e(it)
            dialogShowing = false
            pending = null
        }
    }
}
