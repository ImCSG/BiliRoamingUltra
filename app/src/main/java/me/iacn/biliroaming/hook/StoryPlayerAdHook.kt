package me.iacn.biliroaming.hook

import me.iacn.biliroaming.BiliBiliPackage.Companion.instance
import me.iacn.biliroaming.utils.Log
import me.iacn.biliroaming.utils.hookBeforeMethod
import me.iacn.biliroaming.utils.sPrefs
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

class StoryPlayerAdHook(classLoader: ClassLoader) : BaseHook(classLoader) {
    private val methodCache = ConcurrentHashMap<Class<*>, Array<Method?>>()

    private fun methodsOf(clazz: Class<*>): Array<Method?> =
        methodCache.getOrPut(clazz) {
            arrayOf(
                runCatching {
                    clazz.getDeclaredMethod("isAd").apply { isAccessible = true }
                }.getOrNull(),
                runCatching {
                    clazz.getDeclaredMethod("getCartIconInfo").apply { isAccessible = true }
                }.getOrNull(),
                runCatching {
                    clazz.getDeclaredMethod("getDramaPromptBar").apply { isAccessible = true }
                }.getOrNull(),
                runCatching {
                    clazz.getDeclaredMethod("getSeasonInfo").apply { isAccessible = true }
                }.getOrNull(),
            )
        }

    private fun entryTextOf(item: Any): String? {
        val getCartIconInfo = methodsOf(item.javaClass)[1] ?: return null
        val cartIconInfo = runCatching { getCartIconInfo.invoke(item) }.getOrNull() ?: return null
        return runCatching {
            cartIconInfo.javaClass.getDeclaredMethod("getEntryText")
                .apply { isAccessible = true }
                .invoke(cartIconInfo) as? String
        }.getOrNull()
    }

    private fun isDramaOf(item: Any): Boolean {
        val methods = methodsOf(item.javaClass)
        // 9.24 起「视频同款电视剧/追剧」不再只靠购物车 entryText，而是
        // dramaPromptBar（底部“追剧/点击观看更多精彩正片”条）、seasonInfo 等字段。
        // 不把普通合集(collection)算进来，否则会误杀 UP 主自己的合集视频。
        for (i in 2 until methods.size) {
            val getter = methods[i] ?: continue
            if (runCatching { getter.invoke(item) != null }.getOrDefault(false)) {
                return true
            }
        }
        return false
    }

    private fun isAdOf(item: Any): Boolean {
        val isAd = methodsOf(item.javaClass)[0] ?: return false
        return runCatching { isAd.invoke(item) as? Boolean }.getOrNull() == true
    }

    override fun startHook() {
        val addVideoMethod = instance.addVideo() ?: run {
            Log.d("StoryPlayerAdHook: addVideo method not found")
            return
        }

        Log.d("startHook: StoryPlayerAd")

        instance.storyPagerPlayerClass?.hookBeforeMethod(addVideoMethod, List::class.java) { params ->
            try {
                val storyDetailList = params.args[0] as? List<*> ?: return@hookBeforeMethod
                if (storyDetailList.isEmpty()) return@hookBeforeMethod

                // 在 hook 时实时读取，用户改完选项无需重启即可生效
                val purifyTags = sPrefs.getStringSet("purify_story_video_ad_tags", emptySet()) ?: emptySet()
                if (purifyTags.isEmpty()) return@hookBeforeMethod

                val filtered = ArrayList<Any?>(storyDetailList.size)
                var removed = 0
                for (item in storyDetailList) {
                    if (item == null) {
                        filtered.add(null)
                        continue
                    }
                    val isAd = isAdOf(item)
                    val cartInfoText = if (isAd) null else entryTextOf(item)

                    val isDrama = if (isAd) false else isDramaOf(item)
                    val shouldRemove = when {
                        "ad" in purifyTags && isAd -> true
                        "short" in purifyTags && cartInfoText == "短剧" -> true
                        "shopping" in purifyTags && cartInfoText == "购物" -> true
                        "tv" in purifyTags && (cartInfoText == "电视剧" || isDrama) -> true
                        "doc" in purifyTags && cartInfoText == "纪录片" -> true
                        "ent" in purifyTags && cartInfoText == "娱乐" -> true
                        "movie" in purifyTags && cartInfoText == "电影" -> true
                        "music" in purifyTags && cartInfoText == "音乐" -> true
                        "topic" in purifyTags && cartInfoText == "话题" -> true
                        else -> false
                    }
                    if (shouldRemove) {
                        removed++
                    } else {
                        filtered.add(item)
                    }
                }

                if (removed == 0) return@hookBeforeMethod

                // 用新列表替换参数，避免就地修改宿主传入的 list（9.24 中可能是
                // ArrayList.subList / 只读集合，就地 removeAll 会破坏调用方状态、
                // 抛 UnsupportedOperationException 或让后续索引越界，表现为闪退/卡死）。
                params.args[0] = filtered

                val blockedCount = sPrefs.getInt("purify_story_video_ad_blocked_count", 0)
                sPrefs.edit()
                    .putInt("purify_story_video_ad_blocked_count", blockedCount + removed)
                    .apply()
            } catch (e: Throwable) {
                Log.e("StoryPlayerAdHook failed: $e")
            }
        }
    }
}
