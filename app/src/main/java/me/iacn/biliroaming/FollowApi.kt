package me.iacn.biliroaming

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

data class FollowUser(
    val mid: Long,
    val uname: String,
    val face: String,
    val sign: String,
    val mtime: Long,
    val attribute: Int,
    val tags: List<Long>,
    val special: Boolean,
)

data class FollowGroup(
    val tagid: Long,
    val name: String,
    val count: Int,
)

class FollowApiException(message: String, val code: Int = -1) : Exception(message)

/**
 * 哔哩哔哩关注管理相关的 Web API 封装（模块 App 内直接调用，使用 WebView 登录拿到的 Cookie）。
 */
object FollowApi {
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val REFERER = "https://www.bilibili.com/"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun execute(url: String, cookie: String, form: Map<String, String>? = null): JSONObject {
        val builder = Request.Builder()
            .url(url)
            .header("Cookie", cookie)
            .header("User-Agent", UA)
            .header("Referer", REFERER)
            .header("Origin", "https://www.bilibili.com")
        if (form != null) {
            val body = FormBody.Builder()
            form.forEach { (k, v) -> body.add(k, v) }
            builder.post(body.build())
        }
        FollowDebug.log("request ${if (form != null) "POST" else "GET"} $url")
        client.newCall(builder.build()).execute().use { resp ->
            val text = resp.body.string()
            FollowDebug.log("response HTTP ${resp.code} len=${text.length} body=${text.take(300).replace("\n", " ")}")
            if (text.isEmpty()) throw FollowApiException("服务器返回为空（HTTP ${resp.code}）")
            return try {
                JSONObject(text)
            } catch (e: Exception) {
                throw FollowApiException("返回数据解析失败（HTTP ${resp.code}）")
            }
        }
    }

    private fun checkCode(json: JSONObject, action: String) {
        val code = json.optInt("code", -1)
        if (code != 0) {
            val message = json.optString("message")
                .takeIf { it.isNotEmpty() && it != "0" }
                ?: "错误码 $code"
            throw FollowApiException("${action}失败：$message", code)
        }
    }

    private fun csrfOf(cookie: String): String =
        cookie.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("bili_jct=") }
            ?.substringAfter("bili_jct=")
            ?.takeIf { it.isNotEmpty() }
            ?: throw FollowApiException("登录信息不完整（缺少 bili_jct），请重新登录", -111)

    private fun form(cookie: String, vararg pairs: Pair<String, String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        pairs.forEach { (k, v) -> map[k] = v }
        map["csrf"] = csrfOf(cookie)
        return map
    }

    /** 获取当前登录账号信息，返回 mid 与昵称。 */
    fun nav(cookie: String): Pair<Long, String> {
        val json = execute("https://api.bilibili.com/x/web-interface/nav", cookie)
        val code = json.optInt("code", -1)
        if (code != 0) {
            if (code == -101) throw FollowApiException("登录已过期，请重新登录", code)
            throw FollowApiException("获取账号信息失败：${json.optString("message")}", code)
        }
        val data = json.optJSONObject("data")
        if (data == null || !data.optBoolean("isLogin", false)) {
            throw FollowApiException("登录已过期，请重新登录", -101)
        }
        return data.optLong("mid") to data.optString("uname")
    }

    /** 获取全部关注列表（分页拉取所有）。 */
    fun getFollowings(
        cookie: String,
        mid: Long,
        onProgress: (loaded: Int, total: Int) -> Unit = { _, _ -> },
    ): List<FollowUser> {
        val all = ArrayList<FollowUser>()
        var total = -1
        var pn = 1
        while (pn <= 400) {
            val url = "https://api.bilibili.com/x/relation/followings?vmid=$mid&ps=50&pn=$pn"
            val json = execute(url, cookie)
            checkCode(json, "获取关注列表")
            val data = json.optJSONObject("data") ?: break
            if (total < 0) total = data.optInt("total", 0)
            val list = data.optJSONArray("list") ?: JSONArray()
            if (list.length() == 0) break
            for (i in 0 until list.length()) {
                val o = list.optJSONObject(i) ?: continue
                val tagArr = o.optJSONArray("tag")
                val tags = ArrayList<Long>()
                if (tagArr != null) {
                    for (j in 0 until tagArr.length()) {
                        tagArr.opt(j)?.toString()?.toLongOrNull()?.let { tags.add(it) }
                    }
                }
                all.add(
                    FollowUser(
                        mid = o.optLong("mid"),
                        uname = o.optString("uname"),
                        face = o.optString("face"),
                        sign = o.optString("sign"),
                        mtime = o.optLong("mtime"),
                        attribute = o.optInt("attribute"),
                        tags = tags,
                        special = o.optInt("special", 0) == 1,
                    )
                )
            }
            onProgress(all.size, total)
            if (total > 0 && all.size >= total) break
            pn++
            Thread.sleep(120)
        }
        return all
    }

    fun getGroups(cookie: String): List<FollowGroup> {
        val json = execute("https://api.bilibili.com/x/relation/tags", cookie)
        checkCode(json, "获取分组")
        val arr = json.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<FollowGroup>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(FollowGroup(o.optLong("tagid"), o.optString("name"), o.optInt("count")))
        }
        return out
    }

    fun createGroup(cookie: String, name: String): Long {
        val json = execute(
            "https://api.bilibili.com/x/relation/tag/create",
            cookie,
            form(cookie, "tag" to name)
        )
        checkCode(json, "创建分组")
        return json.optJSONObject("data")?.optLong("tagid") ?: 0L
    }

    fun renameGroup(cookie: String, tagid: Long, name: String) {
        val json = execute(
            "https://api.bilibili.com/x/relation/tag/update",
            cookie,
            form(cookie, "tagid" to tagid.toString(), "name" to name)
        )
        checkCode(json, "重命名分组")
    }

    fun deleteGroup(cookie: String, tagid: Long) {
        val json = execute(
            "https://api.bilibili.com/x/relation/tag/del",
            cookie,
            form(cookie, "tagid" to tagid.toString())
        )
        checkCode(json, "删除分组")
    }

    /** 把用户加入分组（保留其已有的其他分组）。 */
    fun copyUsersToGroup(cookie: String, fids: List<Long>, tagids: List<Long>) {
        val json = execute(
            "https://api.bilibili.com/x/relation/tags/copyUsers",
            cookie,
            form(
                cookie,
                "fids" to fids.joinToString(","),
                "tagids" to tagids.joinToString(",")
            )
        )
        checkCode(json, "加入分组")
    }

    /** 把用户从分组移动到目标分组（afterTagids=0 表示默认分组）。 */
    fun moveUsers(cookie: String, fids: List<Long>, beforeTagid: Long, afterTagid: Long) {
        val json = execute(
            "https://api.bilibili.com/x/relation/tags/moveUsers",
            cookie,
            form(
                cookie,
                "beforeTagids" to beforeTagid.toString(),
                "afterTagids" to afterTagid.toString(),
                "fids" to fids.joinToString(",")
            )
        )
        checkCode(json, "移出分组")
    }

    /** 取关单个用户（act=2）。 */
    fun unfollow(cookie: String, fid: Long) {
        val json = execute(
            "https://api.bilibili.com/x/relation/modify",
            cookie,
            form(
                cookie,
                "fid" to fid.toString(),
                "act" to "2",
                "re_src" to "11"
            )
        )
        checkCode(json, "取关")
    }
}
