package io.nekohasekai.sagernet.utils

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import io.nekohasekai.sagernet.BuildConfig
import java.io.File
import java.io.IOException

internal object CrashReports {
    private const val HISTORY = 12
    private const val CRASH_DIR = "crash-reports"

    fun recordJavaCrash(context: Context, process: String, thread: Thread, error: Throwable): String {
        val now = System.currentTimeMillis()
        val report = header(now, process) + "kind=java\nthreadId=${thread.id}\n" + CrashTrace.format(error)
        val name = "crash-$now-${Process.myPid()}-java.log"
        write(context, name, report)
        return name
    }

    @Synchronized
    fun collectSystemCrashes(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { collectExitHistory(context) }
        val ordered = reports(context)
        val newestUi = ordered.firstOrNull { isUiReport(context, it) }
        CrashReportSelection.excess(ordered, HISTORY, newestUi).forEach {
            AtomicFile(it).delete()
            shownMarker(it).delete()
        }
    }

    fun latest(context: Context): File? = reports(context).firstOrNull()

    fun pendingUi(context: Context): File? = CrashReportSelection.pending(reports(context),
        { isUiReport(context, it) }, { shownMarker(it).isFile })

    fun markShown(report: File): Boolean = report.isFile &&
        shownMarker(report).let { it.createNewFile() || it.isFile }

    fun exportTo(context: Context, name: String, destination: Uri): Boolean {
        return try {
            val report = reportNamed(context, name) ?: return false
            report.inputStream().use { input ->
                val output = context.contentResolver.openOutputStream(destination) ?: return false
                output.use { input.copyTo(it) }
            }
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun uiReportNamed(context: Context, name: String): File? =
        reportNamed(context, name)?.takeIf { isUiReport(context, it) }

    fun reportNamed(context: Context, name: String): File? = CrashReportSelection.parse(name)?.let {
        File(directory(context), it.name).takeIf(File::isFile)
    }

    private fun shownMarker(report: File) = File(report.parentFile, "${report.name}.shown")

    private fun isUiReport(context: Context, report: File) = try {
        // Older reports use the same four-line header. Do not consult settings or exception text.
        report.bufferedReader().use {
            repeat(3) { _ -> it.readLine() }
            it.readLine() == "process=${context.packageName}"
        }
    } catch (_: IOException) {
        false
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun collectExitHistory(context: Context) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val prefs = context.getSharedPreferences(CRASH_DIR, Context.MODE_PRIVATE)
        val seen = prefs.getLong("last_exit_timestamp", 0L)
        val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, HISTORY)
        val existing = reports(context).mapNotNull { CrashReportSelection.parse(it.name) }
        for (exit in exits.sortedBy { it.timestamp }) {
            if (exit.timestamp <= seen) continue
            if (exit.processName == "${context.packageName}${CrashHandoff.PROCESS_SUFFIX}") continue
            val kind = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH -> "java-system"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native"
                ApplicationExitInfo.REASON_ANR -> "anr"
                else -> continue
            }
            // The synchronous handler has the useful Java stack. Keep it ahead of an OS summary.
            if (kind == "java-system" && existing.any { file ->
                    CrashReportSelection.matchesJavaExit(file, exit.pid, exit.timestamp)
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

    private fun directory(context: Context) = File(context.noBackupFilesDir, CRASH_DIR)

    private fun reports(context: Context): List<File> = directory(context).listFiles().orEmpty()
        .mapNotNull { file ->
            CrashReportSelection.parse(file.name)?.takeIf { file.isFile }?.let { it to file }
        }.sortedWith(compareByDescending<Pair<CrashReportSelection.Id, File>> { it.first.timestamp }
            .thenByDescending { it.first.name }).map { it.second }

    private fun header(timestamp: Long, process: String) =
        "NekoPro ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n" +
            "timeEpochMs=$timestamp\nsdk=${Build.VERSION.SDK_INT}\nprocess=$process\n"

    private fun write(context: Context, name: String, text: String) {
        val directory = directory(context)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Crash report directory unavailable")
        }
        val target = File(directory, name)
        val file = AtomicFile(target)
        val output = file.startWrite()
        try {
            output.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
        // AtomicFile.finishWrite can log a rename failure without throwing it.
        if (!target.isFile) throw IOException("Crash report was not finalized")
    }
}
