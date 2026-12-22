package com.nuvio.app.features.cloud

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

internal data class CloudParsedTitle(
    val title: String,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
    val isSeries: Boolean,
    /** Last episode of a multi-episode file (S01E01E02), if any. */
    val episodeEnd: Int? = null,
) {
    // Year is part of the key for series too: same-name remakes/reboots
    // must not share one match (or one manual fix-match override). The
    // title segment is normalized (diacritics folded, punctuation and
    // leading article collapsed) so "Amélie"/"Amelie", "Spider-Man"/
    // "Spider Man" and "The Matrix"/"Matrix" share one match and one
    // fix-match override instead of duplicate lookups.
    /** [title] in [normalizeCloudTitle] form, computed once per parse. */
    val normalizedTitle: String = normalizeCloudTitle(title).ifEmpty { title.lowercase() }

    val lookupKey: String
        get() = "${if (isSeries) "tv" else "movie"}|$normalizedTitle|${year ?: ""}"

    /** Key form used before series keys carried a year. */
    val legacyLookupKey: String
        get() = "${if (isSeries) "tv" else "movie"}|${title.lowercase()}|"

    /**
     * Earlier key forms for this title, newest first: raw-lowercase with
     * year (pre-normalization), normalized without year, and raw without
     * year (pre-year-in-key). Cached/manual entries under any of these
     * still apply; new writes use [lookupKey] only.
     */
    val legacyLookupKeys: List<String>
        get() {
            val type = if (isSeries) "tv" else "movie"
            return listOf(
                "$type|${title.lowercase()}|${year ?: ""}",
                "$type|$normalizedTitle|",
                legacyLookupKey,
            ).filter { it != lookupKey }.distinct()
        }

    fun coversEpisode(season: Int?, episode: Int?): Boolean {
        if (episode == null || this.episode == null) return false
        if ((this.season ?: 1) != (season ?: 1)) return false
        return episode in this.episode..(episodeEnd ?: this.episode)
    }
}

private val extensionRegex = Regex("\\.(mkv|mp4|m4v|avi|mov|wmv|webm|ts|m2ts|mts|mpg|mpeg|flv|ogv|3gp|iso)$", RegexOption.IGNORE_CASE)
private val leadingBracketTagRegex = Regex("^\\s*\\[([^\\]]*)\\]\\s*")
private val leadingParenTagRegex = Regex("^\\s*\\(([^)]*)\\)\\s*")
private val episodeRegex = Regex("(?<![a-z0-9])s(\\d{1,2})[ ._-]?e(\\d{1,4})(?:[ ._-]?e(\\d{1,4})|-(?:e)?(\\d{1,4}))?(?![0-9])", RegexOption.IGNORE_CASE)
private val crossEpisodeRegex = Regex("(?<![a-z0-9])(\\d{1,2})x(\\d{2,3})(?![0-9])", RegexOption.IGNORE_CASE)
private val seasonRegex = Regex("(?<![a-z0-9])(?:s(\\d{1,2})(?![0-9e])|season[ ._-]?(\\d{1,2}))", RegexOption.IGNORE_CASE)
private val animeEpisodeRegex = Regex("[ ._-]-[ ._-](\\d{1,4})(?:v\\d)?(?=[ ._\\[(-]|$)")
private val dateEpisodeRegex = Regex(
    "(?<![0-9])((?:19|20)\\d{2})[ ._-](0[1-9]|1[0-2])[ ._-](0[1-9]|[12]\\d|3[01])(?![0-9])",
)
private val yearRegex = Regex("(?<![0-9])(19[2-9]\\d|20[0-4]\\d)(?![0-9])")
private val stopRegex = Regex(
    "(?<![a-z0-9])(2160p|1080p|720p|576p|480p|4k|uhd|web[ ._-]?dl|webrip|bluray|blu[ ._-]?ray|bdrip|brrip|remux|hdtv|dvdrip|x26[45]|h[ ._]?26[45]|hevc|avc|hdr|dv|repack|proper|multi|complete|extended|imax|amzn|nf|dsnp|hmax|atvp)(?![a-z0-9])",
    RegexOption.IGNORE_CASE,
)

