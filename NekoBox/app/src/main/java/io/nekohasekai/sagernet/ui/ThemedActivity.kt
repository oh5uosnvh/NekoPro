package io.nekohasekai.sagernet.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.widget.useCardSurface

abstract class ThemedActivity : AppCompatActivity,
    androidx.preference.PreferenceFragmentCompat.OnPreferenceDisplayDialogCallback {
    constructor() : super()
    constructor(contentLayoutId: Int) : super(contentLayoutId)

    var themeResId = 0
    var uiMode = 0
    open val isDialog = false

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!isDialog) {
            Theme.apply(this)
        } else {
            Theme.applyDialog(this)
        }
        Theme.applyNightTheme()

        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 34) {
            val motion = PageWindowMotion(this, pageTransitionDurationMs())
            // Register on the destination for opening, including Activity Result launches.
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, motion.enter, motion.exit)
        }
        io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.created(this, savedInstanceState)

        uiMode = resources.configuration.uiMode
        if (!isDialog) {
            // The app canvas already supplies contrast. A second system scrim can look like a separate bar.
            if (Build.VERSION.SDK_INT >= 29) {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
            // WHY: Surge surfaces use a crisp light bar in Day mode and dark slate in Night mode,
            // so system status/nav icons must follow the active Day/Night contrast automatically.
            val isLightMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = isLightMode
                isAppearanceLightNavigationBars = isLightMode
            }
        }

        if (Build.VERSION.SDK_INT >= 35) {
            ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content)) { _, insets ->
                val top = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
                findViewById<AppBarLayout>(R.id.appbar)?.apply {
                    updatePadding(top = top)
                }
                val minHeaderTop = (44f * resources.displayMetrics.density).toInt()
                val extraHeaderTop = (16f * resources.displayMetrics.density).toInt()
                val headerTop = maxOf(minHeaderTop, top + extraHeaderTop)
                findViewById<com.google.android.material.navigation.NavigationView>(R.id.nav_view)
                    ?.getHeaderView(0)
                    ?.updatePadding(top = headerTop)
                findViewById<com.google.android.material.navigation.NavigationView>(R.id.nav_view_black)
                    ?.getHeaderView(0)
                    ?.updatePadding(top = headerTop)
                insets
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Refresh before a system Back gesture; finish() also handles preferences changed in this page.
        if (Build.VERSION.SDK_INT >= 34) updateCloseTransition()
    }

    @androidx.annotation.RequiresApi(34)
    private fun updateCloseTransition() {
        val motion = PageWindowMotion(this, pageTransitionDurationMs())
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, motion.enter, motion.exit)
    }

    @Suppress("DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        // Every in-app editor uses an explicit component, including Fragment/ActivityResult callers.
        // Leave document pickers, permission UIs, and other apps to the system.
        if (Build.VERSION.SDK_INT < 34 && options == null && intent.component?.packageName == packageName &&
            intent.flags and (Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_NEW_TASK) == 0
        ) {
            val motion = PageWindowMotion(this, pageTransitionDurationMs())
            overridePendingTransition(motion.enter, motion.exit)
        }
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        if (Build.VERSION.SDK_INT >= 34 && !isFinishing) updateCloseTransition()
        super.finish()
        if (Build.VERSION.SDK_INT < 34) {
            val motion = PageWindowMotion(this, pageTransitionDurationMs())
            overridePendingTransition(motion.enter, motion.exit)
        }
    }

    override fun setTheme(resId: Int) {
        super.setTheme(resId)

        themeResId = resId
    }

    override fun onPreferenceDisplayDialog(
        caller: androidx.preference.PreferenceFragmentCompat,
        pref: androidx.preference.Preference,
    ): Boolean {
        if (pref !is androidx.preference.EditTextPreference) {
            return io.nekohasekai.sagernet.widget.showChoicePreferenceDialog(caller, pref)
        }
        val manager = caller.parentFragmentManager
        val tag = io.nekohasekai.sagernet.widget.CopyableEditTextPreferenceDialog.DIALOG_TAG
        if (!manager.isStateSaved && manager.findFragmentByTag(tag) == null) {
            io.nekohasekai.sagernet.widget.CopyableEditTextPreferenceDialog
                .newInstance(pref.key, caller).show(manager, tag)
        }
        return true
    }

    /** Snapshot old pixels only for an explicit theme change, then draw the new theme normally. */
    fun changeNightMode(mode: Int) {
        val target = when (mode) {
            1 -> Configuration.UI_MODE_NIGHT_YES
            2 -> Configuration.UI_MODE_NIGHT_NO
            0 -> applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            else -> if ((getSystemService(POWER_SERVICE) as android.os.PowerManager).isPowerSaveMode)
                Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        val snapshot = io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.begin(this, target)
        try {
            io.nekohasekai.sagernet.database.DataStore.nightTheme = mode
            Theme.currentNightMode = mode
            Theme.applyNightTheme()
            io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.applied(this, snapshot)
        } catch (failure: Throwable) {
            snapshot?.finish()
            throw failure
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.save(this, outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.destroyed(this)
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        io.nekohasekai.sagernet.ui.theme.NightThemeSnapshot.beforeRecreate(this, newConfig)
        super.onConfigurationChanged(newConfig)

        if (newConfig.uiMode != uiMode) {
            uiMode = newConfig.uiMode
            ActivityCompat.recreate(this)
        }
    }

    fun snackbar(@StringRes resId: Int): Snackbar = snackbar("").setText(resId)
    fun snackbar(text: CharSequence): Snackbar = snackbarInternal(text).useCardSurface().apply {
        view.findViewById<TextView>(com.google.android.material.R.id.snackbar_text).apply {
            maxLines = 10
        }
    }

    internal open fun snackbarInternal(text: CharSequence): Snackbar = throw NotImplementedError()

}
