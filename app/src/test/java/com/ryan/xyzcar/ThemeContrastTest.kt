package com.ryan.xyzcar

import androidx.compose.ui.graphics.Color
import com.ryan.xyzcar.data.DemoData
import com.ryan.xyzcar.data.ThemeColor
import com.ryan.xyzcar.ui.theme.DarkColors
import com.ryan.xyzcar.ui.theme.LightColors
import com.ryan.xyzcar.ui.theme.accentContainer
import com.ryan.xyzcar.ui.theme.accentedScheme
import com.ryan.xyzcar.ui.theme.contrastRatio
import com.ryan.xyzcar.ui.theme.parseHex
import com.ryan.xyzcar.ui.theme.pickAccent
import com.ryan.xyzcar.ui.theme.scheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {

    private val palettes = listOf("Light" to LightColors, "Dark" to DarkColors)

    @Test
    fun semanticSurfaceTokensAreOpaqueInBothThemes() {
        palettes.forEach { (name, c) ->
            assertEquals("$name accentSurface must be opaque", 1f, c.accentSurface.alpha, 0.0001f)
            assertEquals("$name overlayCard must be opaque", 1f, c.overlayCard.alpha, 0.0001f)
            assertEquals("$name overlayBorder must be opaque", 1f, c.overlayBorder.alpha, 0.0001f)
            assertEquals("$name tabInactive must be opaque", 1f, c.tabInactive.alpha, 0.0001f)
        }
    }

    @Test
    fun tabInactiveMeetsWcagNormalTextContrastOnBackground() {
        palettes.forEach { (name, c) ->
            val ratio = contrastRatio(c.tabInactive, c.bg)
            assertTrue("$name tabInactive on bg contrast $ratio < 4.5", ratio >= 4.5f)
        }
    }

    @Test
    fun overlayCardContentAndButtonSurfaceMeetWcagContrast() {
        palettes.forEach { (name, c) ->
            val titleRatio = contrastRatio(c.text, c.overlayCard)
            val labelRatio = contrastRatio(c.accentText, c.overlayCard)
            val buttonTextRatio = contrastRatio(c.accentText, c.accentSurface)
            assertTrue("$name text on overlayCard contrast $titleRatio < 4.5", titleRatio >= 4.5f)
            assertTrue("$name accentText on overlayCard contrast $labelRatio < 4.5", labelRatio >= 4.5f)
            assertTrue("$name accentText on accentSurface contrast $buttonTextRatio < 4.5", buttonTextRatio >= 4.5f)
        }
    }

    @Test
    fun accentedSchemeGuaranteesPrimaryOnPrimaryContainerContrastAcrossDiverseColors() {
        val sampleColors: List<ThemeColor?> = listOf(
            null,
            ThemeColor(),
            ThemeColor(original = "#6D54B5", light = "#B19CEB", dark = "#4A338F"),
            ThemeColor(original = "#F2D43D", light = "#F7E479", dark = "#876F00"),
            ThemeColor(original = "#2E9BCF", light = "#6CC6EE", dark = "#17719F"),
            ThemeColor(original = "#18181A", light = "#8A8A94", dark = "#101012"),
            ThemeColor(original = "#F8F8FA", light = "#FFFFFF", dark = "#6A6A72"),
            ThemeColor(original = "#3A2866", light = "", dark = ""),
            ThemeColor(original = "#E0E0E0", light = "", dark = ""),
        ) + DemoData.allEpisodes().map { it.color } + DemoData.podcasts.map { it.color }

        palettes.forEach { (name, x) ->
            val base = scheme(x)
            sampleColors.forEachIndexed { idx, tc ->
                val resolved = accentedScheme(tc, base, x)
                val ratio = contrastRatio(resolved.primary, resolved.primaryContainer)
                assertTrue(
                    "$name sample#$idx ($tc) primary on primaryContainer contrast $ratio < 3.0",
                    ratio >= 3f,
                )
                assertEquals(
                    "$name sample#$idx primaryContainer must be opaque",
                    1f,
                    resolved.primaryContainer.alpha,
                    0.0001f,
                )
            }
        }
    }

    @Test
    fun pickAccentRejectsColorsWithLowContainerContrast() {
        palettes.forEach { (name, x) ->
            val base = scheme(x)
            // Pick a color that barely passes 3:1 on surface/background, or fails container contrast
            val candidates = listOf(
                ThemeColor(original = "#2E9BCF", light = "#6CC6EE", dark = "#17719F"),
                ThemeColor(original = "#5B4B9E", light = "#B0A2E8", dark = "#3E2F7A"),
                ThemeColor(original = "#D4A017", light = "#F0C850", dark = "#7A5A00"),
            )
            candidates.forEach { tc ->
                val picked = pickAccent(tc, base)
                if (picked != null) {
                    val container = accentContainer(picked, base.surface, x.dark)
                    val ratio = contrastRatio(picked, container)
                    assertTrue("$name picked $picked for $tc has container contrast $ratio < 3.0", ratio >= 3f)
                }
            }
        }
    }

    @Test
    fun parseHexRejectsTransparentAndTranslucentArgbColors() {
        assertNull(parseHex("#00000000"))
        assertNull(parseHex("#00FFFFFF"))
        assertNull(parseHex("#80000000"))
        assertNull(parseHex("#FE1A1A1A"))
        assertNull(parseHex("#-1234567"))
        assertEquals(Color(0xFF1A1A1A), parseHex("#FF1A1A1A"))
        assertEquals(Color(0xFF1A1A1A), parseHex("#1A1A1A"))
    }

    @Test
    fun pickAccentAndAccentedSchemeRejectTransparentAndTranslucentColors() {
        val allTranslucent = ThemeColor(
            original = "#00000000",
            light = "#00FFFFFF",
            dark = "#80000000",
        )
        val transparentOriginalWithOpaqueFallbacks = ThemeColor(
            original = "#00000000",
            light = "#ACACAC",
            dark = "#1A1A1A",
        )

        palettes.forEach { (name, x) ->
            val base = scheme(x)

            assertNull("$name must reject fully transparent/translucent ThemeColor", pickAccent(allTranslucent, base))
            val fallbackScheme = accentedScheme(allTranslucent, base, x)
            assertEquals("$name fallback primary must be opaque", 1f, fallbackScheme.primary.alpha, 0.0001f)
            assertTrue(
                "$name fallback primary on primaryContainer must meet 3:1",
                contrastRatio(fallbackScheme.primary, fallbackScheme.primaryContainer) >= 3f,
            )

            val pickedFallback = pickAccent(transparentOriginalWithOpaqueFallbacks, base)
            val expected = if (x.dark) Color(0xFFACACAC) else Color(0xFF1A1A1A)
            assertEquals("$name should skip transparent original and pick opaque variant", expected, pickedFallback)
        }
    }
}
