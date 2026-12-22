package com.nuvio.app.features.streams

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

private const val MAX_STREAMS_PER_ADDON = 500

// Display text from an untrusted addon is capped at parse time so a
// pathological name/description cannot produce giant cards or expensive
// text layout. URLs/hashes are never capped (signed URLs can be long).
private const val MAX_DISPLAY_TEXT_LENGTH = 512
private const val MAX_STRING_LIST_ENTRIES = 100
private const val MAX_SUBTITLES_PER_STREAM = 50
private const val MAX_HEADER_ENTRIES = 32
private const val MAX_HEADER_NAME_LENGTH = 128
// Header values / subtitle URLs can carry signed tokens; cap generously.
private const val MAX_HEADER_VALUE_LENGTH = 8192
private const val MAX_LIST_ENTRY_LENGTH = 2048

object StreamParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parse(
        payload: String,
        addonName: String,
        addonId: String,
        addonLogo: String? = null,
    ): List<StreamItem> {
        // A non-object root used to throw away the whole addon response.
        val root = json.parseToJsonElement(payload) as? JsonObject ?: return emptyList()
        val streamsArray = root["streams"] as? JsonArray ?: return emptyList()
        // Cap per-addon streams: a pathological addon returning thousands
        // would flow into every O(n) presentation/ranking pass.
        return streamsArray.take(MAX_STREAMS_PER_ADDON).mapNotNull { element ->
            // One malformed stream must not kill the addon's whole result set.
            runCatching { parseStream(element, addonName, addonId, addonLogo) }.getOrNull()
        }
    }

    private fun parseStream(
        element: kotlinx.serialization.json.JsonElement,
        addonName: String,
        addonId: String,
        addonLogo: String?,
    ): StreamItem? {
        val obj = element as? JsonObject ?: return null
        val url = obj.string("url")
        val infoHash = obj.string("infoHash")
        val externalUrl = obj.string("externalUrl")
        val ytId = obj.string("ytId")?.trim()?.takeIf { it.isNotEmpty() }
        val clientResolve = obj.objectValue("clientResolve")?.toClientResolve()
        val nzbUrl = obj.string("nzbUrl")?.trim()?.takeIf { it.isNotEmpty() }

        // Must have at least one source or external target.
        if (url == null && infoHash == null && externalUrl == null && ytId == null && clientResolve == null && nzbUrl == null) {
            return null
        }

        val hintsObj = obj["behaviorHints"] as? JsonObject
        val proxyHeaders = hintsObj
            ?.objectValue("proxyHeaders")
            ?.toProxyHeaders()
        return StreamItem(
            name = obj.displayString("name"),
            title = obj.displayString("title"),
            description = obj.displayString("description") ?: obj.displayString("title"),
            url = url,
            infoHash = infoHash,
            fileIdx = obj.int("fileIdx"),
            externalUrl = externalUrl,
            ytId = ytId,
            sources = obj.stringList("sources"),
            addonName = addonName,
            addonId = addonId,
            addonLogo = addonLogo,
            streamType = normalizeStreamType(obj.string("type")),
            clientResolve = clientResolve,
            externalSubtitles = obj.subtitles(),
            nzbUrl = nzbUrl,
            nzbServers = obj.stringList("servers"),
            fileMustInclude = obj.string("fileMustInclude"),
            behaviorHints = StreamBehaviorHints(
                bingeGroup = hintsObj?.displayString("bingeGroup"),
                notWebReady = (hintsObj?.boolean("notWebReady") ?: false) || proxyHeaders != null,
                videoHash = hintsObj?.string("videoHash"),
                videoSize = hintsObj?.long("videoSize"),
                filename = hintsObj?.displayString("filename"),
                proxyHeaders = proxyHeaders,
                clearKeys = hintsObj?.get("clearKeys").toStreamClearKeys(),
            ),
        )
    }

    private fun JsonObject.subtitles(): List<StreamSubtitle> =
        (this["subtitles"] as? JsonArray)?.take(MAX_SUBTITLES_PER_STREAM)?.mapNotNull { element ->
            val subtitle = element as? JsonObject ?: return@mapNotNull null
            val url = subtitle.subtitleText("url") ?: return@mapNotNull null
            StreamSubtitle(
                url = url.take(MAX_HEADER_VALUE_LENGTH),
                language = (subtitle.subtitleText("lang") ?: subtitle.subtitleText("language") ?: "und")
                    .take(MAX_DISPLAY_TEXT_LENGTH),
                name = (subtitle.subtitleText("label") ?: subtitle.subtitleText("name"))
                    ?.take(MAX_DISPLAY_TEXT_LENGTH),
            )
        }.orEmpty()

    private fun JsonObject.subtitleText(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }
            ?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)

    // Safe accessors: `jsonPrimitive` throws when the value is an
    // object/array, which used to fail the addon's entire response.
    private fun JsonObject.string(name: String): String? =
        // Non-string primitives ("url": 123) are not URLs/hashes.
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.displayString(name: String): String? =
        string(name)?.take(MAX_DISPLAY_TEXT_LENGTH)

    private fun JsonObject.int(name: String): Int? =
        (this[name] as? JsonPrimitive)?.let { primitive ->
            primitive.intOrNull ?: primitive.contentOrNull?.toIntOrNull()
        }

    private fun JsonObject.long(name: String): Long? =
        (this[name] as? JsonPrimitive)?.let { primitive ->
            primitive.longOrNull ?: primitive.contentOrNull?.toLongOrNull()
        }

    private fun JsonObject.boolean(name: String): Boolean? =
        (this[name] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.objectValue(name: String): JsonObject? =
        this[name] as? JsonObject

    private fun JsonObject.stringList(name: String): List<String> =
        (this[name] as? JsonArray)
            ?.take(MAX_STRING_LIST_ENTRIES)
            ?.mapNotNull {
                (it as? JsonPrimitive)?.takeIf { primitive -> primitive.isString }
                    ?.contentOrNull?.takeIf(String::isNotBlank)?.take(MAX_LIST_ENTRY_LENGTH)
            }
            .orEmpty()

    private fun JsonObject.intList(name: String): List<Int> =
        (this[name] as? JsonArray)
            ?.take(MAX_STRING_LIST_ENTRIES)
            ?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }
            .orEmpty()

    private fun JsonObject.stringMap(): Map<String, String> =
        entries.take(MAX_HEADER_ENTRIES).mapNotNull { (key, value) ->
            (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?.let { key.take(MAX_HEADER_NAME_LENGTH) to it.take(MAX_HEADER_VALUE_LENGTH) }
        }.toMap()

    private fun JsonObject.toProxyHeaders(): StreamProxyHeaders? {
        val requestHeaders = objectValue("request")?.stringMap().orEmpty().takeIf { it.isNotEmpty() }
        val responseHeaders = objectValue("response")?.stringMap().orEmpty().takeIf { it.isNotEmpty() }
        if (requestHeaders == null && responseHeaders == null) {
            return null
        }
        return StreamProxyHeaders(
            request = requestHeaders,
            response = responseHeaders,
        )
    }

    private fun JsonObject.toClientResolve(): StreamClientResolve =
        StreamClientResolve(
            type = string("type"),
            infoHash = string("infoHash"),
            fileIdx = int("fileIdx"),
            magnetUri = string("magnetUri"),
            sources = stringList("sources"),
            torrentName = displayString("torrentName"),
            filename = displayString("filename"),
            mediaType = string("mediaType"),
            mediaId = string("mediaId"),
            mediaOnlyId = string("mediaOnlyId"),
            title = displayString("title"),
            season = int("season"),
            episode = int("episode"),
            service = string("service"),
            serviceIndex = int("serviceIndex"),
            serviceExtension = string("serviceExtension"),
            isCached = boolean("isCached"),
            stream = objectValue("stream")?.toClientResolveStream(),
        )

    private fun JsonObject.toClientResolveStream(): StreamClientResolveStream =
        StreamClientResolveStream(
            raw = objectValue("raw")?.toClientResolveRaw(),
        )

    private fun JsonObject.toClientResolveRaw(): StreamClientResolveRaw =
        StreamClientResolveRaw(
            torrentName = displayString("torrentName"),
            filename = displayString("filename"),
            size = long("size"),
            folderSize = long("folderSize"),
            tracker = string("tracker"),
            indexer = string("indexer"),
            network = string("network"),
            parsed = objectValue("parsed")?.toClientResolveParsed(),
        )

    private fun JsonObject.toClientResolveParsed(): StreamClientResolveParsed =
        StreamClientResolveParsed(
            rawTitle = displayString("raw_title"),
            parsedTitle = displayString("parsed_title"),
            year = int("year"),
            resolution = string("resolution"),
            seasons = intList("seasons"),
            episodes = intList("episodes"),
            quality = string("quality"),
            hdr = stringList("hdr"),
            codec = string("codec"),
            audio = stringList("audio"),
            channels = stringList("channels"),
            languages = stringList("languages"),
            group = string("group"),
            network = string("network"),
            edition = string("edition"),
            duration = long("duration"),
            bitDepth = string("bit_depth"),
            extended = boolean("extended"),
            theatrical = boolean("theatrical"),
            remastered = boolean("remastered"),
            unrated = boolean("unrated"),
        )
}
