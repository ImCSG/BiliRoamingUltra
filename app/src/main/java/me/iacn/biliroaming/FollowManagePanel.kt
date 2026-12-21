@file:Suppress("DEPRECATION")

package me.iacn.biliroaming

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.AdapterView
import android.widget.ArrayAdapter
import kotlin.random.Random
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 关注管理界面（可复用容器）：
 * - 模块 App 中由 FollowManageActivity 托管（Cookie 来自内嵌登录）；
 * - B 站进程内由 FollowManageHost 以全屏 Dialog 托管（Cookie 来自 B 站已登录账号）。
 */
class FollowManagePanel(
    private val host: Activity,
    private val cookieProvider: () -> String,
    private val loginRequester: (() -> Unit)? = null,
    private val cookieClearer: () -> Unit = {},
    private val onExitRequest: (() -> Unit)? = null,
    private val showLogout: Boolean = true,
) {
    companion object {
        private const val TAG_ALL = -9999L
    }

    private lateinit var rootView: View
    private lateinit var listView: ListView
    private lateinit var adapter: FollowAdapter
    private lateinit var emptyText: TextView
    private lateinit var emptyLogin: Button
    private lateinit var groupSpinner: Spinner
    private lateinit var searchEdit: EditText
    private lateinit var selectAllBtn: Button
    private lateinit var statusText: TextView
    private lateinit var unfollowBtn: Button
    private lateinit var joinGroupBtn: Button
    private lateinit var moveOutBtn: Button

    private val mainHandler = Handler(Looper.getMainLooper())

    private var cookie: String = ""
    private var selfMid = 0L
    private var currentTagId: Long = TAG_ALL

    private var allUsers: List<FollowUser> = emptyList()
    private var groups: List<FollowGroup> = emptyList()
    private var visibleUsers: ArrayList<FollowUser> = ArrayList()
    private val selected = LinkedHashSet<Long>()
    private var spinnerOptions: List<Pair<Long, String>> = emptyList()
    private var suppressSpinner = false
    private var loading = false
    private var loginLaunched = false

    private fun dp(v: Int) = (v * host.resources.displayMetrics.density).toInt()

    private fun ui(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else mainHandler.post { action() }
    }

    fun createView(): View {
        cookie = cookieProvider()
        buildUi()
        if (cookie.isEmpty()) {
            showLoggedOutState()
            launchLogin()
        } else {
            startLoad()
        }
        return rootView
    }

    fun onResumeCheck() {
        val saved = cookieProvider()
        if (saved != cookie) {
            cookie = saved
            if (cookie.isEmpty()) {
                resetState()
                showLoggedOutState()
            } else {
                selfMid = 0
                startLoad()
            }
        }
    }

    fun onLoginFinished() {
        loginLaunched = false
        val saved = cookieProvider()
        if (saved.isNotEmpty() && saved != cookie) {
            cookie = saved
            startLoad()
        } else if (saved.isEmpty()) {
            showLoggedOutState()
        }
    }

    fun destroy() {
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun resetState() {
        selfMid = 0
        allUsers = emptyList()
        groups = emptyList()
        visibleUsers = ArrayList()
        selected.clear()
        spinnerOptions = emptyList()
        currentTagId = TAG_ALL
        if (this::adapter.isInitialized) adapter.notifyDataSetChanged()
        if (this::statusText.isInitialized) statusText.text = "未登录"
        if (this::groupSpinner.isInitialized) {
            suppressSpinner = true
            groupSpinner.adapter = ArrayAdapter(host, android.R.layout.simple_spinner_item, emptyList<String>())
            suppressSpinner = false
        }
        if (this::searchEdit.isInitialized) searchEdit.setText("")
        if (this::moveOutBtn.isInitialized) moveOutBtn.visibility = View.GONE
        if (this::unfollowBtn.isInitialized) {
            unfollowBtn.isEnabled = false
            joinGroupBtn.isEnabled = false
        }
        if (this::selectAllBtn.isInitialized) selectAllBtn.isEnabled = false
    }

    private fun buildUi() {
        val root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F2F3F5"))
        }

        val topBar = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(4), dp(6), dp(4))
            setBackgroundColor(Color.WHITE)
        }
        topBar.addView(TextView(host).apply {
            text = "关注管理"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#1A1A1A"))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(makeSmallButton("刷新") { if (!loading) startLoad() })
        if (showLogout && loginRequester != null) {
            topBar.addView(makeSmallButton("退出") { if (cookie.isNotEmpty()) confirmLogout() })
        } else if (onExitRequest != null) {
            topBar.addView(makeSmallButton("关闭") { onExitRequest.invoke() })
        }
        root.addView(topBar)

        val groupRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(6), dp(0))
            setBackgroundColor(Color.WHITE)
        }
        groupSpinner = Spinner(host)
        groupRow.addView(groupSpinner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        groupRow.addView(makeSmallButton("分组管理") { if (cookie.isNotEmpty() && !loading) showGroupManageDialog() })
        root.addView(groupRow)

        val searchRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(0), dp(6), dp(0))
            setBackgroundColor(Color.WHITE)
        }
        searchEdit = EditText(host).apply {
            hint = "搜索昵称或 UID"
            textSize = 14f
            isSingleLine = true
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        searchRow.addView(searchEdit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        selectAllBtn = makeSmallButton("全选") { toggleSelectAll() }
        searchRow.addView(selectAllBtn)
        root.addView(searchRow)

        val actionRow = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(2), dp(6), dp(4))
            setBackgroundColor(Color.WHITE)
        }
        statusText = TextView(host).apply {
            text = ""
            textSize = 12f
            setTextColor(Color.parseColor("#666666"))
        }
        actionRow.addView(statusText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        unfollowBtn = makeSmallButton("取关") { doUnfollow() }
        joinGroupBtn = makeSmallButton("加入分组") { doJoinGroup() }
        moveOutBtn = makeSmallButton("移出分组") { doMoveOut() }
        moveOutBtn.visibility = View.GONE
        actionRow.addView(unfollowBtn)
        actionRow.addView(joinGroupBtn)
        actionRow.addView(moveOutBtn)
        root.addView(actionRow)

        root.addView(TextView(host).apply {
            text = "提示：点击头像查看 UP 空间，点整行勾选"
            textSize = 11f
            setTextColor(Color.parseColor("#999999"))
            setPadding(dp(12), dp(0), dp(6), dp(4))
            setBackgroundColor(Color.WHITE)
        })

        val content = FrameLayout(host)
        adapter = FollowAdapter()
        listView = ListView(host).apply {
            setAdapter(this@FollowManagePanel.adapter)
            divider = ColorDrawable(Color.parseColor("#EEEEEE"))
            dividerHeight = dp(1)
            setBackgroundColor(Color.WHITE)
        }
        content.addView(
            listView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        val empty = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        emptyText = TextView(host).apply {
            text = ""
            textSize = 15f
            setTextColor(Color.parseColor("#888888"))
            gravity = Gravity.CENTER
        }
        empty.addView(emptyText)
        emptyLogin = Button(host).apply {
            text = "登录哔哩哔哩"
            visibility = View.GONE
            setOnClickListener { launchLogin() }
        }
        empty.addView(
            emptyLogin,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12)
                gravity = Gravity.CENTER_HORIZONTAL
            }
        )
        content.addView(
            empty,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        listView.emptyView = empty
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        rootView = root

        if (Build.VERSION.SDK_INT >= 35) {
            root.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(0, bars.top, 0, bars.bottom)
                insets
            }
        }

        groupSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinner) return
                if (position !in spinnerOptions.indices) return
                val tag = spinnerOptions[position].first
                if (tag == currentTagId) return
                currentTagId = tag
                selected.clear()
                moveOutBtn.visibility =
                    if (currentTagId != TAG_ALL && currentTagId != 0L) View.VISIBLE else View.GONE
                buildVisible()
                adapter.notifyDataSetChanged()
                updateUi()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        searchEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!loading) {
                    buildVisible()
                    adapter.notifyDataSetChanged()
                    updateUi()
                }
            }
        })

        updateUi()
    }

    private fun makeSmallButton(label: String, onClick: () -> Unit): Button =
        Button(host).apply {
            text = label
            textSize = 12f
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(8), dp(4), dp(8), dp(4))
            isAllCaps = false
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4) }
        }

    private fun showLoggedOutState() {
        setEmptyText("登录哔哩哔哩账号后管理关注", true)
        statusText.text = "未登录"
        updateUi()
    }

    private fun setEmptyText(text: String, showLogin: Boolean) {
        emptyText.text = text
        emptyLogin.visibility = if (showLogin && loginRequester != null) View.VISIBLE else View.GONE
    }

    private fun launchLogin() {
        if (loginLaunched) return
        val requester = loginRequester
        if (requester == null) {
            Toast.makeText(host, "请先在哔哩哔哩登录账号", Toast.LENGTH_SHORT).show()
            return
        }
        loginLaunched = true
        requester.invoke()
    }

    private fun handleLoginExpired() {
        cookieClearer()
        cookie = ""
        resetState()
        showLoggedOutState()
        Toast.makeText(host, "登录已过期，请重新登录", Toast.LENGTH_LONG).show()
        launchLogin()
    }

    private fun updateUi() {
        if (!this::unfollowBtn.isInitialized) return
        val enabled = !loading && cookie.isNotEmpty() && allUsers.isNotEmpty()
        val hasSelection = selected.isNotEmpty()
        unfollowBtn.isEnabled = enabled && hasSelection
        joinGroupBtn.isEnabled = enabled && hasSelection
        moveOutBtn.visibility = if (currentTagId != TAG_ALL && currentTagId != 0L) View.VISIBLE else View.GONE
        moveOutBtn.isEnabled = enabled && hasSelection
        val allVisibleSelected = visibleUsers.isNotEmpty() && visibleUsers.all { selected.contains(it.mid) }
        selectAllBtn.text = if (allVisibleSelected) "取消全选" else "全选"
        selectAllBtn.isEnabled = !loading && cookie.isNotEmpty() && visibleUsers.isNotEmpty()
        // 手动控制空态显隐：部分机型/容器里 ListView 的 emptyView 在 notifyDataSetChanged 后不会自动隐藏
        if (this::listView.isInitialized) {
            val showEmpty = visibleUsers.isEmpty()
            listView.emptyView?.visibility = if (showEmpty) View.VISIBLE else View.GONE
            listView.visibility = if (showEmpty) View.GONE else View.VISIBLE
        }
        if (loading) return
        statusText.text = if (cookie.isEmpty()) "未登录" else "已选 ${selected.size} 人 · 当前 ${visibleUsers.size} 人"
    }

    private fun buildVisible() {
        val keyword = searchEdit.text?.toString()?.trim()?.lowercase() ?: ""
        val out = ArrayList<FollowUser>()
        for (u in allUsers) {
            val groupOk = when {
                currentTagId == TAG_ALL -> true
                currentTagId == 0L -> u.tags.isEmpty() && !u.special
                currentTagId == -10L -> u.special
                else -> u.tags.contains(currentTagId)
            }
            if (!groupOk) continue
            if (keyword.isNotEmpty() && !u.uname.lowercase().contains(keyword) &&
                !u.mid.toString().contains(keyword)
            ) continue
            out.add(u)
        }
        visibleUsers = out
    }

    private fun toggleSelection(u: FollowUser) {
        if (selected.contains(u.mid)) selected.remove(u.mid) else selected.add(u.mid)
        adapter.notifyDataSetChanged()
        updateUi()
    }

    private fun toggleSelectAll() {
        if (visibleUsers.isEmpty()) return
        val allSelected = visibleUsers.all { selected.contains(it.mid) }
        if (allSelected) {
            visibleUsers.forEach { selected.remove(it.mid) }
        } else {
            visibleUsers.forEach { selected.add(it.mid) }
        }
        adapter.notifyDataSetChanged()
        updateUi()
    }

    private fun startLoad() {
        if (loading || cookie.isEmpty()) return
        loading = true
        allUsers = emptyList()
        groups = emptyList()
        visibleUsers = ArrayList()
        selected.clear()
        setEmptyText("正在加载关注列表…", false)
        adapter.notifyDataSetChanged()
        updateUi()
        statusText.text = "正在加载…"
        val cookieSnapshot = cookie
        Thread {
            try {
                FollowDebug.log("startLoad: thread started, cookie names=" + cookieSnapshot.split(';').mapNotNull { it.trim().substringBefore('=').takeIf(String::isNotEmpty) }.joinToString(","))
                val (mid, _) = FollowApi.nav(cookieSnapshot)
                selfMid = mid
                FollowDebug.log("startLoad: nav ok mid=$mid")
                val gs = FollowApi.getGroups(cookieSnapshot)
                FollowDebug.log("startLoad: groups=${gs.size}")
                val users = FollowApi.getFollowings(cookieSnapshot, mid) { done, total ->
                    FollowDebug.log("startLoad: progress $done/$total")
                    val msg = if (total > 0) "正在加载 $done/$total…" else "正在加载 $done…"
                    ui {
                        if (loading) statusText.text = msg
                    }
                }
                ui {
                    if (cookieSnapshot != cookie) return@ui
                    FollowDebug.log("startLoad: ui apply users=${users.size}")
                    loading = false
                    allUsers = users
                    groups = gs
                    buildGroupSpinner()
                    buildVisible()
                    adapter.notifyDataSetChanged()
                    updateUi()
                    if (users.isEmpty()) setEmptyText("还没有关注任何 UP 主", false)
                }
            } catch (e: Throwable) {
                FollowDebug.log("startLoad failed: " + android.util.Log.getStackTraceString(e))
                ui {
                    if (cookieSnapshot != cookie) return@ui
                    loading = false
                    if ((e as? FollowApiException)?.code == -101) {
                        handleLoginExpired()
                    } else {
                        setEmptyText("加载失败：${e.message ?: e.javaClass.simpleName}", false)
                        statusText.text = "加载失败"
                        updateUi()
                    }
                }
            }
        }.start()
    }

    private fun buildGroupSpinner() {
        val opts = ArrayList<Pair<Long, String>>()
        opts.add(TAG_ALL to "全部 (${allUsers.size})")
        val byId = groups.associateBy { it.tagid }
        val defaultCount = byId[0L]?.count ?: allUsers.count { it.tags.isEmpty() && !it.special }
        val specialCount = byId[-10L]?.count ?: allUsers.count { it.special }
        opts.add(0L to "默认分组 ($defaultCount)")
        opts.add(-10L to "特别关注 ($specialCount)")
        groups.filter { it.tagid > 0 }.sortedBy { it.tagid }.forEach { g ->
            opts.add(g.tagid to "${g.name} (${g.count})")
        }
        spinnerOptions = opts
        if (currentTagId != TAG_ALL && opts.none { it.first == currentTagId }) currentTagId = TAG_ALL
        val idx = opts.indexOfFirst { it.first == currentTagId }.coerceAtLeast(0)
        suppressSpinner = true
        groupSpinner.adapter =
            ArrayAdapter(host, android.R.layout.simple_spinner_item, opts.map { it.second }).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        groupSpinner.setSelection(idx)
        suppressSpinner = false
    }

    private fun reloadGroups() {
        if (cookie.isEmpty()) return
        val cookieSnapshot = cookie
        Thread {
            try {
                val gs = FollowApi.getGroups(cookieSnapshot)
                ui {
                    if (cookieSnapshot != cookie) return@ui
                    groups = gs
                    buildGroupSpinner()
                    updateUi()
                }
            } catch (_: Throwable) {
            }
        }.start()
    }

    private fun handleError(e: Throwable) {
        if ((e as? FollowApiException)?.code == -101) {
            handleLoginExpired()
            return
        }
        AlertDialog.Builder(host)
            .setTitle("操作失败")
            .setMessage(e.message ?: e.javaClass.simpleName)
            .setPositiveButton("确定", null)
            .show()
    }

    private fun <T> runBg(
        message: String,
        task: (update: (String) -> Unit) -> T,
        onSuccess: (T) -> Unit,
    ) {
        val progress = ProgressDialog(host).apply {
            setMessage(message)
            setCancelable(false)
        }
        progress.show()
        Thread {
            try {
                val result = task { msg ->
                    ui {
                        if (progress.isShowing) progress.setMessage(msg)
                    }
                }
                ui {
                    try {
                        progress.dismiss()
                    } catch (_: Throwable) {
                    }
                    onSuccess(result)
                }
            } catch (e: Throwable) {
                ui {
                    try {
                        progress.dismiss()
                    } catch (_: Throwable) {
                    }
                    handleError(e)
                }
            }
        }.start()
    }

    private fun doUnfollow() {
        val mids = selected.toList()
        if (mids.isEmpty()) return
        val byMid = allUsers.associateBy { it.mid }
        AlertDialog.Builder(host)
            .setTitle("取关确认")
            .setMessage("确定取关选中的 ${mids.size} 位 UP 主吗？\n取关后无法恢复。")
            .setNegativeButton("取消", null)
            .setPositiveButton("取关") { _, _ ->
                runBg("正在取关…", { update ->
                    val succeeded = ArrayList<Long>()
                    val failed = ArrayList<String>()
                    var riskBlocked = false
                    var index = 0
                    for (mid in mids) {
                        index++
                        update("正在取关 $index/${mids.size}…")
                        try {
                            FollowApi.unfollow(cookie, mid)
                            succeeded.add(mid)
                        } catch (e: Throwable) {
                            val code = (e as? FollowApiException)?.code
                            if (code == -101) throw e
                            if (code == -352) {
                                riskBlocked = true
                                break
                            }
                            failed.add("${byMid[mid]?.uname ?: mid}：${e.message ?: "失败"}")
                        }
                        if (index < mids.size) Thread.sleep(1200L + Random.nextLong(800L))
                    }
                    Triple(succeeded, failed, riskBlocked)
                }) { result ->
                    val (succeeded, failed, riskBlocked) = result
                    val okSet = succeeded.toHashSet()
                    allUsers = allUsers.filter { it.mid !in okSet }
                    selected.removeAll(okSet)
                    buildVisible()
                    adapter.notifyDataSetChanged()
                    updateUi()
                    buildGroupSpinner()
                    val remain = mids.size - succeeded.size - failed.size
                    val msg = buildString {
                        append("成功取关 ${succeeded.size} 位")
                        if (failed.isNotEmpty()) {
                            append("，失败 ${failed.size} 位：\n")
                            append(failed.take(10).joinToString("\n"))
                            if (failed.size > 10) append("\n…")
                        }
                        if (riskBlocked) {
                            append("\n\n触发 B站 风控（-352），已停止本次操作。")
                            append("\n剩余 $remain 位未取关，仍保持选中，可稍后重试。")
                            append("\n这是 B站 对短时间大量取关 的限制，建议等待 10~30 分钟后再试。")
                        }
                    }
                    AlertDialog.Builder(host)
                        .setTitle(if (riskBlocked) "取关被风控中断" else "取关完成")
                        .setMessage(msg)
                        .setPositiveButton("确定", null)
                        .show()
                    reloadGroups()
                }
            }
            .show()
    }

    private fun doJoinGroup() {
        val mids = selected.toList()
        if (mids.isEmpty()) return
        val custom = groups.filter { it.tagid > 0 }.sortedBy { it.tagid }
        val names = (custom.map { it.name } + "＋ 新建分组…").toTypedArray()
        AlertDialog.Builder(host)
            .setTitle("加入分组")
            .setItems(names) { _, which ->
                if (which == custom.size) {
                    promptCreateGroup { g -> confirmJoinGroup(mids, g.tagid) }
                } else {
                    confirmJoinGroup(mids, custom[which].tagid)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmJoinGroup(mids: List<Long>, tagid: Long) {
        val groupName = groups.firstOrNull { it.tagid == tagid }?.name ?: "分组"
        AlertDialog.Builder(host)
            .setTitle("加入分组")
            .setMessage("将选中的 ${mids.size} 位 UP 主加入分组「$groupName」？\n（不影响他们已加入的其他分组）")
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                runBg("正在加入分组…", { update ->
                    val chunks = mids.chunked(50)
                    var i = 0
                    for (chunk in chunks) {
                        i++
                        update("正在加入分组 $i/${chunks.size}…")
                        FollowApi.copyUsersToGroup(cookie, chunk, listOf(tagid))
                        if (i < chunks.size) Thread.sleep(300)
                    }
                }) { _ ->
                    val set = mids.toHashSet()
                    allUsers = allUsers.map { u ->
                        if (u.mid in set && !u.tags.contains(tagid)) u.copy(tags = u.tags + tagid) else u
                    }
                    buildVisible()
                    adapter.notifyDataSetChanged()
                    updateUi()
                    Toast.makeText(host, "已加入分组「$groupName」", Toast.LENGTH_SHORT).show()
                    reloadGroups()
                }
            }
            .show()
    }

    private fun doMoveOut() {
        val mids = selected.toList()
        if (mids.isEmpty()) return
        val tag = currentTagId
        if (tag == TAG_ALL || tag == 0L) return
        val groupName = if (tag == -10L) "特别关注"
        else groups.firstOrNull { it.tagid == tag }?.name ?: "当前分组"
        AlertDialog.Builder(host)
            .setTitle("移出分组")
            .setMessage("将选中的 ${mids.size} 位 UP 主移出「$groupName」？\n（仅移出分组，不会取关）")
            .setNegativeButton("取消", null)
            .setPositiveButton("移出") { _, _ ->
                runBg("正在移出分组…", { update ->
                    val chunks = mids.chunked(50)
                    var i = 0
                    for (chunk in chunks) {
                        i++
                        update("正在移出分组 $i/${chunks.size}…")
                        FollowApi.moveUsers(cookie, chunk, tag, 0L)
                        if (i < chunks.size) Thread.sleep(300)
                    }
                }) { _ ->
                    val set = mids.toHashSet()
                    allUsers = allUsers.map { u ->
                        if (u.mid in set) {
                            if (tag == -10L) u.copy(special = false)
                            else u.copy(tags = u.tags.filter { it != tag })
                        } else u
                    }
                    selected.clear()
                    buildVisible()
                    adapter.notifyDataSetChanged()
                    updateUi()
                    Toast.makeText(host, "已移出「$groupName」", Toast.LENGTH_SHORT).show()
                    reloadGroups()
                }
            }
            .show()
    }

    private fun showGroupManageDialog() {
        if (cookie.isEmpty()) return
        val customs = groups.filter { it.tagid > 0 }.sortedBy { it.tagid }
        val items = ArrayList<String>()
        items.add("＋ 新建分组")
        customs.forEach { items.add("${it.name}（${it.count} 人）") }
        AlertDialog.Builder(host)
            .setTitle("分组管理")
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) promptCreateGroup()
                else showGroupActions(customs[which - 1])
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showGroupActions(group: FollowGroup) {
        AlertDialog.Builder(host)
            .setTitle(group.name)
            .setItems(arrayOf("重命名", "删除分组")) { _, which ->
                if (which == 0) promptRenameGroup(group) else confirmDeleteGroup(group)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun promptCreateGroup(onCreated: (FollowGroup) -> Unit = {}) {
        val edit = EditText(host).apply {
            hint = "分组名称（最多 16 字）"
            filters = arrayOf(InputFilter.LengthFilter(16))
            isSingleLine = true
        }
        val container = FrameLayout(host).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(edit)
        }
        AlertDialog.Builder(host)
            .setTitle("新建分组")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("创建") { _, _ ->
                val name = edit.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(host, "分组名称不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                runBg("正在创建分组…", { _ ->
                    FollowApi.createGroup(cookie, name) to name
                }) { result ->
                    val (id, groupName) = result
                    if (id <= 0) {
                        Toast.makeText(host, "创建失败：未返回分组 ID", Toast.LENGTH_SHORT).show()
                        return@runBg
                    }
                    val g = FollowGroup(id, groupName, 0)
                    groups = groups + g
                    buildGroupSpinner()
                    updateUi()
                    Toast.makeText(host, "已创建分组「$groupName」", Toast.LENGTH_SHORT).show()
                    onCreated(g)
                }
            }
            .show()
    }

    private fun promptRenameGroup(group: FollowGroup) {
        val edit = EditText(host).apply {
            setText(group.name)
            filters = arrayOf(InputFilter.LengthFilter(16))
            isSingleLine = true
        }
        val container = FrameLayout(host).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(edit)
        }
        AlertDialog.Builder(host)
            .setTitle("重命名分组")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val name = edit.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(host, "分组名称不能为空", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                runBg("正在保存…", { _ ->
                    FollowApi.renameGroup(cookie, group.tagid, name)
                }) { _ ->
                    groups = groups.map { if (it.tagid == group.tagid) it.copy(name = name) else it }
                    buildGroupSpinner()
                    updateUi()
                    Toast.makeText(host, "已重命名为「$name」", Toast.LENGTH_SHORT).show()
                    reloadGroups()
                }
            }
            .show()
    }

    private fun confirmDeleteGroup(group: FollowGroup) {
        AlertDialog.Builder(host)
            .setTitle("删除分组")
            .setMessage("确定删除分组「${group.name}」吗？\n组内 UP 主会移至默认分组，不会取关。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                runBg("正在删除分组…", { _ ->
                    FollowApi.deleteGroup(cookie, group.tagid)
                }) { _ ->
                    groups = groups.filter { it.tagid != group.tagid }
                    allUsers = allUsers.map { u ->
                        if (u.tags.contains(group.tagid)) u.copy(tags = u.tags.filter { it != group.tagid }) else u
                    }
                    if (currentTagId == group.tagid) currentTagId = TAG_ALL
                    selected.clear()
                    buildGroupSpinner()
                    buildVisible()
                    adapter.notifyDataSetChanged()
                    updateUi()
                    Toast.makeText(host, "已删除分组「${group.name}」", Toast.LENGTH_SHORT).show()
                    reloadGroups()
                }
            }
            .show()
    }

    private fun confirmLogout() {
        AlertDialog.Builder(host)
            .setTitle("退出登录")
            .setMessage("退出后需要重新登录哔哩哔哩账号，确定退出？")
            .setNegativeButton("取消", null)
            .setPositiveButton("退出") { _, _ ->
                cookieClearer()
                cookie = ""
                resetState()
                showLoggedOutState()
            }
            .show()
    }

    /**
     * 点击头像查看 UP 空间。
     * B站 9.24 的 bilibili://space/ 路由会进入 Hilo 混合页，加载异常时一直停在「正在玩命加载…」，
     * 所以这里改用应用内 WebView 直接打开 UP 空间网页，两个宿主进程都能正常显示。
     */
    private fun openUserSpace(mid: Long) {
        FollowDebug.log("openUserSpace start mid=$mid")
        runCatching {
            val dialog = android.app.Dialog(host, android.R.style.Theme_DeviceDefault_Light_NoActionBar)
            val root = LinearLayout(host).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.WHITE)
            }
            val bar = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(8), dp(10))
                setBackgroundColor(Color.WHITE)
            }
            bar.addView(
                TextView(host).apply {
                    text = "UP 空间"
                    textSize = 17f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.BLACK)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            bar.addView(
                TextView(host).apply {
                    text = "关闭"
                    textSize = 15f
                    setTextColor(Color.parseColor("#FB7299"))
                    setPadding(dp(12), dp(6), dp(8), dp(6))
                    setOnClickListener { dialog.dismiss() }
                }
            )
            root.addView(bar)

            val web = WebView(host)
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
            }
            web.settings.userAgentString =
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(web, true)
            }
            val webClient = object : WebViewClient() {
                private fun handle(view: WebView, url: String?): Boolean {
                    if (url == null) return false
                    if (url.startsWith("http://") || url.startsWith("https://")) return false
                    // 非网页链接（如 bilibili://）交给系统/宿主处理
                    runCatching { host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    return true
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return handle(view ?: return false, request?.url?.toString())
                }

                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    return handle(view ?: return false, url)
                }
            }
            web.webViewClient = webClient
            root.addView(
                web,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            )

            dialog.setContentView(root)
            dialog.window?.apply {
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                setBackgroundDrawable(ColorDrawable(Color.WHITE))
            }
            dialog.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && web.canGoBack()) {
                    web.goBack()
                    true
                } else {
                    false
                }
            }
            dialog.setOnDismissListener {
                runCatching {
                    web.stopLoading()
                    (web.parent as? ViewGroup)?.removeView(web)
                    web.destroy()
                }
                FollowDebug.log("openUserSpace dialog dismissed mid=$mid")
            }
            dialog.show()
            FollowDebug.log("openUserSpace dialog shown mid=$mid")
            web.loadUrl("https://space.bilibili.com/$mid")
        }.onFailure {
            FollowDebug.log("openUserSpace failed mid=$mid err=$it")
            Toast.makeText(host, "无法打开 UP 空间", Toast.LENGTH_SHORT).show()
        }
    }

    private fun formatDate(seconds: Long): String {
        if (seconds <= 0) return ""
        return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(seconds * 1000))
    }

    private inner class FollowAdapter : BaseAdapter() {
        private inner class Holder(
            val row: LinearLayout,
            val cb: CheckBox,
            val avatar: ImageView,
            val name: TextView,
            val meta: TextView,
            val third: TextView
        )

        override fun getCount(): Int = visibleUsers.size
        override fun getItem(position: Int): Any = visibleUsers[position]
        override fun getItemId(position: Int): Long = visibleUsers[position].mid

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val u = visibleUsers[position]
            val cached = (convertView as? LinearLayout)?.tag as? Holder
            val holder: Holder
            val row: LinearLayout
            if (cached != null) {
                holder = cached
                row = cached.row
            } else {
                row = LinearLayout(host).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(8), dp(12), dp(8))
                    isClickable = true
                }
                val cb = CheckBox(host).apply {
                    isClickable = false
                    isFocusable = false
                }
                row.addView(
                    cb,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(4) }
                )
                val avatar = ImageView(host).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(Color.parseColor("#E8E8E8"))
                }
                row.addView(avatar, LinearLayout.LayoutParams(dp(40), dp(40)))
                val textCol = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), 0, 0, 0)
                }
                val name = TextView(host).apply {
                    textSize = 15f
                    setTextColor(Color.parseColor("#1A1A1A"))
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                textCol.addView(name)
                val meta = TextView(host).apply {
                    textSize = 12f
                    setTextColor(Color.parseColor("#888888"))
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                textCol.addView(meta)
                val third = TextView(host).apply {
                    textSize = 12f
                    setTextColor(Color.parseColor("#AAAAAA"))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                textCol.addView(third)
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                holder = Holder(row, cb, avatar, name, meta, third)
                row.tag = holder
            }

            holder.row.setBackgroundColor(
                if (selected.contains(u.mid)) Color.parseColor("#EEF4FF") else Color.WHITE
            )
            holder.row.setOnClickListener { toggleSelection(u) }
            holder.cb.isChecked = selected.contains(u.mid)

            val avatar = holder.avatar
            avatar.contentDescription = "查看 ${u.uname} 的空间"
            avatar.setOnClickListener { openUserSpace(u.mid) }
            val faceTag = u.face
            avatar.tag = faceTag
            avatar.setImageDrawable(null)
            AvatarLoader.load(faceTag) { bmp ->
                if (bmp != null) {
                    host.runOnUiThread {
                        if (avatar.tag == faceTag) {
                            try {
                                avatar.setImageBitmap(bmp)
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            }

            holder.name.text = u.uname
            val meta = ArrayList<String>()
            meta.add("UID ${u.mid}")
            if (u.attribute == 6) meta.add("互关")
            if (u.special) meta.add("特别关注")
            val groupNames = u.tags.mapNotNull { id ->
                groups.firstOrNull { it.tagid == id }?.name ?: if (id == -10L) "特别关注" else null
            }.filter { it.isNotEmpty() }
            if (groupNames.isNotEmpty()) meta.add("分组：" + groupNames.joinToString("、"))
            holder.meta.text = meta.joinToString(" · ")
            val thirdText = u.sign.trim().ifEmpty { "关注于 " + formatDate(u.mtime) }
            holder.third.text = thirdText
            holder.third.visibility = if (thirdText.isEmpty()) View.GONE else View.VISIBLE
            return row
        }
    }
}

/** 头像加载：固定 3 线程 + LRU 内存缓存；解码时缩到 96px，避免大量头像把宿主进程撑爆。 */
private object AvatarLoader {
    private const val TARGET_PX = 96
    private const val MAX_CACHE = 160
    private val client = OkHttpClient()
    private val executor = Executors.newFixedThreadPool(3)
    private val cache = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
            size > MAX_CACHE
    }
    private val failed = HashSet<String>()
    private val pending = HashSet<String>()
    private val waiters = HashMap<String, MutableList<(Bitmap?) -> Unit>>()

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        var sample = 1
        if (w > 0 && h > 0) {
            while (w / (sample * 2) >= TARGET_PX && h / (sample * 2) >= TARGET_PX) sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        val maxSide = maxOf(decoded.width, decoded.height)
        if (maxSide <= TARGET_PX) return decoded
        val scale = TARGET_PX.toFloat() / maxSide
        val nw = maxOf(1, (decoded.width * scale).toInt())
        val nh = maxOf(1, (decoded.height * scale).toInt())
        val scaled = Bitmap.createScaledBitmap(decoded, nw, nh, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    fun load(url: String, callback: (Bitmap?) -> Unit) {
        if (url.isEmpty()) {
            callback(null)
            return
        }
        var hit: Bitmap? = null
        var failImmediately = false
        var start = false
        synchronized(this) {
            val c = cache[url]
            if (c != null) {
                hit = c
            } else if (failed.contains(url)) {
                failImmediately = true
            } else {
                waiters.getOrPut(url) { ArrayList() }.add(callback)
                if (pending.add(url)) start = true
            }
        }
        val h = hit
        if (h != null) {
            callback(h)
            return
        }
        if (failImmediately) {
            callback(null)
            return
        }
        if (!start) return
        executor.execute {
            var bmp: Bitmap? = null
            try {
                val req = Request.Builder().url(url)
                    .header(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                    )
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val bytes = resp.body.bytes()
                        bmp = runCatching { decode(bytes) }.getOrNull()
                    }
                }
            } catch (_: Throwable) {
            }
            val callbacks: List<(Bitmap?) -> Unit>
            synchronized(this) {
                if (bmp != null) cache[url] = bmp!! else failed.add(url)
                callbacks = waiters.remove(url) ?: emptyList()
                pending.remove(url)
            }
            callbacks.forEach { it(bmp) }
        }
    }
}
