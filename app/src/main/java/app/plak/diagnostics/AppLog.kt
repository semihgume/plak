package app.plak.diagnostics

import android.content.Context
import android.util.Log
import app.plak.innertube.EventSink
import app.plak.innertube.LogLevel
import java.io.File

/**
 * The app's event log: one per process, usable from anywhere (UI, [app.plak.playback.PlaybackService],
 * data sources, `innertube` through [EventSink]). Entries stay on the device: memory, a small
 * file in app-private storage, and logcat.
 *
 * Usable before [init]; until then entries are kept in memory only.
 */
object AppLog : EventSink {
    val events = EventLog(mirror = ::toLogcat)

    /** Starts persisting, loads the previous process's entries and records uncaught exceptions. */
    fun init(context: Context) {
        events.attach(LogFileStore(File(context.filesDir, "diagnostics/events.log")))
        installCrashHandler()
        i("app", "process started")
    }

    override fun log(level: LogLevel, tag: String, message: String) = events.log(level, tag, message)

    fun d(tag: String, message: String) = events.d(tag, message)
    fun i(tag: String, message: String) = events.i(tag, message)
    fun w(tag: String, message: String) = events.w(tag, message)
    fun e(tag: String, message: String, error: Throwable? = null) = events.e(tag, message, error)

    private var crashHandlerInstalled = false

    /**
     * Writes the stack trace of an uncaught exception to the log (and so to disk), then hands
     * it to the previous handler, which normally ends the process. Nothing is sent anywhere.
     */
    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                events.log(LogLevel.ERROR, "crash", "uncaught in thread ${thread.name}: ${error.stackTraceToString()}")
            } catch (_: Throwable) {
                // Logging must never hide the original crash.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun toLogcat(entry: LogEntry) {
        val priority = when (entry.level) {
            LogLevel.DEBUG -> Log.DEBUG
            LogLevel.INFO -> Log.INFO
            LogLevel.WARN -> Log.WARN
            LogLevel.ERROR -> Log.ERROR
        }
        Log.println(priority, "Plak/${entry.tag}", entry.message)
    }
}
