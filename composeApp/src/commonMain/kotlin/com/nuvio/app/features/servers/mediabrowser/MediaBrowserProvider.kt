package com.nuvio.app.features.servers.mediabrowser

import com.nuvio.app.features.servers.ServerCandidate
import com.nuvio.app.features.servers.ServerCapability
import com.nuvio.app.features.servers.ServerDownload
import com.nuvio.app.features.servers.ServerEpisode
import com.nuvio.app.features.servers.ServerException
import com.nuvio.app.features.servers.ServerFailure
import com.nuvio.app.features.servers.ServerIndexEntry
import com.nuvio.app.features.servers.ServerItemDetails
import com.nuvio.app.features.servers.ServerLibrary
import com.nuvio.app.features.servers.ServerMediaKind
import com.nuvio.app.features.servers.ServerPage
import com.nuvio.app.features.servers.ServerPlayMethod
import com.nuvio.app.features.servers.ServerPlaybackEvent
import com.nuvio.app.features.servers.ServerPlaybackEventType
import com.nuvio.app.features.servers.ServerPlaybackRequest
import com.nuvio.app.features.servers.ServerPlaybackSession
import com.nuvio.app.features.servers.ServerPlaybackTarget
import com.nuvio.app.features.servers.ServerDirectPlayProfile
import com.nuvio.app.features.servers.ServerPlayerCapabilities
import com.nuvio.app.features.servers.ServerProvider
import com.nuvio.app.features.servers.ServerSession
import com.nuvio.app.features.servers.ServerSignIn
import com.nuvio.app.features.servers.ServerTitle
import com.nuvio.app.features.servers.ServerTitleQuery
import com.nuvio.app.features.servers.verifiedTitleMatches
import com.nuvio.app.features.servers.ServerTrack
import com.nuvio.app.features.streams.StreamSubtitle
import io.ktor.client.HttpClient
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.URLProtocol
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.encodeURLParameter
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.DeserializationStrategy

internal data class Endpoint(
    val path: String,
    val query: Map<String, String> = emptyMap(),
)

