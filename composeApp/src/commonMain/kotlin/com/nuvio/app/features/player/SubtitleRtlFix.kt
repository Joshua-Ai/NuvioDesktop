package com.nuvio.app.features.player

/**
 * Fixes punctuation placement in legacy Hebrew external subtitles.
 *
 * Many Hebrew SRT files (Wizdom, Ktuvit, older OpenSubtitles uploads) are authored
 * for renderers that lay every line out left-to-right: sentence-final punctuation
 * is stored at the *start* of the line (".זה היה מאוד מריר") so it appears on the
 * visual left, i.e. at the end of the Hebrew sentence. mpv converts SRT/VTT to ASS
 * and lets libass resolve the base direction from the text, so Hebrew lines are
 * laid out right-to-left and the legacy leading punctuation lands at the start of
 * the sentence instead of the end.
 *
 * Port of Enhanced's iOS `MPVSubtitleRtlFix`: a file is only rewritten when its
 * statistics clearly mark it as legacy-ordered; correctly authored files (and
 * non-SRT/VTT formats) are returned untouched (null).
 */
internal object SubtitleRtlFix {

    data class Result(val text: String, val changedLines: Int)

    /** Minimum Hebrew text lines before the per-file statistics are trusted. */
    const val MINIMUM_HEBREW_LINES = 8

    fun isLegacyOrdered(leading: Int, trailing: Int, hebrewLines: Int): Boolean {
        if (hebrewLines < MINIMUM_HEBREW_LINES) return false
        if (leading < 3) return false
        return leading >= maxOf(3, trailing * 3)
    }

    /** Returns the fixed subtitle text, or null when the file should be used as-is. */
    fun fix(text: String): Result? {
        // A BOM must not defeat WEBVTT detection, and mixed CRLF/LF files
        // must not leave stray \r on half the lines.
        val normalized = text.removePrefix("\uFEFF")
            .replace("\r\n", "\n").replace('\r', '\n')
        val format = SubtitleTextFormat.detect(normalized) ?: return null
        val newline = "\n"
        val lines = normalized.split(newline)

        var leading = 0
        var trailing = 0
        var hebrewLines = 0
        val textLineIndexes = mutableListOf<Int>()

        var inVttMetadataBlock = false
        lines.forEachIndexed { index, rawLine ->
            val trimmed = rawLine.trim()
            if (format == SubtitleTextFormat.Vtt) {
                // NOTE/STYLE/REGION blocks run until a blank line; their
                // contents are not dialogue and must not skew the statistics.
                if (trimmed.isEmpty()) inVttMetadataBlock = false
                if (trimmed == "NOTE" || trimmed.startsWith("NOTE ") ||
                    trimmed.startsWith("NOTE\t") || trimmed == "STYLE" || trimmed == "REGION"
                ) {
                    inVttMetadataBlock = true
                }
                if (inVttMetadataBlock) return@forEachIndexed
            }
            if (!format.isTextLine(rawLine)) return@forEachIndexed
            val core = TaggedLine(rawLine).core
            if (!containsHebrew(core)) return@forEachIndexed
            textLineIndexes += index
            hebrewLines++
            // A dialogue dash ("- שלום") is correctly ordered in both
            // conventions; counting it as legacy leading punctuation
            // false-triggers the rewrite on modern files.
            val first = core.firstOrNull()
            if (first != null && first != '-' && isPunctuation(first)) leading++
            if (core.lastOrNull()?.let(::isPunctuation) == true) trailing++
        }

        if (!isLegacyOrdered(leading, trailing, hebrewLines)) return null

        val output = lines.toMutableList()
        var changed = 0
        for (index in textLineIndexes) {
            val fixed = swapPunctuationRuns(lines[index])
            if (fixed != lines[index]) {
                output[index] = fixed
                changed++
            }
        }
        if (changed == 0) return null
        return Result(output.joinToString(newline), changed)
    }

