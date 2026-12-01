package com.makefunstuff.herdr.core

import com.makefunstuff.herdr.core.terminal.FontCoverage
import com.makefunstuff.herdr.core.terminal.GlyphFallback
import com.makefunstuff.herdr.core.terminal.TerminalCanvas
import com.makefunstuff.herdr.core.terminal.TerminalEmulator
import com.makefunstuff.herdr.core.terminal.TerminalPainter
import com.makefunstuff.herdr.core.terminal.TerminalPalette
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PainterTest {
    private class Recorder : TerminalCanvas {
        val rects = mutableListOf<List<Float>>()
        val texts = mutableListOf<Pair<String, Float>>()
        val colors = mutableListOf<Int>()
        override fun fillRect(left: Float, top: Float, right: Float, bottom: Float, argb: Int) {
            rects += listOf(left, top, right, bottom)
        }
        override fun drawText(text: String, x: Float, baseline: Float, maxWidth: Float, argb: Int, bold: Boolean, italic: Boolean) {
            texts += text to maxWidth
            colors += argb
        }
    }

    private fun paint(text: String, cols: Int = 4): Recorder {
        val emu = TerminalEmulator(cols, 2)
        emu.feed(text.toByteArray())
        // The terminal font has ASCII; the symbols font Nerd Fonts' private-use icons and ❯.
        val glyphs = GlyphFallback(FontCoverage.of(0x20..0x7E), FontCoverage.of(0x276F..0x276F, 0xE000..0xF8FF))
        return Recorder().also { TerminalPainter().apply { this.glyphs = glyphs }.paint(emu, it, 10f, 20f, 15f, showCursor = false) }
    }

    @Test
    fun boxLinesAreShapesThatSpanTheirCells() {
        val r = paint("──│█")
        assertTrue(r.texts.isEmpty(), "box and block characters are drawn as shapes, not text: ${r.texts}")
        // Two horizontal lines join edge to edge across cells 0..2.
        assertTrue(r.rects.any { it[0] == 0f && it[2] >= 5f }, "${r.rects}")
        assertTrue(r.rects.any { it[0] <= 15f && it[2] == 20f }, "${r.rects}")
        // The vertical line in cell 2 runs the full cell height; the full block fills cell 3.
        assertTrue(r.rects.any { it[1] == 0f && it[3] == 20f && it[0] in 20f..30f })
        assertTrue(r.rects.contains(listOf(30f, 0f, 40f, 20f)))
    }

    @Test
    fun wideGlyphsGetTwoCellsAndTextGetsOne() {
        val r = paint("a界")
        assertEquals(listOf("a" to 10f, "界" to 20f), r.texts)
    }

    @Test
    fun nerdFontIconsSpreadOverAFollowingBlankCell() {
        // Issue #128: the branch icon before a space gets two cells; one before text, and a Powerline arrow, get one.
        assertEquals(listOf("\uE0A0" to 20f, "m" to 10f), paint("\uE0A0 m").texts)
        assertEquals(listOf("\uE0A0" to 10f, "m" to 10f), paint("\uE0A0m").texts)
        assertEquals(listOf("\uE0B0" to 10f, "m" to 10f), paint("\uE0B0 m").texts)
        // Starship's ❯ comes from the symbols font too; what the terminal font has stays in its cell.
        assertEquals(listOf("\u276F" to 20f, "m" to 10f), paint("\u276F m").texts)
        assertEquals(listOf("a" to 10f, "m" to 10f), paint("a m").texts)
        // Not over a blank cell on another ground (a Powerline segment's end).
        assertEquals(listOf("\uF07C" to 10f), paint("\uF07C\u001b[44m \u001b[0m").texts)
        // On a coloured ground the spread cell's ground is painted once, before the icon, so it doesn't cover it.
        val r = paint("\u001b[44m\uF07C \u001b[0m")
        assertEquals(listOf("\uF07C" to 20f), r.texts)
        assertEquals(1, r.rects.count { it == listOf(10f, 0f, 20f, 20f) }, "${r.rects}")
        // Not into the cursor's cell: starship's ❯ with the cursor just after it.
        val emu = TerminalEmulator(4, 2).apply { feed("\u276F".toByteArray()) }
        val glyphs = GlyphFallback(FontCoverage.of(0x20..0x7E), FontCoverage.of(0x276F..0x276F))
        val c = Recorder().also { TerminalPainter().apply { this.glyphs = glyphs }.paint(emu, it, 10f, 20f, 15f, showCursor = true) }
        assertEquals(listOf("\u276F" to 10f), c.texts)
    }

    @Test
    fun minimumContrastLiftsUnreadableTextButNotBoxLines() {
        // White text on a paper-coloured terminal, as Claude Code draws its titles in a light theme.
        val paper = 0xFFFAF8F3.toInt()
        val palette = TerminalPalette(0xFF2A251F.toInt(), paper, 0xFF8C5000.toInt(), TerminalPalette.Default.ansi, minimumContrast = 4.5)
        val emu = TerminalEmulator(4, 1)
        emu.feed("\u001b[38;2;255;255;255mab─".toByteArray())
        val r = Recorder()
        TerminalPainter(palette).paint(emu, r, 10f, 20f, 15f, showCursor = false)
        assertEquals(listOf("a", "b"), r.texts.map { it.first })
        r.colors.forEach { assertTrue(TerminalPainter.contrast(it, paper) >= 4.5, "text lifted to 4.5:1") }
        // Readable colours are left as the program asked.
        assertEquals(0xFF2A251F.toInt(), TerminalPainter.ensureContrast(0xFF2A251F.toInt(), paper, 4.5))
    }
}
