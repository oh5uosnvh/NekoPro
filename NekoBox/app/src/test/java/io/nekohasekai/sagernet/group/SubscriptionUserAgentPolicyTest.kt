package io.nekohasekai.sagernet.group

import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionUserAgentPolicyTest {
    private val policy = SubscriptionUserAgentPolicy
    private val appUa = "NekoPro/Android/fixture"
    private val expected = listOf("clash.meta", "clash-verge/v2.4.2", "sing-box/1.14.0",
        "NekoBox/Android/1.4.2 (Prefer ClashMeta Format)")

    @Test fun orderedPresetsHaveFixedBitsLabelsAndWireValues() {
        assertEquals(listOf(1, 2, 4, 8), policy.presets.map { it.bit })
        assertEquals(listOf("clash.meta", "clash-verge/v2.4.2", "singbox1.14", "NekoBox 1.4.2 官方 UA"),
            policy.presets.map { it.label })
        assertEquals(expected, policy.presets.map { it.userAgent })
    }

    @Test fun everyMaskKeepsOriginalWaveSlotsWithoutUnselectedPresets() {
        for (mask in 1..15) {
            val waves = listOf(listOf(0, 2), listOf(1, 3)).map { indices ->
                indices.filter { mask and (1 shl it) != 0 }.map(expected::get)
            }.filter { it.isNotEmpty() }
            assertEquals("mask $mask", waves, policy.waves(mask, "unused-group", 15, "unused-global", appUa))
        }
    }

    @Test fun nullDefaultsToAllAndInheritedGroupsUseGlobalConfiguration() {
        assertEquals(listOf(listOf(expected[0], expected[2]), listOf(expected[1], expected[3])),
            policy.waves(null, null, null, null, appUa))
        assertEquals(listOf(listOf(expected[2]), listOf(expected[1])),
            policy.waves(-1, "  ", 0b0110, "unused", appUa))
        assertEquals(listOf(listOf("global-custom")), policy.waves(-1, null, 0, " global-custom ", appUa))
    }

    @Test fun legacyCustomOverridesGlobalAndAnExplicitGroupSuppliesItsOwnCustom() {
        assertEquals(listOf(listOf("legacy-custom")), policy.waves(-1, " legacy-custom ", 15, null, appUa))
        assertEquals(listOf(listOf("group-custom")), policy.waves(0, " group-custom ", 0, "global-custom", appUa))
        assertEquals(listOf(listOf(expected[3])), policy.waves(8, "ignored-custom", 0, "global-custom", appUa))
    }

    @Test fun allOffWithBlankEffectiveCustomUsesOnlyExistingAppUa() {
        assertEquals(listOf(listOf(appUa)), policy.waves(-1, null, 0, "  ", appUa))
        assertEquals(listOf(listOf(appUa)), policy.waves(0, "  ", 0, "not-inherited", appUa))
    }
}
