package io.nekohasekai.sagernet.ui

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class Pre26PreferenceAppearanceTest {
    private val main = File("src/main")
    private val android = "http://schemas.android.com/apk/res/android"
    private val app = "http://schemas.android.com/apk/res-auto"

    private fun xml(path: String): Element = DocumentBuilderFactory.newInstance()
        .apply { isNamespaceAware = true }.newDocumentBuilder()
        .parse(File(main, "res/$path")).documentElement

    private fun Element.elements(tag: String): List<Element> =
        getElementsByTagName(tag).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }

    @Test fun restoredIconsResolveAndIncludeTheDragControl() {
        val rows = xml("xml/global_preferences.xml").elements("*").associateBy { it.getAttributeNS(app, "key") }
        val icons = mapOf(
            "dragScrollSpeed" to "ic_baseline_speed_24",
            "isAutoConnect" to "ic_communication_phonelink_ring",
            "appTheme" to "ic_baseline_color_lens_24",
            "mtu" to "baseline_public_24",
            "logLevel" to "ic_baseline_bug_report_24",
            "proxyApps" to "ic_navigation_apps",
            "remoteDns" to "ic_action_dns",
        )
        for ((key, icon) in icons) {
            assertEquals("@drawable/$icon", rows.getValue(key).getAttributeNS(app, "icon"))
            assertTrue(File(main, "res/drawable/$icon.xml").isFile)
        }
    }

    @Test fun rowSelectorShowsKeyboardFocusWithoutPressedState() {
        val items = xml("drawable/pre26_preference_focus.xml").elements("item")
        assertEquals(2, items.size)
        assertEquals("true", items.first().getAttributeNS(android, "state_focused"))
        assertEquals("?attr/colorPrimary", items.first().elements("stroke").single().getAttributeNS(android, "color"))
        assertTrue(items.none { it.hasAttributeNS(android, "state_pressed") })
        assertEquals("@android:color/transparent", items.last().getAttributeNS(android, "drawable"))
        val title = xml("layout/preference_settings_card_heading.xml").elements("TextView")
            .single { it.getAttributeNS(android, "id") == "@android:id/title" }
        assertEquals("?attr/colorPrimary", title.getAttributeNS(android, "textColor"))
    }

    @Test fun appCompatAndMaterialDialogsShareTheCornerRadius() {
        val styles = xml("values/themes.xml").elements("style").associateBy { it.getAttribute("name") }
        val material = "ThemeOverlay.MaterialComponents.MaterialAlertDialog.SagerNet"
        val appCompat = "ThemeOverlay.SagerNet.AlertDialog"
        fun Element.item(name: String) = elements("item").single { it.getAttribute("name") == name }.textContent.trim()
        for (theme in listOf("Theme.SagerNet", "Theme.SagerNet.Dialog")) {
            assertEquals("@style/$appCompat", styles.getValue(theme).item("alertDialogTheme"))
            assertEquals("@style/$material", styles.getValue(theme).item("materialAlertDialogTheme"))
        }
        assertEquals(material, styles.getValue(appCompat).getAttribute("parent"))
        assertEquals("@drawable/pre26_dialog_background", styles.getValue(appCompat).item("android:windowBackground"))
        val radius = xml("drawable/pre26_dialog_background.xml").elements("corners")
            .single().getAttributeNS(android, "radius")
        assertEquals("@dimen/ui_unified_popup_radius", radius)
        assertEquals(radius, styles.getValue(material).item("android:dialogCornerRadius"))
    }
}
