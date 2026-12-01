package com.makefunstuff.herdr.core.terminal

import java.io.InputStream

/**
 * The code points a TrueType/OpenType font has a glyph for, read from its `cmap` table (formats 4 and 12).
 * Kept as sorted, disjoint ranges so a lookup is a binary search.
 */
class FontCoverage private constructor(private val starts: IntArray, private val ends: IntArray) {
    operator fun contains(cp: Int): Boolean {
        var lo = 0
        var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                cp < starts[mid] -> hi = mid - 1
                cp > ends[mid] -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    /** How many code points are covered. */
    val size: Int get() = starts.indices.sumOf { ends[it] - starts[it] + 1 }

    companion object {
        val EMPTY = FontCoverage(IntArray(0), IntArray(0))

        /** A coverage of the given sorted, disjoint [ranges]. */
        fun of(vararg ranges: IntRange) = FontCoverage(IntArray(ranges.size) { ranges[it].first }, IntArray(ranges.size) { ranges[it].last })

        fun read(input: InputStream): FontCoverage = read(input.readBytes())

        /** Reads [font]'s best Unicode cmap; [EMPTY] when it has none this reader understands, or is cut short. */
        fun read(font: ByteArray): FontCoverage = try {
            parse(font)
        } catch (_: IndexOutOfBoundsException) {
            EMPTY
        }

        private fun parse(font: ByteArray): FontCoverage {
            val b = Bytes(font)
            if (font.size < 12) return EMPTY
            val tables = b.u16(4)
            var cmap = -1
            for (i in 0 until tables) {
                val rec = 12 + 16 * i
                if (rec + 16 > font.size) return EMPTY
                if (b.u32(rec) == 0x636D6170L) cmap = b.u32(rec + 8).toInt() // 'cmap'
            }
            if (cmap < 0) return EMPTY
            // The full-repertoire subtable (format 12) where there is one, else the BMP one (format 4).
            var best = -1
            var bestFormat = 0
            for (i in 0 until b.u16(cmap + 2)) {
                val rec = cmap + 4 + 8 * i
                val platform = b.u16(rec)
                val encoding = b.u16(rec + 2)
                val unicode = platform == 0 || (platform == 3 && (encoding == 1 || encoding == 10))
                if (!unicode) continue
                val at = cmap + b.u32(rec + 4).toInt()
                val format = b.u16(at)
                if ((format == 12 && bestFormat != 12) || (format == 4 && bestFormat == 0)) {
                    best = at
                    bestFormat = format
                }
            }
            val ranges = ArrayList<IntArray>()
            when (bestFormat) {
                4 -> {
                    val segs = b.u16(best + 6) / 2
                    val endAt = best + 14
                    val startAt = endAt + 2 * segs + 2
                    val deltaAt = startAt + 2 * segs
                    val offsetAt = deltaAt + 2 * segs
                    for (s in 0 until segs) {
                        val start = b.u16(startAt + 2 * s)
                        val end = b.u16(endAt + 2 * s)
                        if (start == 0xFFFF) continue
                        val delta = b.u16(deltaAt + 2 * s)
                        val offset = b.u16(offsetAt + 2 * s)
                        // Glyph 0 is .notdef: a code point mapped there has no glyph.
                        var run = -1
                        for (cp in start..end) {
                            val glyph = if (offset == 0) {
                                (cp + delta) and 0xFFFF
                            } else {
                                val g = b.u16(offsetAt + 2 * s + offset + 2 * (cp - start))
                                if (g == 0) 0 else (g + delta) and 0xFFFF
                            }
                            if (glyph != 0) {
                                if (run < 0) run = cp
                            } else if (run >= 0) {
                                ranges += intArrayOf(run, cp - 1); run = -1
                            }
                        }
                        if (run >= 0) ranges += intArrayOf(run, end)
                    }
                }
                12 -> {
                    val groups = b.u32(best + 12).toInt()
                    for (g in 0 until groups) {
                        val rec = best + 16 + 12 * g
                        val start = b.u32(rec).toInt()
                        val end = b.u32(rec + 4).toInt()
                        val glyph = b.u32(rec + 8)
                        // A group starting at .notdef only lacks its first code point.
                        val from = if (glyph == 0L) start + 1 else start
                        if (from <= end) ranges += intArrayOf(from, end)
                    }
                }
                else -> return EMPTY
            }
            ranges.sortBy { it[0] }
            // Merge touching or overlapping ranges.
            val s = ArrayList<Int>()
            val e = ArrayList<Int>()
            for (r in ranges) {
                if (e.isNotEmpty() && r[0] <= e.last() + 1) {
                    if (r[1] > e.last()) e[e.size - 1] = r[1]
                } else {
                    s += r[0]; e += r[1]
                }
            }
            return FontCoverage(s.toIntArray(), e.toIntArray())
        }
    }

    private class Bytes(val a: ByteArray) {
        fun u16(at: Int): Int = ((a[at].toInt() and 0xFF) shl 8) or (a[at + 1].toInt() and 0xFF)
        fun u32(at: Int): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
    }
}

/**
 * Which face draws a cell's text: the terminal's own font (Geist Mono) for what it has, then the bundled
 * Symbols Nerd Font Mono for the prompt icons it lacks (the private-use areas Nerd Fonts fills, issue #128).
 * Anything neither has stays with the terminal's font, and so with the platform's own fallback fonts.
 */
class GlyphFallback(private val primary: FontCoverage, private val symbols: FontCoverage) {
    enum class Face { Primary, Symbols }

    fun faceFor(text: String): Face {
        if (text.isEmpty()) return Face.Primary
        val cp = text.codePointAt(0)
        return if (cp !in primary && cp in symbols) Face.Symbols else Face.Primary
    }

    /**
     * Whether [cp] is an icon from the symbols font that may spread over a following blank cell (not a
     * Powerline separator, which fills just its own).
     */
    fun spreads(cp: Int): Boolean = cp !in primary && cp in symbols && !isPowerline(cp)

    /**
     * How a symbols-font glyph is drawn in a cell: at [textSize], scaled across by [scaleX], from [x] right of the
     * cell's left on [baseline] below its top.
     */
    data class Fit(val textSize: Float, val scaleX: Float, val baseline: Float, val x: Float = 0f)

    companion object {
        /** An icon's largest size, against the text's: spread over two cells, it keeps clear of the next word. */
        const val ICON_SIZE = 0.85f

        /** Powerline's separators and Nerd Fonts' extra ones: they join coloured segments, so they fill the cell. */
        fun isPowerline(cp: Int): Boolean = cp in 0xE0B0..0xE0D7

        /**
         * Fits a symbols-font glyph to a [cellW]×[cellH] cell. The font's metrics are per em: [advance] (an icon's
         * width), [ascent] (negative, above the baseline) and [descent]. An icon keeps its shape: as large as fits
         * the cell's width and height, centred in it. A Powerline separator is stretched to the whole cell
         * so segments meet their neighbours' grounds.
         */
        fun fit(cp: Int, advance: Float, ascent: Float, descent: Float, cellW: Float, cellH: Float, fontSize: Float): Fit {
            val box = descent - ascent
            if (advance <= 0f || box <= 0f) return Fit(fontSize, 1f, cellH / 2f)
            if (isPowerline(cp)) {
                val size = cellH / box
                return Fit(size, cellW / (advance * size), -ascent * size)
            }
            val size = minOf(fontSize * ICON_SIZE, cellW / advance, cellH / box)
            return Fit(size, 1f, (cellH - box * size) / 2f - ascent * size, (cellW - advance * size) / 2f)
        }
    }
}
