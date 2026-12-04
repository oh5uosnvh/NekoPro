package io.nekohasekai.sagernet.utils

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.BuildConfig
import java.io.File

internal object CrashReports {
    private const val HISTORY = 12
    private const val CRASH_DIR = "crash-reports"

    fun recordJavaCrash(context: Context, process: String, thread: Thread, error: Throwable) {
        val now = System.currentTimeMillis()
        val report = header(now, process) + "kind=java\nthreadId=${thread.id}\n" + CrashTrace.format(error)
        write(context, "crash-$now-${Process.myPid()}-java.log", report)
        prune(context)
    }

    @Synchronized
    fun collectSystemCrashes(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { collectExitHistory(context) }
        prune(context)
    }

    private fun prune(context: Context) {
        reports(context).drop(HISTORY).forEach { AtomicFile(it).delete() }
    }

    fun latest(context: Context): File? = reports(context).firstOrNull()

    fun reportNamed(context: Context, name: String): File? = reports(context).firstOrNull { it.name == name }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun collectExitHistory(context: Context) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val prefs = context.getSharedPreferences(CRASH_DIR, Context.MODE_PRIVATE)
        val seen = prefs.getLong("last_exit_timestamp", 0L)
        val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, HISTORY)
        val existing = reports(context)
        for (exit in exits.sortedBy { it.timestamp }) {
            if (exit.timestamp <= seen) continue
            val kind = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH -> "java-system"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native"
                ApplicationExitInfo.REASON_ANR -> "anr"
                else -> continue
            }
            // The synchronous handler has the useful Java stack. Keep it ahead of an OS summary.
            if (kind == "java-system" && existing.any { file ->
                    hasJavaReportFor(file.name, exit.pid, exit.timestamp)
                }) continue
            val name = "crash-${exit.timestamp}-${exit.pid}-$kind.log"
            val text = header(exit.timestamp, exit.processName) +
                "kind=$kind\nstatus=${exit.status}\nimportance=${exit.importance}\n" +
                "pssKiB=${exit.pss}\nrssKiB=${exit.rss}\n"
            write(context, name, text)
        }
        val newest = exits.maxOfOrNull { it.timestamp } ?: return
        if (newest > seen) prefs.edit().putLong("last_exit_timestamp", newest).apply()
    }

    private fun hasJavaReportFor(name: String, pid: Int, exitTime: Long): Boolean {
        if (!name.endsWith("-$pid-java.log")) return false
        val savedAt = name.removePrefix("crash-").substringBefore('-').toLongOrNull() ?: return false
        return exitTime - savedAt in -2_000L..60_000L
    }

    private fun reports(context: Context): List<File> = File(context.noBackupFilesDir, CRASH_DIR)
        .listFiles { file -> file.isFile && file.name.startsWith("crash-") && file.name.endsWith(".log") }
        .orEmpty().sortedByDescending { it.name.removePrefix("crash-").substringBefore('-').toLongOrNull() ?: 0L }

    private fun header(timestamp: Long, process: String) =
        "NekoPro ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
            "timeEpochMs=$timestamp\nsdk=${Build.VERSION.SDK_INT}\nprocess=$process\n"

    private fun write(context: Context, name: String, text: String) {
        val directory = File(context.noBackupFilesDir, CRASH_DIR)
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) return
        val file = AtomicFile(File(directory, name))
        val output = file.startWrite()
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }
}
