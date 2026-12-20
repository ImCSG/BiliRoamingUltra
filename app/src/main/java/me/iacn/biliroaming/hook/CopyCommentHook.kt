package me.iacn.biliroaming.hook

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import me.iacn.biliroaming.BiliBiliPackage
import me.iacn.biliroaming.utils.*
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.IdentityHashMap
import kotlin.jvm.functions.Function1


class CopyCommentHook(classLoader: ClassLoader) : BaseHook(classLoader) {
    private companion object {
        /** 同一菜单项的重复 dispatch 去重窗口（毫秒） */
        private const val DISPATCH_DEDUPE_MS = 500L

        /** 功能检测里的 Hook 标签（须与类 simpleName 一致） */
        const val TAG = "CopyCommentHook"
    }

    override fun startHook() {
        debugLog("startHook prefs: copy_comment=${sPrefs.getBoolean("copy_comment", false)} comment_copy_enhance=${sPrefs.getBoolean("comment_copy_enhance", false)} main_func=${sPrefs.getBoolean("main_func", false)}")
        if (!sPrefs.getBoolean("copy_comment", false)) return
        // 对话框需要窗口 token，Application Context 会抛 BadTokenException
        CurrentActivity.install()
        debugLog("classes: CommentMoreMenuDialog=${"com.bilibili.app.comment3.ui.widget.menu.CommentMoreMenuDialog".findClassOrNull(mClassLoader) != null} CommentContainerImpl=${"com.bilibili.app.comment3.ui.CommentContainerImpl".findClassOrNull(mClassLoader) != null} kntrMoreMenu=${"kntr.common.comment.page.ui.CommentMoreMenuKt".findClassOrNull(mClassLoader) != null}")
        hookLegacyMenuHolder()
        // 新菜单分发方法的查找涉及类枚举，耗时较大，移到后台线程避免阻塞启动
        Thread({
            val start = System.currentTimeMillis()
            FeatureTracker.withTag(TAG) {
                hookNewMenuDispatch()
                hookNewMenuDialog()
                hookComposeMoreMenu()
            }
            Log.d("new comment menu dispatch hook took ${System.currentTimeMillis() - start}ms")
        }, "BiliRoaming-CopyComment").start()
    }