internal fun parseCloudTitle(rawName: String): CloudParsedTitle? {
    var name = rawName.substringAfterLast('/').replace(extensionRegex, "")
    name = stripLeadingTags(name)
    val episodeMatch = episodeRegex.find(name) ?: crossEpisodeRegex.find(name)
    val seasonMatch = if (episodeMatch == null) seasonRegex.find(name) else null
    // Daily shows are named by air date ("Show 2024.01.15"); without this
    // they parsed as movies titled "Show" with year 2024.
    val dateMatch = if (episodeMatch == null && seasonMatch == null) {
        dateEpisodeRegex.find(name)
    } else {
        null
    }
    // "Dune - 2021" is a movie with a year, not anime episode 2021.
    val animeMatch = if (episodeMatch == null && seasonMatch == null && dateMatch == null) {
        animeEpisodeRegex.find(name)?.takeIf { match ->
            match.groupValues[1].toInt() !in 1920..2049
        }
    } else {
        null
    }
    val stopMatch = findStopMatch(
        name,
        contextStarts = listOfNotNull(
            episodeMatch?.range?.first,
            seasonMatch?.range?.first,
            dateMatch?.range?.first,
        ),
    )
    // Prefer the last year-like token before release tags: in
    // "2012 2009 1080p" the title contains a year and 2009 is the
    // release year. The title cut still uses the first year token.
    val yearCandidates = yearRegex.findAll(name).filter { it.range.first > 0 }.toList()
    val yearBoundary = listOfNotNull(
        stopMatch?.range?.first,
        episodeMatch?.range?.first,
        seasonMatch?.range?.first,
        dateMatch?.range?.first,
    ).minOrNull()
    val yearMatch = yearCandidates
        .filter { yearBoundary == null || it.range.first < yearBoundary }
        .lastOrNull()
        ?: yearCandidates.firstOrNull()
    val firstYearMatch = yearCandidates.firstOrNull()
    val cut = listOfNotNull(
        episodeMatch?.range?.first,
        seasonMatch?.range?.first,
        dateMatch?.range?.first,
        animeMatch?.range?.first,
        firstYearMatch?.range?.first,
        stopMatch?.range?.first,
    ).filter { it > 0 }.minOrNull() ?: name.length
    val title = name.substring(0, cut)
        .replace(Regex("[._]+"), " ")
        .replace(Regex("[\\[\\](){}]"), " ")
        .replace(Regex("\\s+-\\s*$"), "")
        .replace(Regex("\\s+"), " ")
        .trim(' ', '-')
    // Single-character titles exist; only reject when nothing else in
    // the name corroborates it (no year/episode/tag followed the title).
    if (title.isEmpty() || (title.length < 2 && cut >= name.length)) return null
    val season = episodeMatch?.groupValues?.get(1)?.toIntOrNull()
        ?: seasonMatch?.let { (it.groupValues[1].ifBlank { it.groupValues[2] }).toIntOrNull() }
        // Daily-show season is the air year (TMDB convention); episode stays
        // null, so cloud-as-source never guesses an episode for it, but the
        // title/year/type match the series for posters and fix-match.
        ?: dateMatch?.groupValues?.get(1)?.toIntOrNull()
        ?: animeMatch?.let { 1 }
    val episode = episodeMatch?.groupValues?.get(2)?.toIntOrNull()
        ?: animeMatch?.groupValues?.get(1)?.toIntOrNull()
    val episodeEnd = episodeMatch?.let { match ->
        (match.groupValues.getOrNull(3)?.takeIf { it.isNotEmpty() }
            ?: match.groupValues.getOrNull(4)?.takeIf { it.isNotEmpty() })
            ?.toIntOrNull()
    }?.takeIf { end -> episode != null && end > episode && end - episode <= 10 }
    // A bare generic filename ("movie.mkv", "video.mp4") carries no title;
    // returning null lets the folder parse stand in instead of matching a
    // film literally called "Movie". A year/episode corroborates a real
    // title ("Video 2024"), so only the uncorroborated form is rejected.
    if (title.lowercase() in genericFileTitles &&
        yearMatch == null && episodeMatch == null && seasonMatch == null &&
        dateMatch == null && animeMatch == null
    ) {
        return null
    }
    return CloudParsedTitle(
        title = title,
        year = yearMatch?.value?.toIntOrNull(),
        season = season,
        episode = episode,
        isSeries = season != null || episode != null,
        episodeEnd = episodeEnd,
    )
}

