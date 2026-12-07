package app.mobilemoe.chat

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Saves the stack trace of an uncaught exception so the next launch can show it
 * (menu → 查看运行日志). Helps when there is no adb / logcat at hand.
 */
object CrashLog {
    private const val FILE_NAME = "last-crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val sw = StringWriter()
                error.printStackTrace(PrintWriter(sw))
                val text = "时间：" + java.util.Date() + "\n线程：" + thread.name + "\n\n" + sw.toString().take(8000)
                File(app.filesDir, FILE_NAME).writeText(text)
            } catch (e: Throwable) {
                // nothing more we can do while crashing
            }
            if (previous != null) previous.uncaughtException(thread, error)
        }
    }

    /** The crash saved by the previous run (and removes it), or null. */
    fun take(context: Context): String? {
        val f = File(context.filesDir, FILE_NAME)
        if (!f.exists()) return null
        val text = try {
            f.readText()
        } catch (e: Throwable) {
            null
        }
        f.delete()
        return text
    }
}
