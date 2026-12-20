package me.iacn.biliroaming.utils

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * 功能检测统计：记录每个 Hook 类（tag 即类的 simpleName）的安装与触发情况。
 * - attempted：尝试安装的 Hook 数（成功 + 失败）
 * - installed：安装成功的 Hook 数（>0 表示该方法签名在当前 B 站版本仍存在）
 * - failed：安装失败的 Hook 数（多为方法/类不存在 → 不适配）
 * - hits：运行时回调触发次数（>0 表示该功能确实跑起来过）
 */
object FeatureTracker {
    class Stats {
        val attempted = AtomicInteger(0)
        val installed = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val hits = AtomicInteger(0)
        private val errors = ConcurrentLinkedQueue<String>()

        fun addError(msg: String) {
            if (errors.size < 12) errors.add(msg)
        }

        fun errors(): List<String> = errors.toList()

        fun hit() {
            hits.incrementAndGet()
        }
    }

    private val statsMap = ConcurrentHashMap<String, Stats>()
    private val tagHolder = ThreadLocal<String?>()

    /** 换宿主版本/重新注入时清空统计。 */
    fun reset() {
        statsMap.clear()
        tagHolder.remove()
    }

    fun statsOf(tag: String): Stats = statsMap.computeIfAbsent(tag) { Stats() }

    fun statsOrNull(tag: String): Stats? = statsMap[tag]

    fun allStats(): Map<String, Stats> = HashMap(statsMap)

    fun currentTag(): String? = tagHolder.get()

    fun currentStats(): Stats? = tagHolder.get()?.let { statsMap[it] }

    /** 在该 Hook 类的统计上下文里执行 [block]（安装阶段使用）。 */
    fun <T> withTag(tag: String, block: () -> T): T {
        val prev = tagHolder.get()
        statsOf(tag)
        tagHolder.set(tag)
        try {
            return block()
        } finally {
            if (prev == null) tagHolder.remove() else tagHolder.set(prev)
        }
    }

    /** 当前线程处于某个 Hook 类上下文时记录一次安装成功。 */
    fun onInstalled(count: Int = 1) {
        val s = currentStats() ?: return
        s.attempted.addAndGet(count)
        s.installed.addAndGet(count)
    }

    /** 当前线程处于某个 Hook 类上下文时记录一次安装失败。 */
    fun onFailed(e: Throwable?) {
        val s = currentStats() ?: return
        s.attempted.incrementAndGet()
        s.failed.incrementAndGet()
        s.addError(describe(e))
    }

    /** 指定 Hook 类整体执行抛异常（startHook/lateInitHook 外层）。 */
    fun failed(tag: String, e: Throwable?) {
        val s = statsOf(tag)
        s.attempted.incrementAndGet()
        s.failed.incrementAndGet()
        s.addError(describe(e))
    }

    fun hit() {
        currentStats()?.hit()
    }

    fun hit(tag: String) {
        statsMap[tag]?.hits?.incrementAndGet()
    }

    private fun describe(e: Throwable?): String =
        e?.let { "${it.javaClass.simpleName}: ${it.message ?: ""}".trim().take(160) } ?: "unknown"
}
