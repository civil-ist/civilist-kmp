package mobi.giza.compose.bunker

/**
 * Strips control characters and Unicode bidirectional formatting overrides from
 * attacker-controlled text supplied by external NIP-46 clients before it reaches
 * approval summaries, logs, or UI status strings.
 *
 * Adapted from Regent's `sanitize.rs` hardening rules (Unlicense):
 * - C0/C1 control chars (`\n`, `\r`, `\t`, ANSI escapes, etc.) can forge extra lines
 *   in approval prompts or escape terminal output.
 * - Unicode bidi overrides (`U+202E`, isolates, marks) can visually reorder a Git repo
 *   name, NIP-98 URL, or badge label to impersonate something else.
 */
object BunkerSanitizer {
    /** Removes C0/C1 control characters and Unicode bidi/directional markers, then trims. */
    fun clean(value: String): String = buildString(value.length) {
        for (ch in value) {
            if (!isControlOrBidi(ch)) {
                append(ch)
            }
        }
    }.trim()

    /** Applies [clean], then caps the result to at most [maxChars] characters. */
    fun cleanBound(value: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        val cleaned = clean(value)
        return if (cleaned.length <= maxChars) cleaned else cleaned.take(maxChars)
    }

    /** Applies [cleanBound] to a nullable string, returning `null` if blank after cleaning. */
    fun cleanOpt(value: String?, maxChars: Int): String? =
        value?.let { cleanBound(it, maxChars) }?.takeIf { it.isNotEmpty() }

    /** True if [value] contains any C0/C1 control characters or Unicode bidi formatting controls. */
    fun hasControlOrBidi(value: String): Boolean = value.any(::isControlOrBidi)

    /**
     * Injectively escapes backslashes, C0/C1 control characters, Unicode bidi formatting controls,
     * and default-ignorable characters into visible markers (`\\` and `\uXXXX`) instead of silently
     * dropping them, so visually distinct strings can never collide.
     */
    fun escapeControlOrBidi(
        value: String,
        maxChars: Int = Int.MAX_VALUE,
        appendEllipsisOnTruncate: Boolean = false,
    ): String {
        if (maxChars <= 0) return ""
        val escaped = buildString(value.length) {
            for (ch in value) {
                when {
                    ch == '\\' -> append("\\\\")
                    isControlOrBidi(ch) -> appendUnicodeEscape(ch)
                    else -> append(ch)
                }
            }
        }
        return truncateEscaped(escaped, maxChars, appendEllipsisOnTruncate)
    }

    /** True if [ch] is whitespace or a Unicode space separator (`Zs`) that can visually spoof edges. */
    fun isEdgeSpace(ch: Char): Boolean =
        ch.isWhitespace() || ch.category == CharCategory.SPACE_SEPARATOR

    /**
     * Injectively escapes backslashes, control/bidi/default-ignorable characters, AND any leading or
     * trailing whitespace/space-separator characters into visible markers (`\\` and `\uXXXX`) so
     * visually indistinguishable identifiers (e.g. `"repo\u00A0"` vs `"repo"`, or `"ma\u202Ein"` vs
     * `"ma\\u202Ein"`) remain visibly distinct.
     */
    fun escapeIdentifier(value: String, maxChars: Int = Int.MAX_VALUE): String {
        if (maxChars <= 0) return ""
        var firstNonWs = 0
        while (firstNonWs < value.length && isEdgeSpace(value[firstNonWs])) firstNonWs++
        var lastNonWs = value.length - 1
        while (lastNonWs >= firstNonWs && isEdgeSpace(value[lastNonWs])) lastNonWs--

        val escaped = buildString(value.length) {
            for (i in value.indices) {
                val ch = value[i]
                val isEdgeWhitespace = (i < firstNonWs || i > lastNonWs) && isEdgeSpace(ch)
                when {
                    ch == '\\' -> append("\\\\")
                    isControlOrBidi(ch) || isEdgeWhitespace -> appendUnicodeEscape(ch)
                    else -> append(ch)
                }
            }
        }
        return truncateEscaped(escaped, maxChars, appendEllipsisOnTruncate = maxChars < Int.MAX_VALUE)
    }

    private fun StringBuilder.appendUnicodeEscape(ch: Char) {
        val hex = ch.code.toString(16).uppercase().padStart(4, '0')
        append("\\u").append(hex)
    }

    private fun truncateEscaped(escaped: String, maxChars: Int, appendEllipsisOnTruncate: Boolean): String {
        if (maxChars == Int.MAX_VALUE || escaped.length <= maxChars) return escaped
        return if (appendEllipsisOnTruncate && maxChars > 1) {
            escaped.take(maxChars - 1) + "…"
        } else {
            escaped.take(maxChars)
        }
    }

    private fun isControlOrBidi(ch: Char): Boolean {
        val code = ch.code
        val cat = ch.category
        return cat == CharCategory.CONTROL ||
            cat == CharCategory.FORMAT ||
            cat == CharCategory.LINE_SEPARATOR ||
            cat == CharCategory.PARAGRAPH_SEPARATOR ||
            code in 0x0000..0x001F ||
            code in 0x007F..0x009F ||
            code == 0x034F || // Combining grapheme joiner
            code == 0x061C || // Arabic letter mark
            code == 0x115F || // Hangul choseong filler
            code == 0x1160 || // Hangul jungseong filler
            code == 0x17B4 || // Khmer vowel inherent aq
            code == 0x17B5 || // Khmer vowel inherent aa
            code in 0x180B..0x180F || // Mongolian free variation selectors & vowel separator
            code in 0x200B..0x200F || // Zero-width space/joiners & directional marks
            code in 0x2028..0x202E || // Line/paragraph separators & bidi overrides
            code in 0x2060..0x206F || // Word joiner, invisible operators, bidi isolates, deprecated format chars
            code == 0x3164 || // Hangul filler
            code in 0xFE00..0xFE0F || // Variation selectors
            code == 0xFEFF || // Zero-width no-break space / BOM
            code == 0xFFA0 // Halfwidth Hangul filler
    }
}