private val genericFileTitles = setOf("movie", "video", "film", "index", "main", "feature", "untitled")

/**
 * Strips leading release/group tags. Bracket tags ("[HorribleSubs]",
 * "[1080p]") are always tags; parenthesised ones only when they look like
 * tags (contain a letter, or are a bare year) — "(500) Days of Summer"
 * keeps its title.
 */
private fun stripLeadingTags(name: String): String {
    var rest = name
    while (true) {
        val bracket = leadingBracketTagRegex.find(rest)
        if (bracket != null) {
            rest = rest.substring(bracket.range.last + 1)
            continue
        }
        val paren = leadingParenTagRegex.find(rest) ?: break
        val content = paren.groupValues[1].trim()
        val looksLikeTag = content.any { it.isLetter() } ||
            (content.toIntOrNull() ?: 0) in 1920..2049
        if (!looksLikeTag) break
        rest = rest.substring(paren.range.last + 1)
    }
    return rest
}

private val ambiguousStopWords = setOf("complete", "extended", "proper", "multi")

/**
 * First release-tag stop token. Words that are also ordinary title words
 * ("A Complete Unknown", "Extended Family") only count as tags once a
 * year/episode/season/date or an unambiguous release token precedes them;
 * "Show S01 Complete" and "Movie 2024 Complete" still stop there.
 */
private fun findStopMatch(name: String, contextStarts: List<Int>): MatchResult? {
    val yearStarts = yearRegex.findAll(name).map { it.range.first }
    for (match in stopRegex.findAll(name)) {
        val token = match.value.lowercase().replace(Regex("[ ._-]"), "")
        if (token !in ambiguousStopWords) {
            // An unambiguous token past the title start ends the title; one
            // at position 0 is a leading tag and gives no context either.
            if (match.range.first > 0) return match
            continue
        }
        val precededByContext =
            contextStarts.any { it < match.range.first } ||
            yearStarts.any { it in 1 until match.range.first }
        if (precededByContext) return match
    }
    return null
}

private const val ParseCacheLimit = 4096
private val parseCacheLock = SynchronizedObject()
// Insertion-ordered; hits re-insert at the tail, so eviction drops the
// least-recently-used quarter instead of clearing everything (a
// >4,096-file library previously reparsed thousands of names per scan).
private val parseCache = LinkedHashMap<String, Result<CloudParsedTitle?>>()

internal fun parseCloudTitleCached(rawName: String): CloudParsedTitle? {
    synchronized(parseCacheLock) {
        parseCache.remove(rawName)?.also { parseCache[rawName] = it }
    }?.let { return it.getOrNull() }
    val parsed = parseCloudTitle(rawName)
    synchronized(parseCacheLock) {
        if (parseCache.size >= ParseCacheLimit) {
            val evictCount = ParseCacheLimit / 4
            val iterator = parseCache.keys.iterator()
            var evicted = 0
            while (evicted < evictCount && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
                evicted++
            }
        }
        parseCache[rawName] = Result.success(parsed)
    }
    return parsed
}

