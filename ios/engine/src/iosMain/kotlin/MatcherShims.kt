/* In the matcher's own package, so its Java calls find these. Only what TrackMatcher.kt asks about is answered. */
package com.music.bitchord.data.sources

import java.util.Locale

internal fun String.lowercase(@Suppress("UNUSED_PARAMETER") locale: Locale): String = lowercase()

/** In the order added. The matcher compares these sets, and otherwise only lists them in a search. */
internal fun <T> sortedSetOf(): MutableSet<T> = LinkedHashSet()

internal object Character {
    enum class UnicodeBlock {
        HIRAGANA, KATAKANA, CJK_UNIFIED_IDEOGRAPHS, HANGUL_SYLLABLES, OTHER;
        companion object {
            fun of(c: Char): UnicodeBlock = when (c.code) {
                in 0x3040..0x309F -> HIRAGANA
                in 0x30A0..0x30FF -> KATAKANA
                in 0x4E00..0x9FFF -> CJK_UNIFIED_IDEOGRAPHS
                in 0xAC00..0xD7AF -> HANGUL_SYLLABLES
                else -> OTHER
            }
        }
    }
    enum class UnicodeScript {
        LATIN, OTHER;
        companion object {
            fun of(code: Int): UnicodeScript = when (code) {
                0xAA, 0xBA, in 0xC0..0xD6, in 0xD8..0xF6, in 0xF8..0x24F, in 0x250..0x2AF, in 0x1E00..0x1EFF, in 0x2C60..0x2C7F, in 0xA722..0xA787 -> LATIN
                else -> OTHER
            }
        }
    }
    const val NON_SPACING_MARK: Byte = 6
    fun getType(c: Char): Int = if (c.category == CharCategory.NON_SPACING_MARK) NON_SPACING_MARK.toInt() else -1
}