    /**
     * Moves the leading punctuation run to the end and the trailing run to the
     * start, reversing each run and mirroring brackets. Formatting tags (`<i>`,
     * `{\an8}`) around the text are kept in place.
     */
    fun swapPunctuationRuns(line: String): String {
        val parts = TaggedLine(line)
        val core = parts.core
        if (core.isEmpty()) return line

        var start = 0
        while (start < core.length && (isPunctuation(core[start]) || core[start].isWhitespace())) {
            start++
        }
        var end = core.length
        while (end > start && (isPunctuation(core[end - 1]) || core[end - 1].isWhitespace())) {
            end--
        }
        if (start == 0 && end == core.length) return line
        if (start >= end) return line

        val leadingRun = core.substring(0, start)
            .filter { !it.isWhitespace() }
            .reversed()
            .map(::mirror)
            .joinToString("")
        val trailingRun = core.substring(end)
            .filter { !it.isWhitespace() }
            .reversed()
            .map(::mirror)
            .joinToString("")
        return parts.prefix + trailingRun + core.substring(start, end) + leadingRun + parts.suffix
    }

    private val punctuation = setOf(
        '.', ',', '?', '!', '-', ':', ';', '…', '(', ')', '\'', '"',
    )

    fun isPunctuation(c: Char): Boolean = c in punctuation

    private fun mirror(c: Char): Char = when (c) {
        '(' -> ')'
        ')' -> '('
        else -> c
    }

    fun containsHebrew(text: String): Boolean = text.any { c ->
        c.code in 0x0590..0x05FF || c.code in 0xFB1D..0xFB4F
    }

    private enum class SubtitleTextFormat {
        Srt, Vtt;

        fun isTextLine(line: String): Boolean {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return false
            if (trimmed.contains("-->")) return false
            if (trimmed.all { it.isDigit() }) return false
            if (this == Vtt &&
                (trimmed.startsWith("WEBVTT") || trimmed.startsWith("NOTE") ||
                    trimmed.startsWith("STYLE"))
            ) {
                return false
            }
            return true
        }

        companion object {
            fun detect(text: String): SubtitleTextFormat? {
                val head = text.take(2048)
                if (head.startsWith("WEBVTT")) return Vtt
                if (head.contains("[Script Info]") || head.contains("[Events]")) return null
                if (head.contains("-->")) return Srt
                return null
            }
        }
    }

    /** Splits a subtitle line into leading tags, text core and trailing tags. */
    private class TaggedLine(line: String) {
        val prefix: String
        val core: String
        val suffix: String

        init {
            var chars = line
            var carriageReturn = ""
            if (chars.endsWith("\r")) {
                carriageReturn = "\r"
                chars = chars.dropLast(1)
            }
            var prefixEnd = 0
            while (prefixEnd < chars.length) {
                val close = tagEnd(chars, prefixEnd) ?: break
                prefixEnd = close + 1
            }
            var suffixStart = chars.length
            while (suffixStart > prefixEnd) {
                val open = tagStart(chars, suffixStart - 1) ?: break
                if (open < prefixEnd) break
                suffixStart = open
            }
            prefix = chars.substring(0, prefixEnd)
            core = chars.substring(prefixEnd, suffixStart)
            suffix = chars.substring(suffixStart) + carriageReturn
        }

        private fun tagEnd(chars: String, from: Int): Int? {
            if (from >= chars.length) return null
            val close = when (chars[from]) {
                '<' -> '>'
                '{' -> '}'
                else -> return null
            }
            val index = chars.indexOf(close, from + 1)
            return if (index >= 0) index else null
        }

        private fun tagStart(chars: String, endingAt: Int): Int? {
            if (endingAt < 0 || endingAt >= chars.length) return null
            val open = when (chars[endingAt]) {
                '>' -> '<'
                '}' -> '{'
                else -> return null
            }
            val index = chars.lastIndexOf(open, endingAt - 1)
            return if (index >= 0) index else null
        }
    }
}
