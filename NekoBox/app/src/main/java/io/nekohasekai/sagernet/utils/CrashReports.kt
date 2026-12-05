package io.nekohasekai.sagernet.utils

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.util.AtomicFile
import androidx.annotation.RequiresApi
import androidx.core.content.FileProvider
import io.nekohasekai.sagernet.BuildConfig
import io.nekohasekai.sagernet.R
import java.io.File
import java.io.IOException

class CrashReportFileProvider : FileProvider()

internal object CrashReports {
    private const val HISTORY = 12
    private const val CRASH_DIR = "crash-reports"
    private const val SHARE_DIR = "crash-share"
    private const val SHARE_MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000L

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

    @Synchronized
    fun shareIntent(context: Context, name: String): Intent? {
        if (CrashReportSelection.parse(name)?.kind != "java") return null
        val report = reportNamed(context, name)?.takeIf { isUiReport(context, it) } ?: return null
        return runCatching {
            val shareDir = File(context.cacheDir, SHARE_DIR)
            shareDir.mkdirs()
            val cutoff = System.currentTimeMillis() - SHARE_MAX_AGE_MS
            shareDir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
            val shared = report.copyTo(File(shareDir, name), overwrite = true)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.crash-files", shared)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/x-log"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(send, context.getString(R.string.abc_shareactionprovider_share_with))
        }.getOrNull()
    }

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

    private fun reportNamed(context: Context, name: String): File? = CrashReportSelection.parse(name)?.let {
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
            if (exit.processName == "${context.packageName}:crash_report" ||
                exit.processName == "${context.packageName}:phoenix") continue
            val kind = when (exit.reason) {
                ApplicationExitInfo.REASON_CRASH -> "java-system"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native"
                ApplicationExitInfo.REASON_ANR -> "anr"
                ApplicationExitInfo.REASON_LOW_MEMORY -> if (exit.processName == context.packageName) "low-memory" else continue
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
