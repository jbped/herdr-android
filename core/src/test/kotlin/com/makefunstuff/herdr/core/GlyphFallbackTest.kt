package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.terminal.FontCoverage
import com.makefunstuff.herdr.core.terminal.GlyphFallback
import com.makefunstuff.herdr.core.terminal.GlyphFallback.Face
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Issue #128: Nerd Font prompt icons come from the bundled symbols font, the rest stays Geist Mono. */
class GlyphFallbackTest {
    private val fonts = File(System.getProperty("appFonts"))
    private val geistMono = FontCoverage.read(File(fonts, "geist_mono_regular.ttf").readBytes())
    private val symbols = FontCoverage.read(File(fonts, "symbols_nerd_font_mono.ttf").readBytes())
    private val fallback = GlyphFallback(geistMono, symbols)

    @Test
    fun readsBothFontsCoverage() {
        assertTrue('A'.code in geistMono && '─'.code in geistMono)
        assertFalse(0xE0A0 in geistMono, "Geist Mono has no private-use glyphs")
        assertTrue(symbols.size > 9000, "the symbols font carries the Nerd Font sets: ${symbols.size}")
    }

    @Test
    fun nerdFontIconsComeFromTheSymbolsFont() {
        // Starship's default preset: the git branch, Powerline arrows, a folder, an OS logo, nf-md (U+F0000+) icons.
        for (icon in listOf("", "", "", "", "", "", String(Character.toChars(0xF0001)), String(Character.toChars(0xF1617)))) {
            assertEquals(Face.Symbols, fallback.faceFor(icon), "U+%X".format(icon.codePointAt(0)))
        }
    }

    @Test
    fun geistMonoKeepsWhatItHas() {
        for (text in listOf("a", "~", "❯", "→", "─", "é", "")) {
            if (text.isNotEmpty() && text.codePointAt(0) !in geistMono) continue
            assertEquals(Face.Primary, fallback.faceFor(text), text)
        }
        // A symbol neither font has stays with the terminal's font, for the platform's own fallback (emoji, CJK).
        assertEquals(Face.Primary, fallback.faceFor("🐑"))
        assertEquals(Face.Primary, fallback.faceFor("羊"))
    }

    @Test
    fun aFontWithoutACmapCoversNothing() {
        assertEquals(0, FontCoverage.read(ByteArray(64)).size)
        // A font cut short reads as covering nothing rather than throwing.
        val geist = File(fonts, "geist_mono_regular.ttf").readBytes()
        assertEquals(0, FontCoverage.read(geist.copyOf(400)).size)
        assertEquals(Face.Primary, GlyphFallback(FontCoverage.EMPTY, FontCoverage.EMPTY).faceFor(""))
    }

    @Test
    fun iconsKeepTheirShapeInTheCell() {
        // Symbols Nerd Font Mono: 1 em wide, 0.8 em above the baseline and 0.2 below; a Geist Mono cell 0.6 em by 1.43.
        val fit = GlyphFallback.fit(0xE0A0, advance = 1f, ascent = -0.8f, descent = 0.2f, cellW = 6f, cellH = 14.3f, fontSize = 10f)
        assertEquals(6f, fit.textSize, "as wide as the cell")
        assertEquals(1f, fit.scaleX, "not squeezed")
        assertEquals((14.3f - 6f) / 2f + 0.8f * 6f, fit.baseline, 1e-4f, "centred up and down")
        assertEquals(0f, fit.x)
        // Spread over two cells (followed by a blank one): a little under the text's size, centred across.
        val wide = GlyphFallback.fit(0xF07C, 1f, -0.8f, 0.2f, cellW = 12f, cellH = 14.3f, fontSize = 10f)
        assertEquals(8.5f, wide.textSize)
        assertEquals(1.75f, wide.x, 1e-4f)
    }

    @Test
    fun powerlineSeparatorsFillTheCell() {
        val fit = GlyphFallback.fit(0xE0B0, advance = 1f, ascent = -0.8f, descent = 0.2f, cellW = 6f, cellH = 14.3f, fontSize = 10f)
        assertEquals(14.3f, fit.textSize, 1e-4f)
        assertEquals(6f, fit.textSize * fit.scaleX, 1e-4f)
        assertEquals(0.8f * 14.3f, fit.baseline, 1e-4f)
        assertFalse(GlyphFallback.isPowerline(0xE0A0), "the branch icon is an icon")
    }
}
