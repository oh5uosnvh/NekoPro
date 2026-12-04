package io.nekohasekai.sagernet.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.utils.Theme
import io.nekohasekai.sagernet.widget.VpnControlBar
import moe.matsuri.nb4a.ui.ColorPickerPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemePickerInstrumentedTest {
    @Test fun spectrumPreviewsWithoutSavingAndConfirmedColorSurvivesRecreation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            // Keep the debug host resumed when MainActivity starts on a fresh emulator.
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName, POST_NOTIFICATIONS,
            )
        }
        val oldSelection = DataStore.appTheme
        try {
            DataStore.appTheme = Theme.PINK_SSR
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    val settings = SettingsPreferenceFragment()
                    activity.supportFragmentManager.beginTransaction()
                        .replace(R.id.fragment_holder, settings).commitNow()
                    val preference = checkNotNull(settings.findPreference<ColorPickerPreference>(Key.APP_THEME))
                    // Inspect dialogs directly without touching the live VPN or waiting for animations.
                    preference.onThemeSaved = null
                    preference.performClick()
                    val palette = dialogOf(preference)
                    val scroll = palette.findViewById<ScrollView>(R.id.theme_palette_scroll)!!
                    val child = scroll.getChildAt(0)
                    assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, child.layoutParams.height)
                    palette.findViewById<View>(R.id.theme_color_add)!!.performClick()
                    val dialog = dialogOf(preference)
                    val spectrum = dialog.findViewById<View>(R.id.theme_color_spectrum)!!
                    val hex = dialog.findViewById<EditText>(R.id.theme_color_hex)!!
                    spectrum.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(240, View.MeasureSpec.EXACTLY))
                    spectrum.layout(0, 0, 320, 240)
                    tap(spectrum, 0f, 0f)
                    assertEquals("#FFFFFF", hex.text.toString())
                    assertEquals(Theme.PINK_SSR, DataStore.appTheme)
                    val preview = dialog.findViewById<View>(R.id.theme_color_preview)!!
                    // Detach after the spectrum updates this exact view, stopping its blink animation.
                    (preview.parent as ViewGroup).removeView(preview)
                    assertToggleColors(preview, 64, Color.WHITE, Color.BLACK, "spectrum preview")
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                    assertEquals(Theme.PINK_SSR, DataStore.appTheme)
                    preference.performClick()
                    dialogOf(preference).findViewById<View>(R.id.theme_color_add)!!.performClick()
                    val save = dialogOf(preference)
                    save.findViewById<EditText>(R.id.theme_color_hex)!!.setText("#121234")
                    save.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                    assertEquals(0xff121234.toInt(), DataStore.appTheme)
                }
                scenario.recreate()
                scenario.onActivity { activity ->
                    assertEquals(0xff121234.toInt(), DataStore.appTheme)
                    for (mode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
                        val config = Configuration(activity.resources.configuration).apply {
                            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
                        }
                        val themed = ContextThemeWrapper(activity.createConfigurationContext(config), R.style.Theme_SagerNet)
                        Theme.apply(themed)
                        val state = if (mode == Configuration.UI_MODE_NIGHT_YES) "night" else "day"
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            assertEquals("$state colorPrimary", 0xff121234.toInt(),
                                MaterialColors.getColor(themed, R.attr.colorPrimary, 0))
                        }
                        val toggle = VpnControlBar(themed).findViewById<View>(R.id.vpn_bar_toggle)!!
                        assertToggleColors(toggle, 60, 0xff121234.toInt(), Color.WHITE, "$state VPN toggle")
                    }
                }
            }
        } finally {
            DataStore.appTheme = oldSelection
        }
    }

    private fun dialogOf(preference: ColorPickerPreference): AlertDialog =
        ColorPickerPreference::class.java.getDeclaredField("openDialog").apply { isAccessible = true }
            .get(preference) as AlertDialog

    private fun tap(view: View, x: Float, y: Float) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time, action, x, y, 0)
            try { view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun assertToggleColors(view: View, sizeDp: Int, fill: Int, ink: Int, label: String) {
        val size = (sizeDp * view.resources.displayMetrics.density).toInt()
        val spec = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, size, size)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            assertEquals("$label fill", fill, bitmap.getPixel(size / 4, size / 2))

            // The running glyph rotates its pause bars away from the centerline. Search the
            // interior (away from the rim) rather than a single possibly empty/antialiased pixel.
            val start = size / 4
            val span = size - 2 * start
            val pixels = IntArray(span * span)
            bitmap.getPixels(pixels, 0, span, start, start, span, span)
            assertTrue("$label glyph has no pixels in the expected ink color", ink in pixels)
        } finally {
            bitmap.recycle()
        }
    }
}
