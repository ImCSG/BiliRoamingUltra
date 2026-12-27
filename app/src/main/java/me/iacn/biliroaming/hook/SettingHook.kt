package me.iacn.biliroaming.hook

import android.app.Activity
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import kotlin.math.abs
import me.iacn.biliroaming.BiliBiliPackage.Companion.instance
import me.iacn.biliroaming.SettingDialog
import me.iacn.biliroaming.utils.*
import java.lang.reflect.Constructor
import java.lang.reflect.Proxy


class SettingHook(classLoader: ClassLoader) : BaseHook(classLoader) {
    private var startSetting = false

    /** 已确认含菜单数据的适配器类（弱引用，避免泄漏）。 */
    private val knownMenuAdapterClasses: MutableSet<Class<*>> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<Class<*>, Boolean>())

    /**
     * 类名含 "mine" 的适配器类（弱引用）。
     * 类名判断只在 setAdapter / 每个类的首次 notify 时做一次，notify 热路径只做 O(1) 集合查找。
     */
    private val mineNamedAdapterClasses: MutableSet<Class<*>> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<Class<*>, Boolean>())

    /** hookinfo 里的「我的」页适配器类（可能为 null）。 */
    private var mineAdapterClass: Class<*>? = null

    /** 「我的」页适配器里存放菜单数据的字段（可能为 null）。 */
    private var mineAdapterDataField: java.lang.reflect.Field? = null

    /** 最近一次记录「我的」页路由请求的时间（诊断节流）。 */
    private var lastMineRouteLogAt = 0L

    /** 底部标签候选是否已记录（避免每次 onResume 刷屏）。 */
    @Volatile
    private var bottomTabEntryReported = false

    /** 最近一次 onResume 的主 Activity（9.25 底部标签为 Compose 视图，长按兜底与路由兜底用）。 */
    private var lastResumedActivityRef: WeakReference<Activity>? = null

    /** 通过路由/触摸入口弹出设置的节流时间戳（避免多入口重复弹窗）。 */
    private var settingShownAt = 0L

    /** 底部 Compose 标签触摸长按 hook 是否已安装。 */
    private var touchLongPressInstalled = false
    private val touchHandler by lazy { Handler(Looper.getMainLooper()) }
    private var touchLongPressFired = false
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var touchLongPressTask: Runnable? = null

    /**
     * 底部「我的」标签实际可长按区域（屏幕坐标），由 [refreshMineTabHitRects] 从视图树里
     * 找到的候选视图（含 HD/平板的 View 版标签栏）算出来；为空时退回旧的右下角固定区域。
     * 1.0.10：平板「我的」标签不一定在屏幕最右侧（HD 的 TabHost 是居中/有限宽度的），
     * 固定 `x >= 0.72w` 在平板上永远命不中，所以改成按实际标签位置判断。
     */
    @Volatile
    private var mineTabHitRects: List<Rect> = emptyList()
    @Volatile
    private var mineTabHitScannedAt = 0L

    private fun showSettingOnce(activity: Activity) {
        val now = SystemClock.uptimeMillis()
        if (now - settingShownAt < 700L) return
        settingShownAt = now
        SettingDialog.show(activity)
    }

    /** 从 Context / Fragment 等对象解析 Activity，解析不到时退回最近 onResume 的主 Activity。 */
    private fun findActivityFrom(target: Any?): Activity? {
        if (target == null) return lastResumedActivityRef?.get()
        if (target is Activity) return target
        if (target is android.content.Context) {
            var ctx: android.content.Context? = target
            var guard = 0
            while (ctx != null && guard++ < 8) {
                if (ctx is Activity) return ctx
                ctx = (ctx as? android.content.ContextWrapper)?.baseContext
            }
        }
        val viaGet = runCatchingOrNull { target.callMethodAs<Any?>("getActivity") }
        if (viaGet is Activity) return viaGet
        return lastResumedActivityRef?.get()
    }

    /**
     * RecyclerView.Adapter.notify* 的统一回调。
     *
     * 原先基类（5 个重载）与「我的」页具体 adapter 类各挂一份 hook；`Class.methods` 包含
     * 继承来的方法，同一 Member 会被 hook 两次（报告 D-03）。现在只保留这一份回调，由基类
     * hook 与具体类「覆写」方法共用，功能合并、不再重复安装。
     */
    private val adapterNotifyHooker: Hooker = hooker@{ param ->
        val adapter = param.thisObject ?: return@hooker
        val adapterClass = adapter.javaClass
        // 1) 已知「我的」页适配器：按安装时解析好的数据字段直接注入（等价于原先
        //    hookAdapterFallback 内部单独安装的那套 notify hook）。
        val knownAdapterClass = mineAdapterClass
        if (knownAdapterClass != null && knownAdapterClass.isInstance(adapter)) {
            val data = runCatching { mineAdapterDataField?.get(adapter) as? MutableList<*> }.getOrNull()
            if (data != null) injectSettingItem(data)
        }
        // 2) 内容形态扫描（等价于原先基类 notify hook）。热路径 gate 只有两次弱集合 O(1)
        //    查找；类名 ignoreCase 判断每个适配器类只做一次，之后走缓存集合。
        if (!knownMenuAdapterClasses.contains(adapterClass) &&
            !mineNamedAdapterClasses.contains(adapterClass)
        ) {
            if (!adapterClass.name.contains("mine", true)) return@hooker
            mineNamedAdapterClasses.add(adapterClass)
        }
        val groups = scanMenuGroups(adapter) ?: return@hooker
        knownMenuAdapterClasses.add(adapterClass)
        injectSettingItem(groups)
    }

    override fun startHook() {
        Log.d("startHook: Setting")

        instance.splashActivityClass?.hookBeforeMethod("onCreate", Bundle::class.java) { param ->
            val self = param.thisObject as Activity
            startSetting = self.intent.hasExtra(START_SETTING_KEY)
        }

        instance.mainActivityClass?.hookAfterMethod("onResume") { param ->
            val activity = param.thisObject as? Activity ?: return@hookAfterMethod
            lastResumedActivityRef = WeakReference(activity)
            // 冷启动时由 splash 捕获标记；部分机型/场景 splash 不会创建，
            // 这里再检查主 Activity 的 Intent，保证从模块 App 跳转一定能打开设置。
            if (startSetting || activity.intent?.hasExtra(START_SETTING_KEY) == true) {
                startSetting = false
                activity.intent?.removeExtra(START_SETTING_KEY)
                SettingDialog.show(activity)
            }
            // 9.25 起底部标签是 Compose 视图（WindowAwareComposeView），View 树里没有「我的」
            // TextView，旧的长按查找找不到候选；改用触摸事件观察兜底（不拦截原事件）。
            runCatching { installMineTabTouchLongPress() }
                .onFailure { Log.d("SettingHook: 底部标签触摸长按安装失败 $it") }
            // 底部「我的」标签候选只做诊断记录（1.0.8 在这里改写 View 的 longClick 状态，
            // 可能抢走标签文字的点击事件，1.0.9 起不再改动 View 树）。
            activity.window?.decorView?.postDelayed({
                runCatching {
                    installMineTabLongPress(activity)
                }.onFailure { Log.d("SettingHook: 底部标签入口安装失败 $it") }
            }, BOTTOM_TAB_ENTRY_DELAY_MS)
        }

        instance.mainActivityClass?.hookBeforeMethod(
            "onCreate",
            Bundle::class.java
        ) { param ->
            val bundle = param.args[0] as? Bundle
            bundle?.remove("android:fragments")
        }

        instance.drawerClass?.hookAfterMethod(
            "onCreateView",
            LayoutInflater::class.java,
            ViewGroup::class.java,
            Bundle::class.java
        ) { param ->
            val navSettingId = getId("nav_settings")
            val nav =
                param.thisObject.javaClass.declaredFields.first { it.type.name == "android.support.design.widget.NavigationView" }.name
            (param.thisObject.getObjectField(nav)
                ?: param.result).callMethodAs<View>("findViewById", navSettingId)
                .setOnLongClickListener {
                    SettingDialog.show(param.thisObject.callMethodAs<Activity>("getActivity"))
                    true
                }
        }

        instance.homeCenters().forEach { (c, m) ->
            c?.hookBeforeAllMethods(m) { param ->
                @Suppress("UNCHECKED_CAST")
                val list = param.args[1] as? MutableList<Any>
                    ?: param.args[1]?.getObjectFieldOrNullAs<MutableList<Any>>("moreSectionList")
                    ?: return@hookBeforeAllMethods

                val itemList = list.lastOrNull()?.let {
                    if (it.javaClass != instance.menuGroupItemClass) it.getObjectFieldOrNullAs<MutableList<Any>>(
                        "itemList"
                    ) else list
                } ?: list

                // 报告 U-12：先做去重判断，已含设置项时不再反射构造 item
                itemList.forEach {
                    if (try {
                            it.getIntField("id") == SETTING_ID
                        } catch (t: Throwable) {
                            it.getLongField("id") == SETTING_ID.toLong()
                        }
                    ) return@hookBeforeAllMethods
                }
                val item = makeSettingItem() ?: return@hookBeforeAllMethods
                itemList.add(item)
            }
        }

        instance.settingRouterClass?.hookBeforeAllConstructors { param ->
            if (param.args[1] != SETTING_URI) return@hookBeforeAllConstructors
            val routerType = (param.method as Constructor<*>).parameterTypes[3]
            param.args[3] = Proxy.newProxyInstance(
                routerType.classLoader,
                arrayOf(routerType)
            ) { _, method, _ ->
                val returnType = method.returnType
                Proxy.newProxyInstance(
                    returnType.classLoader,
                    arrayOf(returnType)
                ) { _, method2, args ->
                    when (method2.returnType) {
                        Boolean::class.javaPrimitiveType -> false
                        else -> {
                            if (method2.parameterTypes.isNotEmpty() &&
                                method2.parameterTypes[0].name == "android.app.Activity"
                            ) {
                                val currentActivity = args[0] as Activity
                                SettingDialog.show(currentActivity)
                            }
                            null
                        }
                    }
                }
            }
        }

        // 8.97.0+: 解析「我的」页适配器数据字段。setAdapter / notify* 的 hook 已统一到
        // installGenericAdapterInjection（原 hookAdapterAttach 的 setAdapter hook 与
        // hookAdapterFallback 里的 notify hook 已合并，避免同一 Member 重复挂载）。
        instance.mineAdapterClass?.let { adapterClass ->
            mineAdapterClass = adapterClass
            mineAdapterDataField = hookAdapterFallback(adapterClass)
            if (mineAdapterDataField == null) {
                Log.e(
                    "SettingHook: 我的页适配器数据字段未找到，入口注入不可用" +
                            "（${adapterClass.name}）"
                )
            }
        }

        installGenericAdapterInjection()
        installMineV2Injection()
        installHdMineInjection()
        installHdRouterHook()
        installSettingRouteHook()
    }

    /**
     * 9.25+ V2 我的页（Compose）菜单项点击走 `RouteRequestKt.toRouteRequest(String)` →
     * `BLRouter.routeTo(RouteRequest, Context)`；自定义 URI 没有注册路由处理器，`routeTo` 往往
     * 直接返回失败（或被应用消费），所以在这里直接按 URI 截获弹出设置。
     */
    private fun installSettingRouteHook() {
        val cls = "com.bilibili.lib.blrouter.RouteRequestKt".findClassOrNull(mClassLoader) ?: return
        var hooks = 0
        cls.declaredMethods.filter { m ->
            m.name == "toRouteRequest" && m.parameterTypes.size == 1 &&
                    m.parameterTypes[0] == String::class.java
        }.forEach { method ->
            runCatching {
                method.hookAfterMethod { param ->
                    val uri = param.args[0] as? String ?: return@hookAfterMethod
                    if (uri != SETTING_URI) {
                        logMineRoute("toRouteRequest", uri)
                        return@hookAfterMethod
                    }
                    val activity = lastResumedActivityRef?.get() ?: return@hookAfterMethod
                    Log.d("SettingHook: 通过 toRouteRequest 拦截打开设置")
                    showSettingOnce(activity)
                }
                hooks++
            }.onFailure { Log.d("SettingHook: toRouteRequest hook 失败 $it") }
        }
        Log.d("SettingHook: toRouteRequest 钩子=$hooks")
    }

    /** 仅记录「我的」页相关路由请求（节流 1 秒），用于排查点击底部「我的」不跳转。 */
    private fun logMineRoute(source: String, uri: String) {
        if (!uri.contains("user_center/mine") && !uri.startsWith("bilibili://user_center")) return
        val now = SystemClock.uptimeMillis()
        if (now - lastMineRouteLogAt < 1000L) return
        lastMineRouteLogAt = now
        Log.d("SettingHook: 路由诊断 $source uri=${uri.take(120)}")
    }

    /**
     * 底部「我的」标签触摸长按兜底（9.25+ Compose 标签栏）。
     *
     * hook `Activity.dispatchTouchEvent`，只观察主 Activity 右下角「我的」标签区域：按下后
     * 500ms 内未移动/抬起则弹出设置。不修改事件，不拦截原点击行为。
     */
    private fun installMineTabTouchLongPress() {
        if (touchLongPressInstalled) return
        val method = runCatchingOrNull {
            Activity::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
        } ?: return
        runCatching {
            method.hookBeforeMethod { param ->
                runCatching {
                    val activity = param.thisObject as? Activity ?: return@runCatching
                    val mainCls = instance.mainActivityClass ?: return@runCatching
                    if (!mainCls.isInstance(activity)) return@runCatching
                    val ev = param.args[0] as? MotionEvent ?: return@runCatching
                    val decor = activity.window?.decorView ?: return@runCatching
                    val w = decor.width
                    val h = decor.height
                    if (w <= 0 || h <= 0) return@runCatching
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            touchLongPressFired = false
                            touchLongPressTask?.let { touchHandler.removeCallbacks(it) }
                            touchLongPressTask = null
                            val now = SystemClock.uptimeMillis()
                            if (now - mineTabHitScannedAt > 3000L) {
                                refreshMineTabHitRects(activity)
                            }
                            val rects = mineTabHitRects
                            val pointX = ev.rawX.toInt()
                            val pointY = ev.rawY.toInt()
                            // 1) 命中实际找到的「我的」标签视图区域（手机/平板普通版/HD 通用）；
                            // 2) 兜底：右下角区域（手机）或平板底部区域（标签栏位置不定，可能居中/靠左）。
                            val inCandidate = rects.any { it.contains(pointX, pointY) }
                            val tablet = decor.resources.configuration
                                .smallestScreenWidthDp >= 600
                            val inFallback = ev.y >= h * 0.85f &&
                                    (ev.x >= w * 0.72f || tablet)
                            if (inCandidate || inFallback) {
                                touchStartX = ev.rawX
                                touchStartY = ev.rawY
                                val task = Runnable {
                                    if (!touchLongPressFired) {
                                        touchLongPressFired = true
                                        Log.d("SettingHook: 通过底部「我的」标签长按打开设置")
                                        showSettingOnce(activity)
                                    }
                                }
                                touchLongPressTask = task
                                touchHandler.postDelayed(task, 500L)
                            }
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (touchLongPressTask != null &&
                                (abs(ev.rawX - touchStartX) > 24f || abs(ev.rawY - touchStartY) > 24f)
                            ) {
                                touchLongPressTask?.let { touchHandler.removeCallbacks(it) }
                                touchLongPressTask = null
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            touchLongPressTask?.let { touchHandler.removeCallbacks(it) }
                            touchLongPressTask = null
                        }
                    }
                }
            }
            touchLongPressInstalled = true
            Log.d("SettingHook: 底部标签触摸长按钩子已安装")
        }.onFailure { Log.d("SettingHook: 底部标签触摸长按 hook 失败 $it") }
    }

    /**
     * 哔哩哔哩 HD（平板）2.5.x 的「我的」页菜单注入。
     *
     * HD 的「我的」页是 `HdHomeUserCenterFragment`，菜单是**扁平**的 `List<MenuGroup$Item>`
     * （不是手机版的分组结构），由 `qn(Context, List)` 写入列表并逐个向 `k95/b` 注册点击
     * handler；我们注入的项没有现成 handler，`k95/b.g` 会直接 return，所以不能只塞进适配器
     * 列表，必须在 `qn` 处理之前注入，让 `qn` 调用 `R.b(fragment, item)` 用默认 provider
     * （`tv.danmaku.bili.ui.main2.mine.provider.e`）给它注册 handler，点击时走
     * `tv.danmaku.bili.ui.h.a` → `BLRouter.routeTo`，再由 [installHdRouterHook] 打开设置。
     *
     * `qn` 是混淆名，按签名 `(Context, List) -> void` 匹配（2.5.0/2.5.1 一致）。
     */
    private fun installHdMineInjection() {
        val menuGroupItemClass = instance.menuGroupItemClass ?: return
        val fragmentClass = "tv.danmaku.bilibilihd.ui.main.mine.HdHomeUserCenterFragment"
            .findClassOrNull(mClassLoader) ?: return
        var hooks = 0
        fragmentClass.declaredMethods.filter { m ->
            m.parameterTypes.size == 2 &&
                    m.parameterTypes[0] == android.content.Context::class.java &&
                    List::class.java.isAssignableFrom(m.parameterTypes[1]) &&
                    m.returnType == Void.TYPE
        }.forEach { method ->
            runCatching {
                method.hookBeforeMethod { param ->
                    runCatching {
                        @Suppress("UNCHECKED_CAST")
                        val original = param.args[1] as? List<Any> ?: return@hookBeforeMethod
                        if (original.any { it?.javaClass == menuGroupItemClass && isSettingFlatItem(it) }) {
                            return@hookBeforeMethod
                        }
                        val item = makeSettingItem() ?: return@hookBeforeMethod
                        // 传副本：列表可能是不可变集合，且不污染调用方缓存的数据
                        val copy = ArrayList<Any>(original.size + 1)
                        copy.addAll(original)
                        copy.add(item)
                        param.args[1] = copy
                        Log.d("SettingHook: HD 我的页注入设置项（原项数=${original.size}）")
                    }.onFailure { Log.d("SettingHook: HD 我的页注入失败 $it") }
                }
                hooks++
            }.onFailure { Log.d("SettingHook: HD 我的页 hook 失败 ${method.name}: $it") }
        }
        if (hooks > 0) Log.d("SettingHook: HD 我的页注入钩子=$hooks")
    }

    private fun isSettingFlatItem(item: Any?): Boolean {
        if (item == null) return false
        val idMatch = try {
            item.getIntField("id") == SETTING_ID
        } catch (_: Throwable) {
            runCatchingOrNull { item.getLongField("id") == SETTING_ID.toLong() } ?: false
        }
        if (idMatch) return true
        return runCatchingOrNull { item.getObjectField("uri") == SETTING_URI } ?: false
    }

    /**
     * 截获 HD 里 `bilibili://biliroaming` 的路由（`BLRouter.routeTo`），直接弹出设置。
     *
     * 手机的设置入口靠 `instance.settingRouterClass` 构造 hook，HD 2.5.x 的菜单项走的是
     * `com.bilibili.lib.blrouter.BLRouter.routeTo(RouteRequest, Context/Fragment)`，
     * 这里只拦我们自己的 URI，其它路由原样放行。
     */
    private fun installHdRouterHook() {
        val routerClass = "com.bilibili.lib.blrouter.BLRouter".findClassOrNull(mClassLoader)
            ?: return
        val fragmentClass = "androidx.fragment.app.Fragment".findClassOrNull(mClassLoader)
        var hooks = 0
        routerClass.declaredMethods.filter { m ->
            m.name == "routeTo" && m.parameterTypes.size == 2 &&
                    m.parameterTypes[0].name == "com.bilibili.lib.blrouter.RouteRequest" &&
                    (m.parameterTypes[1] == android.content.Context::class.java ||
                            (fragmentClass != null && m.parameterTypes[1] == fragmentClass))
        }.forEach { method ->
            runCatching {
                method.hookBeforeMethod { param ->
                    runCatching {
                        val request = param.args[0] ?: return@runCatching
                        val data = runCatchingOrNull {
                            request.callMethodAs<Any?>("getData")
                        } ?: return@runCatching
                        val uriText = data.toString()
                        if (uriText != SETTING_URI && !uriText.startsWith("$SETTING_URI?")) {
                            logMineRoute("routeTo", uriText)
                            return@runCatching
                        }
                        val activity = findActivityFrom(param.args[1]) ?: return@runCatching
                        Log.d("SettingHook: 通过路由拦截打开设置")
                        showSettingOnce(activity)
                        param.result = null
                    }.onFailure { Log.d("SettingHook: HD 路由拦截失败 $it") }
                }
                // 记录「我的」页路由的返回结果（OK/NOT_FOUND/...），只读不改
                runCatching {
                    method.hookAfterMethod { param ->
                        runCatching {
                            val resp = param.result ?: return@runCatching
                            val code = runCatchingOrNull {
                                resp.callMethodAs<Any?>("component1")?.toString()
                            }
                            val msg = runCatchingOrNull {
                                resp.callMethodAs<Any?>("component3")?.toString()
                            }
                            val req = param.args[0] ?: return@runCatching
                            val uriText = runCatchingOrNull {
                                req.callMethodAs<Any?>("getData")?.toString()
                            } ?: return@runCatching
                            if (uriText.contains("user_center/mine") || uriText.startsWith("bilibili://user_center")) {
                                Log.d("SettingHook: 路由诊断 routeTo 返回 code=$code msg=${(msg ?: "").take(80)}")
                            }
                        }
                    }
                }.onFailure { Log.d("SettingHook: 路由诊断 after hook 失败 $it") }
                hooks++
            }.onFailure { Log.d("SettingHook: HD 路由 hook 失败 $it") }
        }
        if (hooks > 0) Log.d("SettingHook: HD 路由拦截钩子=$hooks")
    }

    /**
     * 9.25+ 新版「我的」页（Compose V2）注入。
     *
     * 9.25 起「我的」页会按 `dd.wide_mine_v2` 开关切到 V2 Compose 实现（`MineUserCenterViewModelV2`），
     * 数据是 `AccountMineV2.D` 里的 `List<MenuGroupV2>`，经 collector 构建为 `py0` 状态后发布。
     * 只给 V1 的 `MenuGroup$Item`/RecyclerView 注入在这条链路上不会显示，表现为「设置入口只在
     * 第一次（还没切到 V2 时）出现，之后包括重启都不见」。这里 hook 状态构建点 `py0.copy`
     * （静态方法 `py0.a`），在已经映射为 Normal 的分组里补入 V2 设置项。
     *
     * 该链路仅存在于 9.25+；旧版本找不到相关类时直接跳过，不影响 V1 注入。
     */
    private fun installMineV2Injection() {
        // 注意：9.25 的 py0 在默认包（无包名，`Lpy0;`），不是 mineV2 包下。
        val py0Class = "py0".findClassOrNull(mClassLoader)
            ?: "tv.danmaku.bili.ui.main2.mineV2.py0".findClassOrNull(mClassLoader)
        if (py0Class == null) {
            Log.d("SettingHook: V2 跳过（未找到 py0）")
            return
        }
        val itemClass = "com.bilibili.lib.homepage.mine.MenuGroupV2\$Item"
            .findClassOrNull(mClassLoader)
        if (itemClass == null) {
            Log.d("SettingHook: V2 跳过（未找到 MenuGroupV2\$Item）")
            return
        }
        val typeEnum = "tv.danmaku.bili.ui.main2.mineV2.MenuGroupsType"
            .findClassOrNull(mClassLoader)
        if (typeEnum == null) {
            Log.d("SettingHook: V2 跳过（未找到 MenuGroupsType）")
            return
        }
        val normalOrdinal = typeEnum.enumConstants
            ?.mapNotNull { it as? Enum<*> }
            ?.firstOrNull { it.name == "Normal" }?.ordinal
        if (normalOrdinal == null) {
            Log.d("SettingHook: V2 跳过（未找到 Normal 枚举）")
            return
        }
        val copyMethod = py0Class.declaredMethods.firstOrNull {
            it.name == "a" && it.parameterTypes.size == 10 &&
                    List::class.java.isAssignableFrom(it.parameterTypes[3])
        }
        if (copyMethod == null) {
            Log.d("SettingHook: V2 跳过（未找到 py0.a 10 参 copy）")
            return
        }
        runCatching {
            copyMethod.hookBeforeMethod { param ->
                runCatching {
                    // py0.a 的 copy 掩码：0x10 表示第 4 个字段（d，List）取默认值 py0.d，
                    // 否则使用调用方传入的 args[3]。此前写成 0x4 会误把新列表当成旧列表，
                    // 注入到不再使用的分组里（平板/宽屏布局走了带掩码的调用路径时入口消失）。
                    val mask = param.args[9] as? Int ?: 0
                    @Suppress("UNCHECKED_CAST")
                    val passed = param.args[3] as? List<Any>
                    @Suppress("UNCHECKED_CAST")
                    val current = param.args[0]?.getObjectFieldOrNullAs<List<Any>>("d")
                    val groups = if (mask and 0x10 != 0) current else passed
                    val other = if (mask and 0x10 != 0) passed else current
                    if (groups != null) {
                        injectSettingItemV2(groups, itemClass, normalOrdinal)
                    }
                    // 保险：另一份列表（若不同）也注入一份，去重逻辑保证幂等
                    if (other != null && other !== groups) {
                        injectSettingItemV2(other, itemClass, normalOrdinal)
                    }
                }.onFailure { Log.d("SettingHook: V2 注入失败 $it") }
            }
        }.onFailure { Log.d("SettingHook: V2 注入钩子安装失败 $it") }
        Log.d("SettingHook: V2 我的页注入钩子已安装")
    }

    /** 向 V2 我的页分组数据注入「哔哩漫游设置」（去重，可重复调用）。 */
    private fun injectSettingItemV2(
        groups: List<Any>,
        itemClass: Class<*>,
        normalOrdinal: Int
    ) {
        if (groups.isEmpty()) return
        for (group in groups) {
            val itemList = runCatchingOrNull {
                group.callMethodAs<List<Any>?>("getItemList")
            } ?: continue
            if (itemList.any { isSettingV2Item(it) }) return
        }
        var target: MutableList<Any>? = null
        for (group in groups.asReversed()) {
            val viewType = runCatchingOrNull {
                group.callMethodAs<Int>("getViewType")
            } ?: continue
            if (viewType != normalOrdinal) continue
            val itemList = runCatchingOrNull {
                group.callMethodAs<MutableList<Any>?>("getItemList")
            } ?: continue
            if (itemList.isNotEmpty()) {
                target = itemList
                break
            }
        }
        if (target == null) {
            Log.dThrottled("settingInjectV2NoGroup", "SettingHook: V2 未找到可用 Normal 分组，跳过注入")
            return
        }
        val item = makeSettingItemV2(itemClass) ?: return
        runCatching { target.add(0, item) }
            .onFailure { Log.d("SettingHook: V2 设置项添加失败 $it") }
            .onSuccess { Log.d("SettingHook: 已注入 V2 设置项（项数=${target.size}）") }
    }

    private fun isSettingV2Item(item: Any?): Boolean {
        if (item == null) return false
        val id = runCatchingOrNull { item.getLongField("id") } ?: return false
        return id == SETTING_ID.toLong()
    }

    private fun makeSettingItemV2(itemClass: Class<*>): Any? = runCatchingOrNull {
        val item = itemClass.new()
        item.setLongField("id", SETTING_ID.toLong())
        item.setObjectField("title", "哔哩漫游设置")
            .setObjectField("icon", SETTING_ICON)
            .setObjectField("uri", SETTING_URI)
        item.setIntField("visible", 1)
        item.setBooleanField("localShow", true)
        item
    }.also { if (it == null) Log.d("SettingHook: makeSettingItemV2 失败") }

    /**
     * 通用注入：不依赖具体适配器类名，按"内容形态"识别「我的」页适配器。
     *
     * 部分设备/改版包上，[instance.mineAdapterClass] 记录的类名可能与实际运行的类不一致，
     * 导致针对该类的 notify / setAdapter 钩子永不触发。这里改为全局 hook：
     *  - RecyclerView.setAdapter（任意适配器）
     *  - RecyclerView.Adapter 基类的 notify* 全量重载
     * 对类名带 "mine" 的适配器，扫描字段找 "MenuGroup 列表"，找到就注入。
     *
     * 去重（报告 D-02 / D-03）：setAdapter 与 notify* 原先各有两个安装点
     * （本函数 + 已删除的 hookAdapterAttach / hookAdapterFallback 内的 notify 分支），
     * 同一 Member 会被 hook 两次。现在每个 Member 只安装一次：
     *  - setAdapter 保留本函数这一份，并合并原先「我的页适配器主动注入」的兜底；
     *  - notify* 仅保留基类这份 + 具体 adapter 真正「覆写」的方法（见文件底部）。
     */
    private fun installGenericAdapterInjection() {
        val recyclerViewClass =
            "androidx.recyclerview.widget.RecyclerView".findClassOrNull(mClassLoader) ?: return
        var setAdapterHooks = 0
        recyclerViewClass.declaredMethods
            .filter { it.name == "setAdapter" }
            .forEach { method ->
                runCatching {
                    method.hookAfterMethod { param ->
                        val adapter = param.args[0] ?: return@hookAfterMethod
                        val view = param.thisObject as? View ?: return@hookAfterMethod
                        val adapterClass = adapter.javaClass
                        // 类名判断从 notify 热路径挪到这里：每个适配器实例的 setAdapter 只判断一次
                        if (adapterClass.name.contains("mine", true)) {
                            mineNamedAdapterClasses.add(adapterClass)
                        }
                        view.postDelayed({
                            runCatching {
                                // 先按内容扫描（通用、可覆盖 hookinfo 类名不一致的情况）；
                                // 扫不到时退回已解析的「我的」页适配器数据字段
                                // （等价于原先 hookAdapterAttach 的 setAdapter 兜底）。
                                val groups: MutableList<*>? = scanMenuGroups(adapter)
                                    ?: mineAdapterDataField
                                        ?.takeIf { mineAdapterClass?.isInstance(adapter) == true }
                                        ?.let { field ->
                                            runCatching {
                                                field.get(adapter) as? MutableList<*>
                                            }.getOrNull()
                                        }
                                if (groups != null) {
                                    knownMenuAdapterClasses.add(adapterClass)
                                    Log.d(
                                        "SettingHook: 通用注入 setAdapter adapter=" +
                                                adapterClass.name
                                    )
                                    injectSettingItem(groups)
                                    runCatchingOrNull {
                                        adapter.callMethodAs<Any?>("notifyDataSetChanged")
                                    }
                                }
                            }
                        }, SET_ADAPTER_INJECT_DELAY_MS)
                    }
                    setAdapterHooks++
                }.onFailure { Log.d("SettingHook: 通用 setAdapter hook 失败 $it") }
            }
        Log.d("SettingHook: 通用 setAdapter 钩子=$setAdapterHooks")

        val adapterBase = "androidx.recyclerview.widget.RecyclerView\$Adapter"
            .findClassOrNull(mClassLoader) ?: return
        var notifyHooks = 0
        NOTIFY_METHOD_NAMES.forEach { methodName ->
            adapterBase.methods.filter { it.name == methodName }.forEach { method ->
                runCatching {
                    method.hookBeforeMethod(adapterNotifyHooker)
                    notifyHooks++
                }.onFailure { Log.d("SettingHook: 通用 notify hook 失败 $it") }
            }
        }
        Log.d("SettingHook: 通用 notify 钩子=$notifyHooks")

        // 只对「我的」页适配器「自己声明/覆写」的 notify* 补钩：继承来的方法就是上面基类
        // hook 的同一 Member（原先这里会重复安装）；按 declaringClass 过滤后既去重，又不丢
        // 「覆写 notify 且不调用 super」的场景。
        mineAdapterClass?.let { mineClass ->
            var overrideHooks = 0
            NOTIFY_METHOD_NAMES.forEach { methodName ->
                mineClass.methods
                    .filter { it.name == methodName && it.declaringClass != adapterBase }
                    .forEach { method ->
                        runCatching {
                            method.hookBeforeMethod(adapterNotifyHooker)
                            overrideHooks++
                        }.onFailure { Log.d("SettingHook: notify 覆写补钩失败 ${method.name}: $it") }
                    }
            }
            if (overrideHooks > 0) {
                Log.d("SettingHook: 我的页适配器 notify 覆写补钩=$overrideHooks")
            }
        }
    }

    /** 按内容形态从适配器字段里找出「MenuGroup 列表」（元素有 itemList 且含 MenuGroup.Item）。 */
    private fun scanMenuGroups(adapter: Any): MutableList<Any>? {
        val menuGroupItemClass = instance.menuGroupItemClass ?: return null
        for (field in adapter.javaClass.declaredFields) {
            if (!List::class.java.isAssignableFrom(field.type)) continue
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val list = runCatchingOrNull { field.get(adapter) as? MutableList<Any> }
                ?: continue
            if (list.isEmpty()) continue
            val first = list.firstOrNull() ?: continue
            val itemList = first.getObjectFieldOrNullAs<MutableList<Any>>("itemList")
                ?: continue
            if (itemList.any { it != null && it.javaClass == menuGroupItemClass }) {
                return list
            }
        }
        return null
    }

    /**
     * 记录底部「我的」标签候选视图（只做诊断，不再改动任何视图）。
     *
     * 1.0.8 曾给候选 TextView 及其祖先设置 `isLongClickable` / `setOnLongClickListener`：
     * 若标签文字本身不在可点击容器上，该 TextView 变成 longClickable 后会消费 DOWN 并成为
     * 触摸目标，父容器的点击监听收不到事件，导致点「我的」文字不跳转（1.0.8 报告的
     * 「点好多次都不跳转」问题）。长按入口改由 [installMineTabTouchLongPress] 的触摸观察实现，
     * 不再修改 View 树。
     */
    private fun installMineTabLongPress(activity: Activity) {
        refreshMineTabHitRects(activity)
        val decor = activity.window?.decorView ?: return
        if (decor.width <= 0 || decor.height <= 0) return
        val candidates = findBottomMineTabCandidates(decor)
        if (candidates.isEmpty()) {
            if (!bottomTabEntryReported) {
                bottomTabEntryReported = true
                Log.d("SettingHook: 未找到底部「我的」标签候选")
            }
            return
        }
        if (bottomTabEntryReported) return
        bottomTabEntryReported = true
        val desc = candidates.joinToString(" | ") { c ->
            val label = when (c) {
                is android.widget.TextView -> c.text?.toString()
                else -> c.contentDescription?.toString()
            }.orEmpty()
            val loc = IntArray(2)
            c.getLocationOnScreen(loc)
            val parent = c.parent as? View
            "${c.javaClass.name}「$label」(${c.width}x${c.height}@${loc[0]},${loc[1]}) " +
                    "parent=${parent?.javaClass?.name}(clickable=${parent?.isClickable})"
        }
        val rectDesc = mineTabHitRects.joinToString(" | ") { r ->
            "${r.left},${r.top}-${r.right},${r.bottom}"
        }
        Log.d("SettingHook: 底部「我的」标签候选=${candidates.size}：$desc 长按区=$rectDesc")
    }

    /** 视图树底部区域（屏幕坐标 y > 屏高 85%）的起始 y。 */
    private fun decorBottomThreshold(decor: View): Float {
        val loc = IntArray(2)
        decor.getLocationOnScreen(loc)
        val h = decor.height.takeIf { it > 0 } ?: return Float.MAX_VALUE
        return loc[1] + h * 0.85f
    }

    /**
     * 重新扫描底部「我的」标签，并把可长按区域刷新到 [mineTabHitRects]。
     * 对每个候选视图向上找可点击的标签容器（HD 的 TabHost 项），取容器矩形外扩 8dp；
     * 这样平板上标签栏居中/靠左也能正确命中。
     */
    private fun refreshMineTabHitRects(activity: Activity) {
        val decor = activity.window?.decorView ?: return
        val w = decor.width
        val h = decor.height
        if (w <= 0 || h <= 0) return
        val candidates = findBottomMineTabCandidates(decor)
        val rects = ArrayList<Rect>()
        candidates.forEach { c ->
            val r = candidateHitRect(c, w, h)
            if (rects.none { it.contains(r) || r.contains(it) }) rects.add(r)
        }
        mineTabHitRects = rects
        mineTabHitScannedAt = SystemClock.uptimeMillis()
    }

    private fun candidateHitRect(view: View, screenW: Int, screenH: Int): Rect {
        var target: View = view
        var p: Any? = view.parent
        var depth = 0
        while (p is View && depth++ < 4) {
            if (p.isClickable && p.width > 0 && p.height > 0 &&
                p.width <= screenW * 0.45f && p.height <= screenH * 0.25f
            ) {
                target = p
                break
            }
            p = p.parent
        }
        val loc = IntArray(2)
        target.getLocationOnScreen(loc)
        val pad = (8 * target.resources.displayMetrics.density).toInt()
        return Rect(
            loc[0] - pad,
            loc[1] - pad,
            loc[0] + target.width + pad,
            loc[1] + target.height + pad
        )
    }

    /**
     * 在视图树里按文字/描述「我的」收集标签候选视图。
     *
     * 不再限制必须在屏幕底部：平板普通版的大屏布局标签栏可能在底部任意位置甚至侧边，
     * 所以按标签特征过滤——TextView 文本恰好是「我的」，或 contentDescription 含
     * 「我的」且含「标签」（Compose 底部标签的无障碍描述，如「我的,5之5,标签」）。
     */
    private fun findBottomMineTabCandidates(root: View, minScreenY: Float = Float.MIN_VALUE): List<View> {
        val result = ArrayList<View>()
        fun walk(view: View, depth: Int) {
            if (depth > 30 || !view.isShown) return
            val label = when (view) {
                is android.widget.TextView -> view.text?.toString()
                else -> view.contentDescription?.toString()
            }
            val isTabLabel = !label.isNullOrEmpty() && (
                    (view is android.widget.TextView && label.trim() == "我的") ||
                            (!(view is android.widget.TextView) && label.contains("我的") &&
                                    label.contains("标签"))
                    )
            if (isTabLabel) {
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                val w = root.width.coerceAtLeast(1)
                val h = root.height.coerceAtLeast(1)
                if (location[1] > minScreenY || minScreenY == Float.MIN_VALUE) {
                    // 过滤掉整屏/大块容器，只保留像标签项的视图
                    if (view.width in 1..(w * 0.5f).toInt() &&
                        view.height in 1..(h * 0.3f).toInt()
                    ) result.add(view)
                }
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i), depth + 1)
            }
        }
        walk(root, 0)
        return result
    }

    private fun hookAdapterFallback(adapterClass: Class<*>): java.lang.reflect.Field? {
        val menuGroupItemClass = instance.menuGroupItemClass ?: return null
        val dataField = adapterClass.declaredFields.firstOrNull {
            List::class.java.isAssignableFrom(it.type)
        } ?: return null
        dataField.isAccessible = true
        Log.d(
            "SettingHook: 我的页适配器=${adapterClass.name} " +
                    "数据字段=${dataField.name}:${dataField.type.simpleName}"
        )

        // notify* 的 hook 已统一到 installGenericAdapterInjection 的基类统一回调
        // （报告 D-03：原先这里与基类各挂一份，继承来的方法会被重复 hook），此处不再重复安装。

        // 兜底 2：部分版本会直接整体替换 data 列表（不走 notify），或者 notify 时数据仍为空
        // 导致上面的注入被跳过。这里再 hook 适配器上所有"单个 List 参数"的方法，数据一到就注入。
        var listHooks = 0
        adapterClass.declaredMethods.filter { m ->
            !java.lang.reflect.Modifier.isStatic(m.modifiers) &&
                m.parameterTypes.size == 1 &&
                List::class.java.isAssignableFrom(m.parameterTypes[0])
        }.forEach { method ->
            runCatching {
                method.hookAfterMethod { param ->
                    if (!adapterClass.isInstance(param.thisObject)) return@hookAfterMethod
                    @Suppress("UNCHECKED_CAST")
                    val list = param.args[0] as? MutableList<Any> ?: return@hookAfterMethod
                    injectSettingItem(list)
                }
                listHooks++
            }.onFailure { Log.d("SettingHook: 列表注入 hook 安装失败 ${method.name}: $it") }
        }
        Log.d("SettingHook: 注入点已安装 list=$listHooks")

        // 为注入的设置项绑定点击监听
        // 8.97.0+ 为双层 RecyclerView：外层分组适配器 → 内层条目适配器
        // 从外层 data 定位包含注入项的 MenuGroup，post 后遍历 View 树找到内层 RecyclerView
        fun bindSettingClick(holder: Any, position: Int, adapter: Any) {
            val data = dataField.get(adapter) as? List<*> ?: return
            val group = data.getOrNull(position) ?: return
            val itemList = group.getObjectFieldOrNullAs<List<*>>("itemList") ?: return
            itemList.find {
                it?.javaClass == menuGroupItemClass && it.getObjectField("uri") == SETTING_URI
            } ?: return
            val itemView = holder.getObjectFieldOrNullAs<View>("itemView") ?: return
            itemView.post {
                val rv = findFirstRecyclerView(itemView) ?: return@post
                val innerAdapter = rv.callMethodAs<Any?>("getAdapter") ?: return@post

                @Suppress("UNCHECKED_CAST")
                val innerData = innerAdapter.javaClass.declaredFields
                    .firstOrNull { List::class.java.isAssignableFrom(it.type) }
                    ?.also { it.isAccessible = true }
                    ?.get(innerAdapter) as? List<Any> ?: return@post
                val idx = innerData.indexOfFirst {
                    it.javaClass == menuGroupItemClass &&
                            it.getObjectField("uri") == SETTING_URI
                }
                if (idx < 0) return@post
                val lm = rv.callMethodAs<Any?>("getLayoutManager") ?: return@post
                val child = lm.callMethodAs<View?>("findViewByPosition", idx) ?: return@post
                child.setOnClickListener {
                    val ctx = it.context
                    if (ctx is Activity) SettingDialog.show(ctx)
                }
            }
        }

        // 2-param onBindViewHolder (首次 bind、全量刷新)
        adapterClass.methods.firstOrNull { m ->
            m.name == "onBindViewHolder" && m.parameterTypes.size == 2
        }?.hookAfterMethod { param ->
            bindSettingClick(param.args[0], param.args[1] as Int, param.thisObject)
        }
        return dataField
    }

    /**
     * 把「哔哩漫游设置」项注入到菜单数据里（去重，可重复调用）。
     *
     * notify* / setAdapter 去重后只剩一个回调，本函数仍可能被同一回调的多个分支调用，
     * 因此保持「可重复调用、内部去重」的语义不变。
     */
    private fun injectSettingItem(data: MutableList<*>) {
        val menuGroupItemClass = instance.menuGroupItemClass ?: return
        if (data.isEmpty()) {
            // 适配器加载过程中 notify 可能连续触发，原先每条都打日志（每条还会经
            // shouldSaveLog 读两次 sPrefs）；这里改为 1 秒节流，避免刷屏与无谓 IO。
            Log.dThrottled("settingInjectEmpty", "SettingHook: 适配器数据为空，跳过注入")
            return
        }

        // 去重：检查 data 中所有 MenuGroup 的 itemList 是否已含设置项
        for (group in data) {
            group?.getObjectFieldOrNullAs<MutableList<Any>>("itemList")?.forEach { item ->
                if (item.javaClass == menuGroupItemClass &&
                    (try {
                        item.getIntField("id") == SETTING_ID
                    } catch (_: Throwable) {
                        item.getLongField("id") == SETTING_ID.toLong()
                    })
                ) return
            }
        }

        val targetList = data.lastOrNull()
            ?.getObjectFieldOrNullAs<MutableList<Any>>("itemList")
            ?: run {
                Log.dThrottled(
                    "settingInjectNoItemList",
                    "SettingHook: 最后一组没有 itemList，跳过注入（data=${data.size}）"
                )
                return
            }

        // 同一个列表实例内去重（App 可能复用 group 对象反复 notify）
        val alreadyInTarget = targetList.any { item ->
            item?.javaClass == menuGroupItemClass &&
                (try {
                    item.getIntField("id") == SETTING_ID
                } catch (_: Throwable) {
                    item.getLongField("id") == SETTING_ID.toLong()
                })
        }
        if (alreadyInTarget) return

        val item = makeSettingItem() ?: run {
            Log.d("SettingHook: makeSettingItem 返回 null，跳过注入")
            return
        }
        targetList.add(if (targetList.isEmpty()) 0 else targetList.lastIndex, item)
        Log.d("SettingHook: 已注入设置项（组数=${data.size}，项数=${targetList.size}）")
    }

    /**
     * 递归遍历 View 树，查找第一个 RecyclerView 实例。
     */
    private fun findFirstRecyclerView(root: View): View? {
        if (rvClass?.isInstance(root) == true) return root
        if (root !is ViewGroup) return null
        for (i in 0 until root.childCount) {
            findFirstRecyclerView(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    private val rvClass: Class<*>? by lazy {
        "androidx.recyclerview.widget.RecyclerView".findClassOrNull(mClassLoader)
            ?: "android.support.v7.widget.RecyclerView".findClassOrNull(mClassLoader)
    }

    companion object {
        const val START_SETTING_KEY = "biliroaming_start_setting"
        const val SETTING_URI = "bilibili://biliroaming"
        const val SETTING_ID = 114514
        const val SETTING_ICON =
            "https://i0.hdslb.com/bfs/album/276769577d2a5db1d9f914364abad7c5253086f6.png"

        /** setAdapter 后延迟注入（保留原 1200ms：部分版本数据晚于 setAdapter 就绪）。 */
        private const val SET_ADAPTER_INJECT_DELAY_MS = 1200L

        /** 底部「我的」标签长按入口的延迟（原 1200ms）。 */
        private const val BOTTOM_TAB_ENTRY_DELAY_MS = 1200L

        /** RecyclerView.Adapter 需要挂载的 notify* 方法名（基类 + 覆写补钩共用）。 */
        private val NOTIFY_METHOD_NAMES = listOf(
            "notifyDataSetChanged", "notifyItemRangeChanged",
            "notifyItemRangeInserted", "notifyItemRangeRemoved", "notifyItemChanged"
        )

        fun makeSettingItem(): Any? {
            val item = instance.menuGroupItemClass?.new() ?: return null
            try {
                item.setIntField("id", SETTING_ID)
            } catch (_: Throwable) {
                item.setLongField("id", SETTING_ID.toLong())
            }
            item.setObjectField("title", "哔哩漫游设置")
                .setObjectField("icon", SETTING_ICON)
                .setObjectField("uri", SETTING_URI)
            item.setIntField("visible", 1)
            return item
        }
    }
}
