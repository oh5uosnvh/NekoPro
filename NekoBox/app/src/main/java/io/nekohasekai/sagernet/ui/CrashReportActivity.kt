package io.nekohasekai.sagernet.ui

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.graphics.Typeface
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.CrashHandoff
import io.nekohasekai.sagernet.utils.CrashReports
import io.nekohasekai.sagernet.utils.CreateLocalCrashReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Runs without starting MainActivity, initializing a proxy core, or binding the VPN. */
class CrashReportActivity : AppCompatActivity() {
    private var reportDialog: AlertDialog? = null
    private var loadReport: Job? = null
    private val reportName get() = intent.getStringExtra(CrashHandoff.EXTRA_REPORT_NAME)
    private val export = registerForActivityResult(CreateLocalCrashReport()) { uri ->
        if (uri == null) return@registerForActivityResult
        val name = reportName ?: return@registerForActivityResult
        val context = applicationContext
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) { CrashReports.exportTo(context, name, uri) }
            Toast.makeText(this@CrashReportActivity,
                if (saved) R.string.crash_report_exported else R.string.crash_report_export_failed,
                Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        if (reportDialog != null || loadReport?.isActive == true) return
        val name = reportName
        val context = applicationContext
        loadReport = lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val report = name?.let { CrashReports.uiReportNamed(context, it) }
                        ?: return@runCatching null
                    report to report.readText()
                }.getOrNull()
            }
            if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
            if (loaded == null) {
                Toast.makeText(this@CrashReportActivity, R.string.crash_report_missing, Toast.LENGTH_SHORT).show()
                finish()
            } else showReport(loaded.first, loaded.second)
        }
    }

    private fun showReport(report: File, text: String) {
        val padding = (16 * resources.displayMetrics.density).toInt()
        val content = TextView(this).apply {
            setPadding(padding, padding, padding, padding)
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
            this.text = text
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.crash_report_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(R.string.crash_report_export, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { finish() }
        dialog.show()
        reportDialog = dialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                export.launch(report.name)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.crash_report_export_failed, Toast.LENGTH_SHORT).show()
            }
        }
        // An intent/notification alone is not an acknowledgement. Only after showing the log.
        val context = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            if (runCatching { CrashReports.markShown(report) }.getOrDefault(false)) {
                CrashHandoff.clearNotification(context, report.name)
            }
        }
    }

    override fun onDestroy() {
        reportDialog?.setOnDismissListener(null)
        reportDialog?.dismiss()
        super.onDestroy()
    }
}
