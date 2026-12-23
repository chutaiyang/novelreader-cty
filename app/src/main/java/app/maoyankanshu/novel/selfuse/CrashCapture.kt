package app.maoyankanshu.novel.selfuse

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Last-crash capture for the personal build: the uncaught exception stack is
 * written to filesDir/last_crash.txt and shown on the next main launch, so a
 * device-side crash can be diagnosed from a screenshot without adb.
 */
object CrashCapture {
    private const val FILE = "last_crash.txt"

    fun install(context: Context) {
        val app = context.applicationContext
        val default = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                File(app.filesDir, FILE).writeText("thread=${thread.name}\n$sw")
            }
            default?.uncaughtException(thread, throwable)
        }
    }

    fun read(context: Context): String? {
        val file = File(context.filesDir, FILE)
        if (!file.isFile) return null
        return runCatching { file.readText() }.getOrNull()
    }

    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE).delete() }
    }
}