internal abstract class MediaBrowserProvider(
    authorizationHeader: String,
    private val apiPath: String,
    http: HttpClient,
) : ServerProvider {
    override val capabilities: Set<ServerCapability> = ServerCapability.entries.toSet()

    private val client = MediaBrowserClient(authorizationHeader, http)
    private val lock = SynchronizedObject()
    private val aioStreamsServers = mutableMapOf<String, Pair<Long, Boolean>>()
    private val libraryGenres = mutableMapOf<String, String>()

    protected abstract fun viewsEndpoint(userId: String): Endpoint

    protected abstract fun itemsEndpoint(userId: String): Endpoint

    protected abstract fun itemEndpoint(userId: String, itemId: String): Endpoint

    protected abstract fun resumeEndpoint(userId: String): Endpoint

    protected abstract fun playedEndpoint(userId: String, itemId: String): Endpoint

    protected abstract fun downloadEndpoint(itemId: String, mediaSourceId: String?): Endpoint

    internal open fun isSupported(info: PublicInfo): Boolean = isSupportedVersion(info.version)

    override suspend fun signIn(address: String, username: String, password: String): ServerSignIn {
        val normalized = normalizeServerAddress(address, apiPath) ?: throw ServerException(ServerFailure.NOT_FOUND)
        val (baseUrl, info) = publicInfo(normalized)
        if (!isSupported(info)) throw ServerException(ServerFailure.UNSUPPORTED)
        val response = client.execute(
            method = HttpMethod.Post,
            baseUrl = baseUrl + apiPath,
            path = "/Users/AuthenticateByName",
            token = null,
            body = client.json.encodeToString(AuthRequest.serializer(), AuthRequest(username, password)),
        )
        val result = client.json.decodeFromString(AuthResult.serializer(), response.body)
        val user = result.user ?: throw ServerException(ServerFailure.AUTH_REQUIRED)
        val token = result.accessToken?.takeIf { it.isNotBlank() } ?: throw ServerException(ServerFailure.AUTH_REQUIRED)
        val serverId = result.serverId ?: info.id ?: throw ServerException(ServerFailure.FAILED)
        return ServerSignIn(
            address = baseUrl,
            serverName = info.serverName?.takeIf { it.isNotBlank() } ?: Url(baseUrl).host,
            serverId = serverId,
            userId = user.id,
            userName = user.name ?: username,
            token = token,
        )
    }

    private suspend fun publicInfo(baseUrl: String): Pair<String, PublicInfo> {
        val path = "/System/Info/Public"
        val response = client.execute(HttpMethod.Get, baseUrl + apiPath, path, token = null, allowRedirect = true)
        if (response.status in 300..399) {
            // The address found here is where the password is POSTed next, so a
            // redirect may only move within the host the user typed (a proxy
            // path or http->https upgrade), never to another host or down to
            // http. Relative Locations resolve against the typed origin.
            val origin = runCatching { Url(baseUrl) }.getOrNull() ?: throw ServerException(ServerFailure.FAILED)
            val location = response.location?.trim()?.takeIf { it.isNotEmpty() }
                ?: throw ServerException(ServerFailure.FAILED)
            // Ktor's Url has no hostWithPort; rebuild the authority,
            // bracketing IPv6 hosts and keeping a non-default port
            // (e.g. Jellyfin on :8096) so the relative redirect stays
            // on the typed origin.
            val originAuthority = buildString {
                append(origin.protocol.name).append("://")
                append(
                    if (origin.host.contains(':') && !origin.host.startsWith("[")) {
                        "[${origin.host}]"
                    } else {
                        origin.host
                    },
                )
                if (origin.specifiedPort != 0 &&
                    origin.specifiedPort != origin.protocol.defaultPort
                ) {
                    append(':').append(origin.specifiedPort)
                }
            }
            val candidate = when {
                location.startsWith("http://", ignoreCase = true) ||
                    location.startsWith("https://", ignoreCase = true) ->
                    location.substringBefore(apiPath + path).substringBefore(path)
                location.startsWith("/") && !location.startsWith("//") ->
                    originAuthority +
                        location.substringBefore(apiPath + path).substringBefore(path)
                else -> throw ServerException(ServerFailure.FAILED)
            }
            val redirected = normalizeServerAddress(candidate, apiPath)
                ?.takeIf { it != baseUrl }
                ?: throw ServerException(ServerFailure.FAILED)
            val target = runCatching { Url(redirected) }.getOrNull() ?: throw ServerException(ServerFailure.FAILED)
            if (!target.host.equals(origin.host, ignoreCase = true) ||
                (origin.protocol == URLProtocol.HTTPS && target.protocol == URLProtocol.HTTP)
            ) {
                throw ServerException(ServerFailure.FAILED)
            }
            val retried = client.execute(HttpMethod.Get, redirected + apiPath, path, token = null)
            return redirected to client.json.decodeFromString(PublicInfo.serializer(), retried.body)
        }
        return baseUrl to client.json.decodeFromString(PublicInfo.serializer(), response.body)
    }

    override suspend fun signOut(session: ServerSession) {
        client.execute(HttpMethod.Post, session.apiRoot, "/Sessions/Logout", session.token)
    }

    override suspend fun libraries(session: ServerSession): List<ServerLibrary> =
        get(session, viewsEndpoint(session.userId), ItemsResult.serializer())
            .items
            .mapNotNull { view ->
                val kind = libraryKind(view.collectionType, view.type) ?: return@mapNotNull null
                ServerLibrary(id = view.id, name = view.name.orEmpty(), kind = kind)
            }

    override suspend fun libraryPage(
        session: ServerSession,
        library: ServerLibrary,
        start: Int,
        limit: Int,
    ): ServerPage<ServerTitle> {
        val key = "${session.connection.id}:${session.connection.remoteUserId}:${library.id}"
        val known = synchronized(lock) { libraryGenres[key] }
        val boundedStart = start.coerceAtLeast(0)
        val boundedLimit = limit.coerceIn(1, MAX_PAGE_SIZE)
        var result = libraryItems(session, library, boundedStart, boundedLimit, known)
        if (result.items.isEmpty() && boundedStart == 0 && known == null && library.kind != ServerMediaKind.COLLECTION) {
            val genre = firstGenre(session, library).orEmpty()
            synchronized(lock) { libraryGenres[key] = genre }
            if (genre.isNotEmpty()) result = libraryItems(session, library, boundedStart, boundedLimit, genre)
        }
        val mapper = mapper(session)
        return ServerPage(result.items.mapNotNull(mapper::title), result.totalRecordCount)
    }

    private suspend fun libraryItems(
        session: ServerSession,
        library: ServerLibrary,
        start: Int,
        limit: Int,
        genreId: String?,
    ): ItemsResult = get(
        session,
        itemsEndpoint(session.userId),
        ItemsResult.serializer(),
        itemQuery(library) + mapOf(
            "genreIds" to genreId?.takeIf { it.isNotEmpty() },
            "sortBy" to if (library.kind == ServerMediaKind.COLLECTION) "SortName" else "DateCreated,SortName",
            "sortOrder" to if (library.kind == ServerMediaKind.COLLECTION) "Ascending" else "Descending",
            "startIndex" to start.toString(),
            "limit" to limit.toString(),
            "enableTotalRecordCount" to (start == 0).toString(),
        ),
    )

    private suspend fun firstGenre(session: ServerSession, library: ServerLibrary): String? =
        get(
            session,
            Endpoint("/Genres"),
            ItemsResult.serializer(),
            mapOf("parentId" to library.id, "userId" to session.userId, "limit" to "1"),
        ).items.firstOrNull()?.id

    override suspend fun collectionPage(
        session: ServerSession,
        collectionId: String,
        start: Int,
        limit: Int,
    ): ServerPage<ServerTitle> {
        val result = get(
            session,
            itemsEndpoint(session.userId),
            ItemsResult.serializer(),
            mapOf(
                "parentId" to collectionId,
                "fields" to LIST_FIELDS,
                "imageTypeLimit" to "1",
                "enableImageTypes" to "Primary,Backdrop,Logo",
                "startIndex" to start.coerceAtLeast(0).toString(),
                "limit" to limit.coerceIn(1, MAX_PAGE_SIZE).toString(),
                "enableTotalRecordCount" to "true",
            ),
        )
        return ServerPage(result.items.mapNotNull(mapper(session)::title), result.totalRecordCount)
    }

    override suspend fun search(
        session: ServerSession,
        kind: ServerMediaKind,
        libraries: List<ServerLibrary>,
        query: String,
        limit: Int,
    ): List<ServerTitle> {
        val boundedLimit = limit.coerceIn(1, MAX_PAGE_SIZE)
        val scopes = if (isAioStreams(session)) listOf(null) else libraries
        val permits = Semaphore(MAX_SEARCH_LIBRARIES)
        val items = coroutineScope {
            scopes.map { library ->
                async {
                    permits.withPermit {
                    get(
                        session,
                        itemsEndpoint(session.userId),
                        ItemsResult.serializer(),
                        mapOf(
                            "parentId" to library?.id,
                            "recursive" to "true",
                            "includeItemTypes" to kind.itemType(),
                            "searchTerm" to query,
                            "limit" to boundedLimit.toString(),
                            "fields" to LIST_FIELDS,
                            "imageTypeLimit" to "1",
                            "enableImageTypes" to "Primary,Backdrop,Logo",
                        ),
                    ).items
                    }
                }
            }.awaitAll().flatten()
        }
        return items.mapNotNull(mapper(session)::title).distinctBy { it.preview.id }.take(boundedLimit)
    }

    private suspend fun isAioStreams(session: ServerSession): Boolean {
        val key = session.apiRoot + "|" + session.connection.remoteUserId
        synchronized(lock) { aioStreamsServers[key] }
            ?.takeIf { (atMs, detected) -> detected || kotlin.time.Clock.System.now().toEpochMilliseconds() - atMs < AIO_FAILURE_TTL_MS }
            ?.let { return it.second }
        val detected = try {
            publicInfo(session.connection.address).second.aioStreams != null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Cache the failure briefly so a down server is not re-probed
            // on every search, but a transient failure does not stick.
            synchronized(lock) {
                aioStreamsServers[key] = kotlin.time.Clock.System.now().toEpochMilliseconds() to false
            }
            return false
        }
        synchronized(lock) { aioStreamsServers[key] = kotlin.time.Clock.System.now().toEpochMilliseconds() to detected }
        return detected
    }

    override suspend fun resumeItems(session: ServerSession, limit: Int): List<ServerTitle> {
        val result = get(
            session,
            resumeEndpoint(session.userId),
            ItemsResult.serializer(),
            mapOf(
                "limit" to limit.coerceIn(1, MAX_PAGE_SIZE).toString(),
                "mediaTypes" to "Video",
                "fields" to LIST_FIELDS,
                "imageTypeLimit" to "1",
                "enableImageTypes" to "Primary,Backdrop,Logo,Thumb",
            ),
        )
        val libraries = session.connection.selectedLibraries
        return result.items
            .mapNotNull(mapper(session)::resumeTitle)
            .filter { title ->
                val kind = ServerMediaKind.fromContentType(title.preview.type)
                kind != null && libraries.any { it.holds(kind) }
            }
            .distinctBy { it.preview.id }
            .take(limit.coerceIn(1, MAX_PAGE_SIZE))
    }

    override suspend fun details(session: ServerSession, itemId: String): ServerItemDetails {
        val item = item(session, itemId, DETAIL_FIELDS)
        val episodes = if (item.mediaKind() == ServerMediaKind.SERIES) {
            // Page the episodes: one unbounded reply for a huge series hits
            // the response-size cap and fails the whole details load.
            val all = mutableListOf<BaseItem>()
            val seen = mutableSetOf<String>()
            while (all.size < MAX_EPISODES) {
                val page = get(
                    session,
                    Endpoint("/Shows/${pathSegment(itemId)}/Episodes"),
                    ItemsResult.serializer(),
                    mapOf(
                        "userId" to session.userId,
                        "fields" to "Overview,ProviderIds",
                        "enableUserData" to "true",
                        "startIndex" to all.size.toString(),
                        "limit" to EPISODE_PAGE_SIZE.toString(),
                    ),
                )
                val fresh = page.items.filter { seen.add(it.id) }
                all += fresh
                if (fresh.isEmpty() || page.items.size < EPISODE_PAGE_SIZE) break
            }
            all
        } else {
            emptyList()
        }
        val mapper = mapper(session)
        return ServerItemDetails(
            meta = mapper.details(item, episodes),
            externalIds = item.externalIds(),
            userStates = (if (episodes.isEmpty()) listOf(item) else episodes).mapNotNull(mapper::userState),
        )
    }

    override suspend fun candidates(session: ServerSession, itemId: String): List<ServerCandidate> =
        mapper(session).candidates(item(session, itemId, "MediaSources"))

    override suspend fun setPlayed(session: ServerSession, itemId: String, played: Boolean) {
        val endpoint = playedEndpoint(session.userId, itemId)
        client.execute(
            method = if (played) HttpMethod.Post else HttpMethod.Delete,
            baseUrl = session.apiRoot,
            path = endpoint.path,
            token = session.token,
            query = endpoint.query,
        )
    }

    override suspend fun externalIdIndex(
        session: ServerSession,
        library: ServerLibrary,
        start: Int,
        limit: Int,
    ): ServerPage<ServerIndexEntry> {
        val result = get(
            session,
            itemsEndpoint(session.userId),
            ItemsResult.serializer(),
            mapOf(
                "parentId" to library.id,
                "recursive" to "true",
                "includeItemTypes" to library.kind.itemType(),
                "fields" to "ProviderIds",
                "enableImages" to "false",
                "enableUserData" to "false",
                "startIndex" to start.coerceAtLeast(0).toString(),
                "limit" to limit.coerceIn(1, MAX_INDEX_PAGE_SIZE).toString(),
                "enableTotalRecordCount" to "true",
            ),
        )
        return ServerPage(
            items = result.items.map { ServerIndexEntry(itemId = it.id, ids = it.externalIds()) },
            totalCount = result.totalRecordCount,
        )
    }

    protected abstract fun titleLookupQuery(query: ServerTitleQuery): Map<String, String>?

    protected open fun titleRetryQuery(query: ServerTitleQuery): Map<String, String>? = null

    override suspend fun lookupTitle(
        session: ServerSession,
        library: ServerLibrary,
        query: ServerTitleQuery
    ): List<ServerIndexEntry>? {
        val filter = titleLookupQuery(query) ?: return null
        val found = titleEntries(session, library, filter)
        if (verifiedTitleMatches(found, query).isNotEmpty()) return found
        val retry = titleRetryQuery(query) ?: return found
        return found + titleEntries(session, library, retry)
    }

    private suspend fun titleEntries(
        session: ServerSession,
        library: ServerLibrary,
        filter: Map<String, String>
    ): List<ServerIndexEntry> {
        val result = get(
            session,
            itemsEndpoint(session.userId),
            ItemsResult.serializer(),
            mapOf(
                "parentId" to library.id,
                "recursive" to "true",
                "includeItemTypes" to library.kind.itemType(),
                "fields" to "ProviderIds,ProductionYear",
                "enableImages" to "false",
                "enableUserData" to "false",
                "limit" to TITLE_LOOKUP_LIMIT.toString()
            ) + filter
        )
        return result.items.map { ServerIndexEntry(itemId = it.id, ids = it.externalIds(), year = it.productionYear) }
    }

    override suspend fun findEpisode(
        session: ServerSession,
        seriesItemId: String,
        season: Int,
        episode: Int,
    ): ServerEpisode? {
        val matches = get(
            session,
            Endpoint("/Shows/${pathSegment(seriesItemId)}/Episodes"),
            ItemsResult.serializer(),
            mapOf(
                "userId" to session.userId,
                "season" to season.toString(),
                "fields" to "PremiereDate",
                "enableImages" to "false",
                "enableUserData" to "false",
            ),
        ).items.filter { item ->
            item.parentIndexNumber == season &&
                item.indexNumber == episode &&
                (item.indexNumberEnd == null || item.indexNumberEnd == episode) &&
                !item.isMissing
        }
        return matches.singleOrNull()?.let { ServerEpisode(itemId = it.id, premiereDate = it.premiereDate) }
    }

    override suspend fun preparePlayback(
        session: ServerSession,
        request: ServerPlaybackRequest,
    ): ServerPlaybackSession {
        val itemId = request.target.item.itemId
        val body = PlaybackInfoRequest(
            userId = session.userId,
            mediaSourceId = request.target.mediaSourceId,
            audioStreamIndex = request.audioStreamIndex,
            subtitleStreamIndex = request.subtitleStreamIndex,
            maxStreamingBitrate = maxStreamingBitrate(request.capabilities),
            enableDirectPlay = request.capabilities.allowDirectPlay,
            deviceProfile = deviceProfile(request.capabilities),
        )
        val response = client.execute(
            method = HttpMethod.Post,
            baseUrl = session.apiRoot,
            path = "/Items/${pathSegment(itemId)}/PlaybackInfo",
            token = session.token,
            query = mapOf(
                "userId" to session.userId,
                "mediaSourceId" to body.mediaSourceId,
                "audioStreamIndex" to body.audioStreamIndex?.toString(),
                "subtitleStreamIndex" to body.subtitleStreamIndex?.toString(),
                "maxStreamingBitrate" to body.maxStreamingBitrate.toString(),
                "enableDirectPlay" to body.enableDirectPlay.toString(),
            ),
            body = client.json.encodeToString(PlaybackInfoRequest.serializer(), body),
        )
        val info = client.json.decodeFromString(PlaybackInfoResult.serializer(), response.body)
        return playbackSession(session, request, info, client.deviceId)
    }

    override suspend fun download(session: ServerSession, target: ServerPlaybackTarget): ServerDownload {
        val endpoint = downloadEndpoint(target.item.itemId, target.mediaSourceId)
        return ServerDownload(
            url = buildUrl(session.apiRoot, endpoint.path, endpoint.query),
            headers = client.authorizationHeaders(session.token),
        )
    }

    internal fun playbackSession(
        session: ServerSession,
        request: ServerPlaybackRequest,
        info: PlaybackInfoResult,
        deviceId: String,
    ): ServerPlaybackSession {
        val itemId = request.target.item.itemId
        when (info.errorCode) {
            null -> Unit
            "NotAllowed" -> throw ServerException(ServerFailure.FORBIDDEN)
            else -> throw ServerException(ServerFailure.UNSUPPORTED, info.errorCode)
        }
        val requestedId = request.target.mediaSourceId
        val capped = request.capabilities.profile == ServerDirectPlayProfile.DESKTOP_MPV_CAPPED
        val source = if (requestedId != null) {
            // An explicit version that is gone must not silently play another.
            info.mediaSources.firstOrNull { it.id == requestedId && !it.isPlaceholder }
                ?: throw ServerException(ServerFailure.NOT_FOUND)
        } else if (capped) {
            // Prefer a version the capped profile can take as-is over a 4K/HDR
            // one that would have to convert.
            info.mediaSources.filter { !it.isPlaceholder }
                .minByOrNull { it.cappedPenalty() }
                ?: throw ServerException(ServerFailure.NOT_FOUND)
        } else {
            info.mediaSources.firstOrNull { !it.isPlaceholder }
                ?: throw ServerException(ServerFailure.NOT_FOUND)
        }
        // Defence in depth: if the server ignored the capped codec conditions
        // and still offers a 4K/HDR/over-bitrate file as direct play, refuse
        // it locally and take the conversion instead.
        val directAllowed = request.capabilities.allowDirectPlay && (!capped || source.fitsCapped())
        val (url, method) = when {
            source.supportsDirectPlay && directAllowed -> buildUrl(
                session.apiRoot,
                "/Videos/${pathSegment(itemId)}/stream",
                mapOf(
                    "static" to "true",
                    "mediaSourceId" to source.id,
                    "playSessionId" to info.playSessionId,
                    "deviceId" to deviceId,
                    "tag" to source.eTag,
                ),
            ) to ServerPlayMethod.DIRECT_PLAY

            source.transcodingUrl != null -> withApiKey(
                session,
                cappedTranscodeUrl(session.resolve(source.transcodingUrl), capped),
            ) to if (source.supportsDirectStream && directAllowed) {
                ServerPlayMethod.DIRECT_STREAM
            } else {
                ServerPlayMethod.TRANSCODE
            }

            else -> throw ServerException(ServerFailure.UNSUPPORTED)
        }
        val subtitles = source.mediaStreams
            .filter { it.type.equals("Subtitle", ignoreCase = true) && it.deliveryMethod.equals("External", ignoreCase = true) }
            .mapNotNull { stream ->
                val deliveryUrl = stream.deliveryUrl ?: return@mapNotNull null
                val subtitleUrl = session.resolve(deliveryUrl)
                StreamSubtitle(
                    url = subtitleUrl,
                    language = stream.language ?: "und",
                    name = stream.displayTitle,
                    headers = if (session.sameOrigin(subtitleUrl)) {
                        client.authorizationHeaders(session.token)
                    } else {
                        null
                    },
                )
            }
        return ServerPlaybackSession(
            target = request.target,
            mediaSourceId = source.id,
            url = url,
            headers = if (method == ServerPlayMethod.DIRECT_PLAY) {
                client.authorizationHeaders(session.token)
            } else {
                emptyMap()
            },
            subtitles = subtitles,
            playSessionId = info.playSessionId,
            playMethod = method,
            audioTracks = audioTracks(source, url, request.audioStreamIndex),
            burnInSubtitles = burnInSubtitles(source, url),
            transcodeReasons = transcodeReasons(url),
        )
    }

    private fun audioTracks(source: MediaSource, url: String, requestedIndex: Int?): List<ServerTrack> {
        val selected = queryValue(url, "AudioStreamIndex")?.toIntOrNull() ?: requestedIndex ?: source.defaultAudioStreamIndex
        return source.mediaStreams
            .filter { it.type.equals("Audio", ignoreCase = true) }
            .mapNotNull { it.track(selected) }
    }

    private fun burnInSubtitles(source: MediaSource, url: String): List<ServerTrack> {
        val selected = queryValue(url, "SubtitleStreamIndex")?.toIntOrNull()
        return source.mediaStreams
            .filter { it.type.equals("Subtitle", ignoreCase = true) && it.deliveryMethod.equals("Encode", ignoreCase = true) }
            .mapNotNull { it.track(selected) }
    }

    private fun MediaStream.track(selected: Int?): ServerTrack? {
        val index = index ?: return null
        return ServerTrack(
            index = index,
            label = displayTitle ?: language ?: index.toString(),
            language = language,
            selected = index == selected,
        )
    }

    private fun transcodeReasons(url: String): List<String> =
        queryValue(url, "TranscodeReasons")
            ?.decodeURLQueryComponent()
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()

    override suspend fun report(
        session: ServerSession,
        playback: ServerPlaybackSession,
        event: ServerPlaybackEvent,
    ) {
        if (event.type == ServerPlaybackEventType.TEARDOWN) {
            // Private viewing: end the server encoding without reporting a
            // position (a STOP at 0 or at the end would move the resume point).
            runCatching {
                client.execute(
                    method = HttpMethod.Delete,
                    baseUrl = session.apiRoot,
                    path = "/Videos/ActiveEncodings",
                    token = session.token,
                    query = mapOf(
                        "deviceId" to client.deviceId,
                        "playSessionId" to playback.playSessionId,
                    ),
                )
            }
            return
        }
        val path = when (event.type) {
            ServerPlaybackEventType.START -> "/Sessions/Playing"
            ServerPlaybackEventType.STOP -> "/Sessions/Playing/Stopped"
            else -> "/Sessions/Playing/Progress"
        }
        val report = PlaybackReport(
            itemId = playback.target.item.itemId,
            mediaSourceId = playback.mediaSourceId,
            playSessionId = playback.playSessionId,
            positionTicks = event.positionMs.coerceAtLeast(0L) * TICKS_PER_MS,
            isPaused = event.isPaused,
            playMethod = playback.playMethod.wireName,
            eventName = when (event.type) {
                ServerPlaybackEventType.PAUSE -> "Pause"
                ServerPlaybackEventType.RESUME -> "Unpause"
                ServerPlaybackEventType.PROGRESS -> "TimeUpdate"
                else -> null
            },
        )
        client.execute(
            method = HttpMethod.Post,
            baseUrl = session.apiRoot,
            path = path,
            token = session.token,
            body = client.json.encodeToString(PlaybackReport.serializer(), report),
        )
    }

    internal fun isSupportedVersion(version: String?): Boolean {
        val actual = version?.split('.')?.map { it.takeWhile(Char::isDigit).toIntOrNull() } ?: return false
        if (actual.firstOrNull() == null) return false
        for ((index, minimum) in minimumVersion.split('.').map(String::toInt).withIndex()) {
            val part = actual.getOrNull(index) ?: 0
            if (part != minimum) return part > minimum
        }
        return true
    }

    private suspend fun item(session: ServerSession, itemId: String, fields: String): BaseItem =
        get(session, itemEndpoint(session.userId, itemId), BaseItem.serializer(), mapOf("fields" to fields))

    private suspend fun <T> get(
        session: ServerSession,
        endpoint: Endpoint,
        deserializer: DeserializationStrategy<T>,
        query: Map<String, String?> = emptyMap(),
    ): T = client.get(session.apiRoot, endpoint.path, deserializer, session.token, endpoint.query + query)

    private fun mapper(session: ServerSession) = MediaBrowserMapper(session.apiRoot, session.connection.id)

    private fun itemQuery(library: ServerLibrary): Map<String, String?> = mapOf(
        "parentId" to library.id,
        "recursive" to (library.kind != ServerMediaKind.COLLECTION).toString(),
        "includeItemTypes" to library.kind.itemType().takeUnless { library.kind == ServerMediaKind.COLLECTION },
        "fields" to LIST_FIELDS,
        "imageTypeLimit" to "1",
        "enableImageTypes" to "Primary,Backdrop,Logo",
    )

    private val ServerSession.userId: String
        get() = connection.remoteUserId

    private val ServerSession.apiRoot: String
        get() = connection.address + apiPath

    private fun ServerSession.resolve(serverUrl: String): String = when {
        serverUrl.startsWith("http://", ignoreCase = true) ||
            serverUrl.startsWith("https://", ignoreCase = true) -> serverUrl
        serverUrl.startsWith("//") -> Url(connection.address).protocol.name + ":" + serverUrl
        apiPath.isNotEmpty() && serverUrl.startsWith(apiPath, ignoreCase = true) ->
            connection.address + serverUrl
        serverUrl.startsWith("/") -> apiRoot + serverUrl
        else -> "$apiRoot/$serverUrl"
    }

    private fun ServerSession.sameOrigin(url: String): Boolean {
        val target = runCatching { Url(url.substringBefore('#')) }.getOrNull() ?: return false
        val origin = runCatching { Url(connection.address) }.getOrNull() ?: return false
        return target.protocol == origin.protocol &&
            target.host.equals(origin.host, ignoreCase = true) &&
            target.port == origin.port &&
            target.user.isNullOrEmpty() && target.password.isNullOrEmpty()
    }

    /** Lower is better for the capped profile: SDR <=1080p first, then lowest bitrate. */
    private fun MediaSource.cappedPenalty(): Long {
        val video = mediaStreams.firstOrNull { it.type.equals("Video", ignoreCase = true) }
        var penalty = 0L
        if ((video?.width ?: 0) > 1920 || (video?.height ?: 0) > 1080) penalty += 4_000_000_000L
        val range = video?.videoRangeType ?: video?.videoRange
        if (!range.isNullOrBlank() && !range.equals("SDR", ignoreCase = true)) penalty += 2_000_000_000L
        if (video?.codec?.lowercase() == "av1") penalty += 1_000_000_000L
        return penalty + (bitrate ?: video?.bitRate ?: 0L).coerceIn(0L, 999_999_999L)
    }

    private fun MediaSource.fitsCapped(): Boolean {
        val video = mediaStreams.firstOrNull { it.type.equals("Video", ignoreCase = true) }
        if ((video?.width ?: 0) > 1920 || (video?.height ?: 0) > 1080) return false
        val range = video?.videoRangeType ?: video?.videoRange
        if (!range.isNullOrBlank() && !range.equals("SDR", ignoreCase = true)) return false
        if (video?.codec?.lowercase() == "av1") return false
        val rate = bitrate ?: video?.bitRate
        return rate == null || rate <= CAPPED_MAX_BITRATE
    }

    /** Cap a conversion URL's output size/bitrate when the server left them unbounded. */
    private fun cappedTranscodeUrl(url: String, capped: Boolean): String {
        if (!capped) return url
        val fragment = url.substringAfter('#', "")
        val base = url.substringBefore('#')
        val path = base.substringBefore('?')
        val kept = base.substringAfter('?', "").split('&').filter { part ->
            part.isNotEmpty() && part.substringBefore('=').lowercase() !in
                setOf("maxwidth", "maxheight", "videobitrate", "maxvideobitrate")
        }
        val cappedParams = listOf("MaxWidth=1920", "MaxHeight=1080", "VideoBitrate=20000000")
        return path + "?" + (kept + cappedParams).joinToString("&") +
            if (fragment.isNotEmpty()) "#$fragment" else ""
    }

    private fun maxStreamingBitrate(capabilities: ServerPlayerCapabilities): Long =
        if (capabilities.profile == ServerDirectPlayProfile.DESKTOP_MPV_CAPPED) {
            CAPPED_MAX_BITRATE
        } else {
            MAX_STREAMING_BITRATE
        }

    private fun ServerMediaKind.itemType(): String = when (this) {
        ServerMediaKind.MOVIE -> "Movie"
        ServerMediaKind.SERIES -> "Series"
        ServerMediaKind.COLLECTION -> "BoxSet"
        ServerMediaKind.MIXED -> "Movie,Series"
    }

    private fun deviceProfile(capabilities: ServerPlayerCapabilities): DeviceProfile {
        val capped = capabilities.profile == ServerDirectPlayProfile.DESKTOP_MPV_CAPPED
        val desktop = capped || capabilities.profile == ServerDirectPlayProfile.DESKTOP_MPV
        // allowDirectPlay=false (a restart for audio/subtitle switching or a
        // direct-play fallback) must not change the profile's breadth or
        // ceilings: EnableDirectPlay already tells the server not to direct
        // play, and these lists govern what may be direct-stream copied.
        // Keying them on allowDirectPlay uncapped a capped restart (AV1
        // claimed again) and forced DTS/TrueHD remuxes on desktop.
        val directPlayProfiles = when {
            // Desktop mpv decodes the containers/audio ExoPlayer cannot
            // (avi/ts/m2ts, DTS/TrueHD/PCM): claiming only the phone list
            // made the server remux/transcode ordinary 1080p files. The
            // capped profile keeps that breadth but drops AV1 and bounds
            // resolution via CodecProfiles below, so low-end hardware is
            // not handed 4K/AV1 to software-decode.
            desktop -> listOf(
                DirectPlayProfile(
                    container = "mp4,m4v,mkv,webm,mov,avi,ts,m2ts,mpegts,wmv,flv,mpg,mpeg,ogv,3gp",
                    videoCodec = if (capped) {
                        "h264,hevc,vp9,vp8,mpeg2video,mpeg4,vc1"
                    } else {
                        "h264,hevc,vp9,vp8,av1,mpeg2video,mpeg4,vc1"
                    },
                    audioCodec = "aac,mp3,ac3,eac3,flac,opus,vorbis,dts,dca,truehd,mlp,pcm,pcm_s16le,pcm_s24le,wma,alac,ape",
                ),
            )
            capabilities.directPlayAll -> listOf(DirectPlayProfile())
            else -> listOf(
                DirectPlayProfile(
                    container = "mp4,m4v,mkv,webm,mov",
                    videoCodec = "h264,hevc,vp8,vp9,av1",
                    audioCodec = "aac,mp3,ac3,eac3,flac,opus,vorbis",
                ),
            )
        }
        return DeviceProfile(
            name = "Nuvio",
            maxStreamingBitrate = maxStreamingBitrate(capabilities),
            directPlayProfiles = directPlayProfiles,
            transcodingProfiles = listOf(
                TranscodingProfile(
                    container = "ts",
                    // Capped: ask for H.264 first (hardware decode on the
                    // iGPU) instead of an HEVC re-encode, and keep 7.1
                    // audio from forcing an audio transcode.
                    videoCodec = if (capped) "h264,hevc" else "hevc,h264",
                    audioCodec = "aac,mp3,ac3",
                    protocol = "hls",
                    maxAudioChannels = if (desktop) "8" else "6",
                ),
            ),
            subtitleProfiles = (EMBEDDED_SUBTITLES - IMAGE_SUBTITLES.toSet())
                .map { SubtitleProfile(format = it, method = "Embed") } +
                TEXT_SUBTITLES.map { SubtitleProfile(format = it, method = "External") } +
                // mpv renders embedded image subtitles itself; "Encode"
                // would burn them in with a full video transcode.
                IMAGE_SUBTITLES.flatMap {
                    if (desktop) {
                        listOf(SubtitleProfile(format = it, method = "Embed"))
                    } else {
                        listOf(
                            SubtitleProfile(format = it, method = "Embed"),
                            SubtitleProfile(format = it, method = "Encode"),
                        )
                    }
                },
            codecProfiles = if (capped) {
                // Every claimed capped codec is bounded, not just the hardware
                // ones: an unbounded vp8/vc1 claim direct-plays 4K. SDR-only
                // (VideoRangeType is understood by Jellyfin >= 10.9, our
                // minimum, and by Emby) so HDR/DV converts instead of
                // tone-mapping on the iGPU, and a bitrate ceiling that still
                // lets a 1080p remux through untouched.
                listOf("h264", "hevc", "vp9", "vp8", "mpeg2video", "mpeg4", "vc1").map { codec ->
                    CodecProfile(
                        codec = codec,
                        conditions = listOf(
                            ProfileCondition("LessThanEqual", "Width", "1920"),
                            ProfileCondition("LessThanEqual", "Height", "1080"),
                            ProfileCondition("EqualsAny", "VideoRangeType", "SDR"),
                            ProfileCondition("LessThanEqual", "VideoBitrate", CAPPED_MAX_BITRATE.toString()),
                        ),
                    )
                }
            } else {
                null
            },
        )
    }

    private fun withApiKey(session: ServerSession, url: String): String {
        // HLS segment URLs are fetched by the player without our headers, so
        // the playlist URL still carries the key — but only to the server's
        // own origin, never to a cross-origin transcoding host, and never
        // after a fragment where it would not be sent at all.
        if (!session.sameOrigin(url)) return url
        if (queryValue(url, API_KEY) != null || queryValue(url, "ApiKey") != null) return url
        val fragment = url.substringAfter('#', "")
        val base = url.substringBefore('#')
        return base + (if ('?' in base) "&" else "?") + "$API_KEY=${session.token.encodeURLParameter()}" +
            if (fragment.isNotEmpty()) "#$fragment" else ""
    }

    private fun queryValue(url: String, name: String): String? =
        url.substringAfter('?', "")
            .split('&')
            .firstOrNull { it.substringBefore('=').equals(name, ignoreCase = true) }
            ?.substringAfter('=', "")

    private companion object {
        const val API_KEY = "api_key"
        const val MAX_STREAMING_BITRATE = 1_000_000_000L
        const val CAPPED_MAX_BITRATE = 40_000_000L
        const val MAX_PAGE_SIZE = 200
        const val MAX_INDEX_PAGE_SIZE = 500
        const val MAX_SEARCH_LIBRARIES = 3
        const val EPISODE_PAGE_SIZE = 500
        const val MAX_EPISODES = 5_000
        const val AIO_FAILURE_TTL_MS = 5 * 60_000L
        const val TITLE_LOOKUP_LIMIT = 20
        const val LIST_FIELDS = "Genres,ProviderIds,PremiereDate"
        const val DETAIL_FIELDS = "Overview,Genres,ProviderIds,People,Studios,PremiereDate,EndDate"
        val TEXT_SUBTITLES = listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt")
        val IMAGE_SUBTITLES = listOf("pgssub", "dvdsub", "dvbsub")
        val EMBEDDED_SUBTITLES = TEXT_SUBTITLES + "mov_text" + IMAGE_SUBTITLES
    }
}