    /**
     * 旧版（<= 8.x）: CommentMoreMenuItemHolder.y3(Function1, MenuItem, View)
     * 菜单行点击时执行复制后读取剪贴板弹出“自由复制内容”对话框。
     */
    private fun hookLegacyMenuHolder() {
        runCatching {
            XposedHelpers.findAndHookMethod(
                "com.bilibili.app.comment3.ui.widget.menu.CommentMoreMenuItemHolder",
                mClassLoader,
                "y3",
                "kotlin.jvm.functions.Function1",
                "com.bilibili.app.comment3.data.model.CommentItem\$MenuItem",
                "android.view.View",  // ConstraintLayout
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        super.afterHookedMethod(param)
                        FeatureTracker.hit(TAG)
                        showCopyDialog((param.args.getOrNull(2) as? View)?.context)
                    }
                }).also { FeatureTracker.onInstalled() }
        }.onFailure { e ->
            // 区分"类不存在（正常降级）"和"挂钩真实出错"，否则真异常会被伪装成 not found。
            // 注意：Xposed 抛的是 XposedHelpers$ClassNotFoundError（继承 Error 而非 Exception），
            // 且 Android 上 simpleName 对内部类不可靠，故用完整类名包含判断。
            if (e is ClassNotFoundException || e.javaClass.name.contains("ClassNotFoundError")) {
                Log.d("legacy comment menu holder not found, skipping")
            } else {
                Log.e("legacy comment menu holder hook failed: $e")
                FeatureTracker.onFailed(e)
            }
        }
    }

    /**
     * 新版（9.8.0+）: 评论更多菜单改为 Compose 实现，
     * 菜单项点击通过 CommentContainerImpl$attachRepository$xx$2$1
     * 的静态分发方法 (Intent, CommentItem.MenuItem, MutableStateFlow) 转发。
     * 该方法执行完同步的复制逻辑后才返回，因此 after 钩子里读剪贴板即可拿到复制内容。
     */
    private fun hookNewMenuDispatch() {
        val menuItemClass =
            "com.bilibili.app.comment3.data.model.CommentItem\$MenuItem".findClassOrNull(mClassLoader)
                ?: return
        val stateFlowName = "kotlinx.coroutines.flow.MutableStateFlow"
        val primary = runCatchingOrNull {
            "com.bilibili.app.comment3.ui.CommentContainerImpl".findClassOrNull(mClassLoader)
                ?.declaredClasses
                .orEmpty()
                .flatMap { it.declaredMethods.toList() }
                .filter { m ->
                    Modifier.isStatic(m.modifiers) && m.parameterTypes.size == 3 &&
                            m.parameterTypes[1] == menuItemClass &&
                            m.parameterTypes[2].name == stateFlowName
                }
        }
        val dispatchMethods = if (!primary.isNullOrEmpty()) primary else runCatchingOrNull {
            Log.d("new comment menu dispatch: primary scan failed, fallback to allClassesList")
            mClassLoader
                .allClassesList(BiliBiliPackage::findRealClassloader)
                .asSequence()
                .filter {
                    it.startsWith("com.bilibili.app.comment3.ui.CommentContainerImpl\$attachRepository\$")
                }
                .mapNotNull { it.findClassOrNull(mClassLoader) }
                .flatMap { c ->
                    c.declaredMethods.asSequence().filter { m ->
                        Modifier.isStatic(m.modifiers) && m.parameterTypes.size == 3 &&
                                m.parameterTypes[1] == menuItemClass &&
                                m.parameterTypes[2].name == stateFlowName
                    }
                }
                .toList()
        }
        val candidates = dispatchMethods.orEmpty()
        // 同一逻辑链上可能同时存在"桥接方法"与真正的实现：例如 b(...) 只是转调
        // invokeSuspend$lambda$1_0(...)，两者签名都符合筛选条件。若全部 hook，
        // 一次点击会触发两次 after-hook、弹两次对话框。
        // 策略：优先只 hook 名字含 lambda 的实现方法（两条调用路径最终都会落到它）；
        // 若没有实现方法，则全部 hook，并由下面的时间去重兜底。
        val lambdaMethods = candidates.filter { it.name.contains("lambda", ignoreCase = true) }
        val toHook = if (lambdaMethods.isNotEmpty()) lambdaMethods else candidates
        Log.d(
            "CopyCommentHook: dispatch 候选 ${candidates.size} 个，hook ${toHook.size} 个：" +
                    toHook.joinToString { m -> "${m.declaringClass.simpleName}#${m.name}" }
        )
        var lastDispatchAt = 0L
        var lastMenuText: String? = null
        toHook.forEach { method ->
            method.hookAfterMethod { param ->
                val menu = param.args.getOrNull(1) ?: return@hookAfterMethod
                val menuText = menu.toString()
                if (!menuText.contains("COPY")) return@hookAfterMethod
                val now = System.currentTimeMillis()
                if (menuText == lastMenuText && now - lastDispatchAt < DISPATCH_DEDUPE_MS) {
                    Log.d("CopyCommentHook: 忽略重复 dispatch（间隔 ${now - lastDispatchAt}ms）")
                    return@hookAfterMethod
                }
                lastDispatchAt = now
                lastMenuText = menuText
                Log.d("CopyCommentHook: menu dispatch ${method.declaringClass?.name}#${method.name}")
                debugLog("dispatch menu: ${menuText.take(80)}")
                showCopyDialog(null)
            }
        }
        if (candidates.isEmpty()) {
            Log.d("new comment menu dispatch not found, skipping")
        }
    }

    /**
     * 9.24.0+ 评论更多菜单改为 BottomSheet 对话框 CommentMoreMenuDialog，
     * 点击菜单项由 e6w 直接回调 dialog.M（Function1<MenuItem.Action, Unit>），
     * 不再经过 CommentContainerImpl 的菜单分发 lambda，所以单独给三个菜单 Adapter 的
     * 回调包装一层，等原始回调同步复制完剪贴板后弹“自由复制内容”对话框。
     */
    private fun hookNewMenuDialog() {
        val clazz = "com.bilibili.app.comment3.ui.widget.menu.CommentMoreMenuDialog"
            .findClassOrNull(mClassLoader)
        if (clazz == null) {
            Log.d("new comment menu dialog not found, skipping")
            return
        }
        val hooker = object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                debugLog("CommentMoreMenuDialog hook fired: ${param.method?.name} fields=${param.thisObject?.javaClass?.declaredFields?.joinToString { it.name + ":" + it.type.simpleName }}")
                wrapDialogAdapters(param.thisObject)
            }
        }
        runCatching {
            XposedHelpers.findAndHookMethod(
                clazz, "onViewCreated", View::class.java, android.os.Bundle::class.java, hooker
            ).also { FeatureTracker.onInstalled() }
            debugLog("dialog onViewCreated hooked")
        }.onFailure { e ->
            Log.e("comment menu dialog onViewCreated hook failed: $e")
            debugLog("dialog onViewCreated hook failed: $e")
            FeatureTracker.onFailed(e)
        }
        runCatching {
            XposedHelpers.findAndHookMethod(clazz, "hf", hooker).also { FeatureTracker.onInstalled() }
            debugLog("dialog hf hooked")
        }.onFailure { e ->
            Log.d("comment menu dialog hf hook skipped: $e")
            debugLog("dialog hf hook skipped: $e")
            FeatureTracker.onFailed(e)
        }
    }

    /**
     * 9.24.0 视频详情页等新评论走 kntr Compose 实现，长按菜单由
     * kntr.common.comment.page.ui.CommentMoreMenuKt.a(...) 渲染。
     * smali 实测：“复制”菜单项的图标是 getCopy_line_500，其 onClick 是
     * af1(0x1, p5, comment)，af1.invoke 读 w3q1.h（评论文本）后调用 p5 复制。
     * 所以复制回调是第 6 个参数（下标 5，Function1<String, Unit>），不是 p12（那是“引用”项）。
     * 把它包一层：原回调执行完（剪贴板已写入）后弹出“自由复制内容”对话框。
     */
    private fun hookComposeMoreMenu() {
        val clazz = "kntr.common.comment.page.ui.CommentMoreMenuKt"
            .findClassOrNull(mClassLoader) ?: run {
            Log.d("CopyCommentHook: kntr CommentMoreMenuKt not found, skipping")
            debugLog("kntr CommentMoreMenuKt not found")
            return
        }
        val function0Name = "kotlin.jvm.functions.Function0"
        val target = clazz.declaredMethods.filter { m ->
            Modifier.isStatic(m.modifiers) && m.name == "a" &&
                    m.parameterTypes.size == 16 &&
                    m.parameterTypes[2].name == function0Name &&
                    m.returnType == Void.TYPE
        }
        if (target.isEmpty()) {
            Log.d("CopyCommentHook: kntr CommentMoreMenuKt#a not found, skipping")
            return
        }
        val wrappers = IdentityHashMap<Any, Any>()
        target.forEach { method ->
            runCatching {
                method.hookBeforeMethod { param ->
                    debugLog("kntr menu entering: p5=${param.args.getOrNull(5)?.javaClass?.name} p0=${param.args.getOrNull(0)?.javaClass?.name}")
                    val orig = param.args.getOrNull(5) ?: return@hookBeforeMethod
                    val iface = findFunction1Interface(orig.javaClass) ?: run {
                        debugLog("kntr p5 has no Function1 interface: ${orig.javaClass.name}")
                        return@hookBeforeMethod
                    }
                    val wrapped = synchronized(wrappers) {
                        wrappers.getOrPut(orig) { wrapCopyCallback(iface, orig, this) }
                    }
                    param.args[5] = wrapped
                }
            }.onFailure { Log.e("CopyCommentHook: kntr menu hook failed: $it") }
        }
        Log.d("CopyCommentHook: hooked kntr menu copy callback (${target.size} method)")
        debugLog("kntr menu hooked: ${target.size} method(s)")
    }

    /**
     * B站 9.24 的 kntr 菜单回调类由目标 App 的 ClassLoader 加载，其
     * kotlin.jvm.functions.Function1 与模块 ClassLoader 里的不是同一个 Class，
     * 因此不能用 Kotlin 的 `is Function1` 判断，也不能用模块侧类直接包装；
     * 必须用目标接口类型创建 java.lang.reflect.Proxy（InvocationHandler 来自 boot classpath，
     * 跨 ClassLoader 安全），再反射调用原回调。
     */
    private fun findFunction1Interface(cls: Class<*>): Class<*>? {
        if (cls.name == "kotlin.jvm.functions.Function1") return cls
        cls.interfaces.forEach { i -> findFunction1Interface(i)?.let { return it } }
        return cls.superclass?.let { findFunction1Interface(it) }
    }

    /**
     * 复制回调专用包装：不再调用原回调（原回调会把整条评论写进剪贴板，
     * 导致“先复制全部”），而是拿到评论文本直接弹自由复制对话框；
     * 只有用户点“复制全部”才真正写剪贴板。
     */
    private fun wrapCopyCallback(iface: Class<*>, original: Any, hook: CopyCommentHook): Any {
        val handler = InvocationHandler { proxy, method, args ->
            if (method.name == "invoke" && method.parameterTypes.size == 1) {
                val arg = args?.getOrNull(0)
                hook.debugLog("copy proxy invoke, arg=${arg?.javaClass?.name}")
                hook.onCopyText(arg as? CharSequence)
                null
            } else when (method.name) {
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "BiliRoamingCopy(copy)"
                else -> null
            }
        }
        return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface), handler)
    }

    private fun onCopyText(text: CharSequence?) {
        val t = text?.toString()
        if (t.isNullOrEmpty()) {
            debugLog("copy proxy: empty text, fallback to clipboard")
            Handler(Looper.getMainLooper()).post { showCopyDialog(null) }
            return
        }
        Handler(Looper.getMainLooper()).postDelayed({ showCopyDialog(null, t) }, 80L)
    }

    private fun wrapFunction1(
        iface: Class<*>,
        original: Any,
        tag: String,
        onResult: (Any?) -> Unit,
        hook: CopyCommentHook
    ): Any {
        val handler = InvocationHandler { proxy, method, args ->
            if (method.name == "invoke" && method.parameterTypes.size == 1) {
                val arg = args?.getOrNull(0)
                hook.debugLog("$tag proxy invoke")
                val result = iface.getMethod("invoke", Object::class.java).invoke(original, arg)
                runCatching { onResult(arg) }
                result
            } else when (method.name) {
                "equals" -> proxy === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "BiliRoamingCopy($tag)"
                else -> null
            }
        }
        return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface), handler)
    }

    private fun wrapDialogAdapters(dialog: Any?) {
        if (dialog == null) return
        val anchor = runCatchingOrNull {
            dialog.javaClass.getMethod("getContext").invoke(dialog) as? Context
        }
        var wrapped = 0
        runCatchingOrNull {
            dialog.javaClass.declaredFields.forEach { field ->
                if (Modifier.isStatic(field.modifiers)) return@forEach
                field.isAccessible = true
                val adapter = runCatchingOrNull { field.get(dialog) } ?: return@forEach
                val callbackField = adapter.javaClass.declaredFields.firstOrNull { f ->
                    findFunction1Interface(f.type) != null
                } ?: return@forEach
                callbackField.isAccessible = true
                val callback = runCatchingOrNull { callbackField.get(adapter) } ?: return@forEach
                if (Proxy.isProxyClass(callback.javaClass)) return@forEach
                val iface = findFunction1Interface(callback.javaClass) ?: return@forEach
                val copyOnResult: (Any?) -> Unit = { arg ->
                    if (arg?.toString()?.contains("COPY") == true) onMenuCopied(anchor)
                }
                callbackField.set(adapter, wrapFunction1(iface, callback, "dialog", copyOnResult, this))
                wrapped++
            }
        }
        if (wrapped > 0) Log.d("CopyCommentHook: wrapped $wrapped comment menu callbacks")
        debugLog("wrapped $wrapped callback(s) in dialog")
    }

    @Volatile
    private var lastDialogAt = 0L

    private fun onMenuCopied(anchor: Context?) {
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (now - lastDialogAt < DISPATCH_DEDUPE_MS) return
            lastDialogAt = now
        }
        showCopyDialog(anchor)
    }

    private class CopyAwareMenuCallback(
        private val original: Function1<Any?, Any?>,
        private val hook: CopyCommentHook,
        private val anchor: Context?
    ) : Function1<Any?, Any?> {
        override fun invoke(p1: Any?): Any? {
            hook.debugLog("dialog adapter callback invoked: p1=${p1?.toString()?.take(100)}")
            val result = original.invoke(p1)
            if (p1?.toString()?.contains("COPY") == true) hook.onMenuCopied(anchor)
            return result
        }
    }

    private fun debugLog(msg: String) {
        runCatching {
            val dir = File("/sdcard/Android/media/tv.danmaku.bili")
            if (!dir.exists()) dir.mkdirs()
            File(dir, "br-copy.log").appendText("${System.currentTimeMillis()} $msg\n")
        }
    }

    private fun showCopyDialog(anchor: Context?, explicitText: CharSequence? = null) {
        val clipboard =
            currentContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // 复制回调直接拿到评论文本时用它；否则退回读剪贴板（对话框/旧分发路径）
        val txt: CharSequence? = explicitText
            ?: runCatchingOrNull { clipboard.primaryClip?.getItemAt(0)?.text }
        if (txt.isNullOrEmpty()) {
            Log.d("CopyCommentHook: 剪贴板为空，跳过对话框")
            debugLog("showCopyDialog: clipboard empty")
            return
        }
        // Application Context 没有窗口 token，show() 会抛 WindowManager.BadTokenException，
        // 所以优先用触发点的 View/Activity 上下文，退回到最近 resumed 的 Activity。
        val dialogContext = (anchor as? Activity) ?: CurrentActivity.activity ?: run {
            Log.d("CopyCommentHook: 没有可用的 Activity 上下文，跳过对话框")
            debugLog("showCopyDialog: no Activity context")
            return
        }
        FeatureTracker.hit(TAG)
        debugLog("showCopyDialog: showing, textLen=${txt.length}")
        AlertDialog.Builder(dialogContext, getResId("AppTheme.Dialog.Alert", "style"))
            .run {
                setTitle("自由复制内容")
                setMessage(txt)
                setPositiveButton("完成") { _, _ -> }
                setNegativeButton("复制全部") { _, _ ->
                    runCatchingOrNull {
                        clipboard.setPrimaryClip(ClipData.newPlainText("", txt))
                    }
                }
                show()
            }.apply {
                findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
            }
    }
}
