package me.iacn.biliroaming

import android.util.Log
import java.io.File

/**
 * 未捕获异常落盘，便于排查崩溃（宿主进程与模块 App 都可用）。
 * 写入 external media 目录，普通文件管理器和 proot 都能直接读取。
 */
object CrashLogger {
    @Volatile
    private var installed = false

    fun install(path: String, tag: String) {
        if (installed) return
        installed = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val f = File(path)
                f.parentFile?.mkdirs()
                f.appendText(
                    "${System.currentTimeMillis()} [$tag] thread=${t.name}\n" +
                        Log.getStackTraceString(e) + "\n"
                )
            }
            prev?.uncaughtException(t, e)
        }
    }
}
