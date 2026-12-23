package me.iacn.biliroaming.hook.kotlinx

import me.iacn.biliroaming.hook.JsonHook
import me.iacn.biliroaming.utils.getObjectFieldOrNull
import me.iacn.biliroaming.utils.runCatchingOrNull
import me.iacn.biliroaming.utils.sPrefs

/**
 * 9.24 新首页框架（khomedata）使用 kotlinx.serialization + Ktor 解析
 * `tv.danmaku.bili.khomeapi.frame.HomeTabResponse`，不再走 fastjson 的
 * `MainResourceManager$TabResponse`。这里对反序列化结果做同样的净化，
 * 覆盖网络与本地缓存（home_tab_v2_new.data）两条路径。
 *
 * 模型字段（R8 混淆名，9.24）：
 * - HomeTabResponse.d = HomeTabData
 * - HomeTabData: a = top（右上角入口，含游戏中心）, b = tab（顶部标签）,
 *   c = bottom（底部导航）, d = top_more, e = top_left
 * - HomeTabItemData: a = id, b = name, c = uri, h = tab_id（旧 Tab 的 tabId）
 */
class KotlinxHomeTabProcessor : KotlinxProcessor {
    override val targetSerialName =
        "tv.danmaku.bili.khomeapi.frame.HomeTabResponse"

    override fun shouldEnable(): Boolean {
        val hidden = sPrefs.getBoolean("hidden", false)
        val customizeTab = sPrefs.getStringSet("customize_home_tab", emptySet()).orEmpty()
        val hides = sPrefs.getStringSet("hided_bottom_items", emptySet()).orEmpty()
        return customizeTab.isNotEmpty() || hides.isNotEmpty() ||
            sPrefs.getBoolean("drawer", false) ||
            (hidden && sPrefs.getBoolean("purify_game", false))
    }

    override fun process(result: Any) {
        try {
            val data = result.getObjectFieldOrNull("d")
                ?: result.getObjectFieldOrNull("data")
                ?: return
            val top = data.getObjectFieldOrNull("a") as? MutableList<*>
            val tab = data.getObjectFieldOrNull("b") as? MutableList<*>
            val bottom = data.getObjectFieldOrNull("c") as? MutableList<*>

            val hidden = sPrefs.getBoolean("hidden", false)

            // 底部导航：记录并隐藏用户选中的项，与旧的 TabResponse 分支保持一致
            if (bottom != null) {
                JsonHook.bottomItems.clear()
                val hides = sPrefs.getStringSet("hided_bottom_items", mutableSetOf())!!
                @Suppress("UNCHECKED_CAST")
                (bottom as MutableList<Any?>).removeAll { item ->
                    val uri = item.str("c", "uri")
                    // 旧 Tab 的 tabId 对应新模型的 tab_id（h），同时兼容旧版本
                    // 可能存过 id（a）的情况，任一命中都视为隐藏。
                    val id = item.str("h", "tab_id")
                    val altId = item.str("a", "id")
                    val hiddenById = (id != null && id in hides) ||
                        (altId != null && altId in hides)
                    val showing = !hiddenById
                    JsonHook.bottomItems.add(
                        JsonHook.BottomItem(
                            item.str("b", "name"), uri, id ?: altId, showing
                        )
                    )
                    hiddenById
                }

                if (sPrefs.getBoolean("drawer", false) && !hidden) {
                    @Suppress("UNCHECKED_CAST")
                    (bottom as MutableList<Any?>).removeAll {
                        it.str("c", "uri")?.startsWith("bilibili://user_center/mine") ?: false
                    }
                }
            }

            // 顶部标签净化
            val purifyTabSet = sPrefs.getStringSet("customize_home_tab", emptySet()).orEmpty()
            if (tab != null && purifyTabSet.isNotEmpty()) {
                @Suppress("UNCHECKED_CAST")
                (tab as MutableList<Any?>).removeAll { item ->
                    when (item.str("c", "uri")) {
                        "bilibili://live/home" -> purifyTabSet.contains("live")
                        "bilibili://pegasus/promo" -> purifyTabSet.contains("promo")
                        "bilibili://pegasus/hottopic" -> purifyTabSet.contains("hottopic")
                        "bilibili://pgc/bangumi_v2",
                        "bilibili://pgc/home",
                        "bilibili://following/home_activity_tab/6544"
                        -> purifyTabSet.contains("bangumi")
                        "bilibili://pgc/cinema_v2",
                        "bilibili://pgc/home?home_flow_type=2",
                        "bilibili://following/home_activity_tab/168644"
                        -> purifyTabSet.contains("movie")
                        "bilibili://following/home_activity_tab/95636",
                        "bilibili://following/home_activity_tab/163541"
                        -> purifyTabSet.contains("korea")
                        else -> purifyTabSet.contains("other_tabs")
                    }
                }
            }

            // 游戏中心入口（右上角 top 列表）
            if (top != null && hidden && sPrefs.getBoolean("purify_game", false)) {
                @Suppress("UNCHECKED_CAST")
                (top as MutableList<Any?>).removeAll {
                    it.str("c", "uri")?.startsWith("bilibili://game_center/home") ?: false
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun Any?.str(vararg names: String): String? {
        if (this == null) return null
        return names.firstNotNullOfOrNull { name ->
            runCatchingOrNull { getObjectFieldOrNull(name) as? String }
        }
    }
}
