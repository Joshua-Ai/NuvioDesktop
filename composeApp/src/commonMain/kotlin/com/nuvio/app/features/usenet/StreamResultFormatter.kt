package com.nuvio.app.features.usenet

import com.nuvio.app.features.debrid.DebridSettings
import com.nuvio.app.features.debrid.DebridStreamTemplateEngine

/**
 * Names and describes a built-in Usenet or media server result with the stream formatter's
 * templates, from the values [UsenetResultValues] and the server equivalent build. The name is
 * one line; the description keeps its lines. Either is blank when its template renders nothing,
 * and the result then keeps its usual text.
 */
internal object StreamResultFormatter {
    private val engine = DebridStreamTemplateEngine()
    private val whitespace = Regex("\\s+")

    fun render(settings: DebridSettings, values: Map<String, Any?>): Pair<String, String> {
        val name = engine.render(settings.streamNameTemplate, values)
            .lineSequence()
            .joinToString(" ") { it.trim() }
            .replace(whitespace, " ")
            .trim()
        val description = engine.render(settings.streamDescriptionTemplate, values)
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .trim()
        return name to description
    }

    /** The flag a language shows as, as a debrid result's languages do. */
    fun languageEmoji(language: String): String =
        when (language.lowercase()) {
            "en", "eng", "english" -> "GB"
            "hi", "hin", "hindi" -> "IN"
            "ml", "mal", "malayalam" -> "IN"
            "ta", "tam", "tamil" -> "IN"
            "te", "tel", "telugu" -> "IN"
            "ja", "jpn", "japanese" -> "JP"
            "ko", "kor", "korean" -> "KR"
            "fr", "fre", "fra", "french" -> "FR"
            "es", "spa", "spanish" -> "ES"
            "de", "ger", "deu", "german" -> "DE"
            "it", "ita", "italian" -> "IT"
            "multi" -> "Multi"
            else -> language
        }
}
