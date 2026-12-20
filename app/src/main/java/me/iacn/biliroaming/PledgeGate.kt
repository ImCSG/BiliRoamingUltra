package me.iacn.biliroaming

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import me.iacn.biliroaming.utils.Log
import me.iacn.biliroaming.utils.hookAfterMethod
import me.iacn.biliroaming.utils.sPrefs

/**
 * 首次使用承诺门禁。
 *
 * 未在设置里接受过承诺的用户，打开 B 站时只安装一个 onResume 钩子并弹出不可取消的
 * 承诺输入框；此时不安装任何功能 hook。必须手动逐字输入承诺内容（粘贴被拦截），
 * 通过后写入 pledge_accepted 并重启 B 站，重启后模块功能才会加载。
 */
object PledgeGate {
    private const val PREF_KEY = "pledge_accepted"

    const val PLEDGE_TEXT =
        "我承诺不对外宣传本模块，也不将模块截图、名称等相关内容发布到各类社交平台或视频平台 否则全家死光"

    private var installed = false
    private var showing = false
    private var dialogActivity: Activity? = null

    fun isAccepted(): Boolean = sPrefs.getBoolean(PREF_KEY, false)

    fun markAccepted() {
        // 必须同步写盘：接受后马上 exitProcess 重启，apply() 异步写盘会丢，
        // 重启后又会回到未接受状态重复弹窗。
        sPrefs.edit().putBoolean(PREF_KEY, true).commit()
    }

    fun install() {
        if (installed) return
        installed = true
        runCatching {
            Activity::class.java.hookAfterMethod("onResume") { param ->
                val activity = param.thisObject as? Activity ?: return@hookAfterMethod
                if (!isAccepted()) showDialog(activity)
            }
        }.onFailure { Log.e(it) }
    }

    private fun normalize(s: String): String = s.replace(Regex("\\s+"), "")

    private fun isCorrectInput(input: String): Boolean =
        normalize(input) == normalize(PLEDGE_TEXT)

    private fun showDialog(activity: Activity) {
        if (showing) {
            // 如果原弹窗所属 Activity 已经销毁，补到新的 Activity 上
            if (dialogActivity === activity) return
            val old = dialogActivity
            if (old != null && !old.isFinishing && !old.isDestroyed) return
            showing = false
        }
        showing = true
        dialogActivity = activity

        val density = activity.resources.displayMetrics.density
        val dp = { v: Int -> (v * density + 0.5f).toInt() }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val tip = TextView(activity).apply {
            text = "首次使用本模块，请手动输入下方全部承诺内容（不可复制粘贴）："
            textSize = 14f
        }
        val pledge = TextView(activity).apply {
            text = PLEDGE_TEXT
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setTextIsSelectable(false)
            isLongClickable = false
            setLineSpacing(0f, 1.2f)
        }
        val edit = PledgeEditText(activity).apply {
            hint = "请在此手动输入承诺内容"
            inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(false)
            minLines = 3
            maxLines = 6
            textSize = 15f
            isLongClickable = false
            setTextIsSelectable(false)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        root.addView(tip)
        root.addView(pledge)
        root.addView(edit)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("使用前请承诺")
            .setView(root)
            .setCancelable(false)
            .setPositiveButton("确认并继续使用", null)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val input = edit.text?.toString().orEmpty()
                if (!isCorrectInput(input)) {
                    Toast.makeText(
                        activity,
                        "输入内容不一致，请完整手动输入承诺内容",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                markAccepted()
                Toast.makeText(activity, "验证通过，正在重启哔哩哔哩", Toast.LENGTH_SHORT).show()
                runCatching {
                    dialog.setOnDismissListener(null)
                    dialog.dismiss()
                    SettingDialog.restartApplication(activity)
                }.onFailure {
                    Log.e(it)
                    showing = false
                    dialogActivity = null
                }
            }
        }
        dialog.setOnDismissListener {
            if (dialogActivity === activity) {
                showing = false
                dialogActivity = null
            }
        }
        runCatching { dialog.show() }.onFailure {
            Log.e(it)
            showing = false
            dialogActivity = null
        }
    }

    /** 拦截粘贴：长按/选择菜单、Ctrl+V、硬件粘贴键都不生效。 */
    private class PledgeEditText(context: Context) : EditText(context) {
        override fun onTextContextMenuItem(id: Int): Boolean {
            if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
                Toast.makeText(context, "禁止粘贴，请手动输入", Toast.LENGTH_SHORT).show()
                return true
            }
            return super.onTextContextMenuItem(id)
        }

        override fun onKeyShortcut(keyCode: Int, event: KeyEvent?): Boolean {
            if (keyCode == KeyEvent.KEYCODE_V && event?.isCtrlPressed == true) return true
            return super.onKeyShortcut(keyCode, event)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
            if (keyCode == KeyEvent.KEYCODE_PASTE) return true
            return super.onKeyDown(keyCode, event)
        }
    }
}
