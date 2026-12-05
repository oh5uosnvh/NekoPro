package io.nekohasekai.sagernet.utils

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.CrashReportActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object CrashHandoff {
    const val PROCESS_SUFFIX = ":crash_report"
    const val EXTRA_REPORT_NAME = "io.nekohasekai.sagernet.CRASH_REPORT_NAME"
    private const val CHANNEL = "ui-crash-report"
    private const val NOTIFICATION_ID = 1

    // Updated only by the UI thread, read by any crashing thread. This is a hint, not a BAL bypass.
    @Volatile private var resumedActivities = 0

    fun trackUi(application: Application) {
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) { resumedActivities++ }
            override fun onActivityPaused(activity: Activity) { resumedActivities = (resumedActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    fun offerFromCrash(context: Context, reportName: String) {
        // Some Android versions silently deny background starts. The notification remains usable
        // if that happens; a denied notification is also harmless because the report is on disk.
        runCatching { notify(context, reportName) }
        if (resumedActivities > 0) runCatching { context.startActivity(viewerIntent(context, reportName)) }
    }

    fun recoverOnLaunch(activity: ComponentActivity) = activity.lifecycleScope.launch {
        val report = withContext(Dispatchers.IO) {
            runCatching { CrashReports.collectSystemCrashes(activity.applicationContext) }
            runCatching { CrashReports.pendingUi(activity.applicationContext) }.getOrNull()
        } ?: return@launch
        if (activity.isFinishing || activity.isDestroyed ||
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
        runCatching { activity.startActivity(viewerIntent(activity, report.name)) }
    }

    fun clearNotification(context: Context, reportName: String) {
        runCatching { manager(context).cancel(reportName, NOTIFICATION_ID) }
    }

    private fun viewerIntent(context: Context, reportName: String) = Intent(context, CrashReportActivity::class.java)
        // This clears only the dedicated report task, never the app UI or the VPN service.
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        .setData(Uri.fromParts("nekopro-crash", reportName, null))
        .putExtra(EXTRA_REPORT_NAME, reportName)

    private fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @SuppressLint("MissingPermission") // The runtime permission is checked below, without prompting from a crash.
    private fun notify(context: Context, reportName: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = manager(context)
        if (Build.VERSION.SDK_INT >= 24 && !manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL,
                context.getString(R.string.crash_report_title), NotificationManager.IMPORTANCE_HIGH))
        }
        val open = PendingIntent.getActivity(context, 0, viewerIntent(context, reportName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_baseline_bug_report_24)
            .setContentTitle(context.getText(R.string.crash_report_title))
            .setContentText(context.getText(R.string.crash_report_notification))
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        manager.notify(reportName, NOTIFICATION_ID, notification)
    }
}
