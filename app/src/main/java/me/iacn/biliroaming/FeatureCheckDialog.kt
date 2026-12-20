package me.iacn.biliroaming

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import me.iacn.biliroaming.utils.getPackageVersion

/**
 * 功能检测对话框：按分类列出各功能在当前 B 站版本的适配 / 生效情况，
 * 支持复制完整报告（给反馈用）。
 */
object FeatureCheckDialog {
    fun show(activity: Activity) {
        val results = FeatureCheck.checkAll()
        val biliVersion = runCatching { getPackageVersion("tv.danmaku.bili") }.getOrNull()
        val title = if (biliVersion.isNullOrEmpty()) "功能检测" else "功能检测 · B站 $biliVersion"
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(buildView(activity, results))
            .setPositiveButton("复制报告") { _, _ ->
                runCatching {
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("功能检测报告", FeatureCheck.buildReport()))
                    Toast.makeText(activity, "报告已复制到剪贴板", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("重新检测") { _, _ -> show(activity) }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun buildView(activity: Activity, results: List<FeatureCheck.Result>): View {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 18), dp(activity, 6), dp(activity, 18), dp(activity, 6))
        }
        root.addView(TextView(activity).apply {
            text = FeatureCheck.summaryLine(results)
            textSize = 12f
            setTextColor(0xFF9E9E9E.toInt())
            setPadding(0, 0, 0, dp(activity, 6))
        })
        var lastCategory = ""
        results.forEach { result ->
            if (result.feature.category != lastCategory) {
                lastCategory = result.feature.category
                root.addView(TextView(activity).apply {
                    text = lastCategory
                    textSize = 13f
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(0xFF42A5F5.toInt())
                    setPadding(0, dp(activity, 12), 0, dp(activity, 2))
                })
            }
            root.addView(rowView(activity, result))
        }
        return ScrollView(activity).apply { addView(root) }
    }

    private fun rowView(activity: Activity, result: FeatureCheck.Result): View {
        val row = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(TextView(activity).apply {
            text = "${result.state.icon} ${result.feature.name}  ${result.state.label}"
            textSize = 14f
            setTextColor(stateColor(result.state))
            setPadding(0, dp(activity, 5), 0, 0)
        })
        row.addView(TextView(activity).apply {
            text = result.detail
            textSize = 11f
            setTextColor(0xFF9E9E9E.toInt())
            setPadding(0, 0, 0, dp(activity, 4))
        })
        return row
    }

    private fun stateColor(state: FeatureCheck.State): Int = when (state) {
        FeatureCheck.State.ACTIVE -> 0xFF66BB6A.toInt()
        FeatureCheck.State.PENDING -> 0xFF42A5F5.toInt()
        FeatureCheck.State.PARTIAL -> 0xFFFFA726.toInt()
        FeatureCheck.State.FAILED, FeatureCheck.State.NOT_INSTALLED -> 0xFFEF5350.toInt()
        FeatureCheck.State.DISABLED -> 0xFF9E9E9E.toInt()
    }

    private fun dp(context: Context, value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), context.resources.displayMetrics
    ).toInt()
}