/**
 * Canonical form for title comparison and lookup keys: lowercased,
 * Latin diacritics folded ("Amélie" -> "amelie", "Léon" -> "leon"),
 * "&" spelled out, punctuation collapsed to single spaces, and a
 * leading article dropped ("The Matrix" -> "matrix"; a title that is
 * only an article keeps it). Common code has no Normalizer, so Latin
 * letters fold by table and stray combining marks are dropped; other
 * scripts pass through lowercased.
 */
internal fun normalizeCloudTitle(title: String): String {
    val folded = foldCloudDiacritics(title.lowercase().replace("&", " and "))
    val spaced = folded.map { char -> if (char.isLetterOrDigit()) char else ' ' }
        .joinToString("")
        .replace(Regex("\\s+"), " ")
        .trim()
    val article = listOf("the ", "a ", "an ").firstOrNull { spaced.startsWith(it) }
    return if (article != null && spaced.length > article.length) {
        spaced.removePrefix(article).trim()
    } else {
        spaced
    }
}

private fun foldCloudDiacritics(value: String): String {
    if (value.all { it.code < 128 }) return value
    return buildString(value.length) {
        for (char in value) {
            when (char) {
                in 'à'..'å', 'ā', 'ă', 'ą', 'ǎ', 'ȁ', 'ȃ', 'ạ', 'ả', 'ấ', 'ầ', 'ẩ', 'ẫ', 'ậ', 'ắ', 'ằ', 'ẳ', 'ẵ', 'ặ' -> append('a')
                'æ', 'ǽ' -> append("ae")
                'ç', 'ć', 'ĉ', 'ċ', 'č' -> append('c')
                'ď', 'đ', 'ð' -> append('d')
                in 'è'..'ë', 'ē', 'ĕ', 'ė', 'ę', 'ě', 'ȅ', 'ȇ', 'ẹ', 'ẻ', 'ẽ', 'ế', 'ề', 'ể', 'ễ', 'ệ' -> append('e')
                'ĝ', 'ğ', 'ġ', 'ģ' -> append('g')
                'ĥ', 'ħ' -> append('h')
                in 'ì'..'ï', 'ĩ', 'ī', 'ĭ', 'į', 'ı', 'ǐ', 'ȉ', 'ȋ', 'ị', 'ỉ' -> append('i')
                'ĵ' -> append('j')
                'ķ' -> append('k')
                'ĺ', 'ļ', 'ľ', 'ŀ', 'ł' -> append('l')
                'ñ', 'ń', 'ņ', 'ň' -> append('n')
                in 'ò'..'ö', 'ø', 'ō', 'ŏ', 'ő', 'ǒ', 'ȍ', 'ȏ', 'ọ', 'ỏ', 'ố', 'ồ', 'ổ', 'ỗ', 'ộ', 'ớ', 'ờ', 'ở', 'ỡ', 'ợ' -> append('o')
                'œ' -> append("oe")
                'ŕ', 'ŗ', 'ř', 'ȑ', 'ȓ' -> append('r')
                'ś', 'ŝ', 'ş', 'š', 'ș' -> append('s')
                'ß' -> append("ss")
                'ţ', 'ť', 'ŧ', 'ț' -> append('t')
                'þ' -> append("th")
                in 'ù'..'ü', 'ũ', 'ū', 'ŭ', 'ů', 'ű', 'ų', 'ǔ', 'ȕ', 'ȗ', 'ụ', 'ủ', 'ứ', 'ừ', 'ử', 'ữ', 'ự' -> append('u')
                'ý', 'ÿ', 'ŷ' -> append('y')
                'ź', 'ż', 'ž' -> append('z')
                else -> {
                    // Drop combining marks from decomposed input
                    // ("Ame\u0301lie"); keep everything else.
                    if (char.category != CharCategory.NON_SPACING_MARK &&
                        char.category != CharCategory.COMBINING_SPACING_MARK &&
                        char.category != CharCategory.ENCLOSING_MARK
                    ) append(char)
                }
            }
        }
    }
}
