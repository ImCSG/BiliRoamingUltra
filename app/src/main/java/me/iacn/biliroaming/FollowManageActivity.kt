package me.iacn.biliroaming

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle

/**
 * 关注管理页（模块 App 内入口）：界面与逻辑在 [FollowManagePanel]，
 * Cookie 来自 [FollowLoginActivity] 的内嵌登录。
 */
class FollowManageActivity : Activity() {
    companion object {
        private const val REQ_LOGIN = 1001
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var panel: FollowManagePanel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLogger.install("/sdcard/Android/media/me.iacn.biliroaming/crash.log", "module-app")
        prefs = getSharedPreferences(FollowLoginActivity.PREFS_NAME, MODE_PRIVATE)
        panel = FollowManagePanel(
            host = this,
            cookieProvider = { prefs.getString(FollowLoginActivity.KEY_COOKIE, "") ?: "" },
            loginRequester = {
                startActivityForResult(
                    Intent(this, FollowLoginActivity::class.java), REQ_LOGIN
                )
            },
            cookieClearer = { prefs.edit().remove(FollowLoginActivity.KEY_COOKIE).commit() },
            onExitRequest = { finish() },
            showLogout = true,
        )
        setContentView(panel.createView())
    }

    override fun onResume() {
        super.onResume()
        panel.onResumeCheck()
    }

    override fun onDestroy() {
        panel.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_LOGIN) {
            panel.onLoginFinished()
        }
    }
}
