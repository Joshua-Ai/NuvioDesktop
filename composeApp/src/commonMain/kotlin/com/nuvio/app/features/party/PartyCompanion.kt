package com.nuvio.app.features.party

import co.touchlab.kermit.Logger
import com.nuvio.app.core.auth.AuthRepository
import com.nuvio.app.core.auth.AuthState
import com.nuvio.app.core.sync.SyncClientIdentity
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

enum class PartyCompanionError {
    SeatLeft,
    Ended,
}

data class PartyCompanionLink(
    val partyId: String,
    val memberId: String,
    val members: List<PartyMember>,
    val media: PartyMedia,
    val connected: Boolean = false,
    val reconnecting: Boolean = false,
) {
    val seat: PartyMember?
        get() = members.firstOrNull { it.id == memberId }
}

data class PartyCompanionState(
    val link: PartyCompanionLink? = null,
    val error: PartyCompanionError? = null,
) {
    val active: Boolean
        get() = link != null || error != null
}

@OptIn(ExperimentalCoroutinesApi::class)
object PartyCompanion {
    private val log = Logger.withTag("PartyCompanion")
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _state = MutableStateFlow(PartyCompanionState())
    val state: StateFlow<PartyCompanionState> = _state.asStateFlow()

    private var profileIndex: Int? = null
    private var channel: PartyChannel? = null
    private var session: Job? = null
    private var verifyJob: Job? = null
    private var lastVerifyMark: TimeMark? = null

    init {
        scope.launch {
            AuthRepository.state.collect { auth ->
                val signedIn = auth is AuthState.Authenticated && !auth.isAnonymous
                if (!signedIn) end(null)
            }
        }
        scope.launch {
            // Private viewing gates party participation, companion included.
            PlayerSettingsRepository.uiState
                .map { it.privateViewingEnabled }
                .distinctUntilChanged()
                .collect { privateViewing -> if (privateViewing) end(null) }
        }
        scope.launch {
            // A profile switch must not keep the old profile's seat.
            ProfileRepository.state
                .map { it.activeProfile?.profileIndex }
                .distinctUntilChanged()
                .collect { index ->
                    val linked = profileIndex
                    if (linked != null && index != null && index != linked) end(null)
                }
        }
    }

    fun start() {
        scope.launch {
            if (_state.value.active || session?.isActive == true) return@launch
            session = scope.launch { link() }
        }
    }

    fun leave() {
        scope.launch { end(null) }
    }

    internal suspend fun stop() {
        withContext(dispatcher) { end(null) }
    }

    private suspend fun link() {
        val index = ProfileRepository.state.value.activeProfile?.profileIndex ?: return
        if (PlayerSettingsRepository.uiState.value.privateViewingEnabled) return
        if (!PartyRepository.canUse || PartyRepository.state.value.party != null) return
        val snapshot = runRemote { PartyApi.linkProfile(deviceId(), index, null) } ?: return
        if (snapshot.error != null) return
        open(snapshot, index)
    }

    private fun open(snapshot: PartySnapshot, index: Int) {
        val info = snapshot.party ?: return
        val memberId = snapshot.memberId ?: return
        if (info.id.length > 128 || memberId.length > 128) return
        profileIndex = index
        val members = snapshot.members.cappedPartyMembers()
        _state.value = PartyCompanionState(
            link = PartyCompanionLink(
                partyId = info.id,
                memberId = memberId,
                members = members,
                media = info.media.capped(),
            ),
        )
        PartyChat.start(PartyChatRoom(info.id, memberId, members))
        val job = SupervisorJob(scope.coroutineContext[Job])
        val sessionScope = CoroutineScope(dispatcher + job)
        val partyChannel = PartyChannel(info.id, memberId, PartyChannel.COMPANION_EVENTS)
        session = job
        channel = partyChannel
        sessionScope.launch {
            runCatching {
                partyChannel.open(
                    scope = sessionScope,
                    onMessage = { event, payload -> sessionScope.launch { onMessage(event, payload) } },
                    onConnected = { connected -> sessionScope.launch { onConnection(connected) } },
                )
            }.onFailure { log.w(it) { "Companion channel failed" } }
        }
    }

    private suspend fun onConnection(connected: Boolean) {
        updateLink { it.copy(connected = connected, reconnecting = !connected && (it.connected || it.reconnecting)) }
        if (!connected) return
        refreshFromServer()
        PartyChat.refresh()
    }

    /**
     * Broadcast sender identity is client-asserted (see PartyRepository
     * C1 note), so media/member_left/ended are only hints: confirm via
     * the linkProfile snapshot, debounced against forged-event floods.
     */
    private fun verifyFromServer() {
        if (verifyJob?.isActive == true) return
        val last = lastVerifyMark
        val waitMs = if (last == null) 0L else (VERIFY_DEBOUNCE - last.elapsedNow()).inWholeMilliseconds.coerceAtLeast(0L)
        verifyJob = scope.launch {
            if (waitMs > 0L) delay(waitMs)
            lastVerifyMark = TimeSource.Monotonic.markNow()
            verifyJob = null
            refreshFromServer()
        }
    }

    private suspend fun refreshFromServer() {
        val link = _state.value.link ?: return
        val index = profileIndex ?: return
        val snapshot = runRemote { PartyApi.linkProfile(deviceId(), index, link.memberId) } ?: return
        if (_state.value.link?.partyId != link.partyId) return
        when (snapshot.error) {
            null -> {
                val members = snapshot.members.cappedPartyMembers()
                updateLink {
                    it.copy(
                        members = members,
                        media = snapshot.party?.media?.capped() ?: it.media,
                    )
                }
                PartyChat.updateMembers(members)
            }
            ENDED -> end(PartyCompanionError.Ended)
            else -> end(PartyCompanionError.SeatLeft)
        }
    }

    private fun onMessage(event: String, payload: JsonObject) {
        if (_state.value.link == null) return
        when (event) {
            "chat" -> PartyChat.receive(payload)
            "media", "member_left", "ended" -> verifyFromServer()
        }
    }

    private suspend fun end(error: PartyCompanionError?) {
        // State first: end() may run inside the verify/session job it
        // cancels, and the next suspension point would then throw.
        val hadLink = _state.value.link != null
        profileIndex = null
        _state.value = PartyCompanionState(error = error)
        if (hadLink) PartyChat.stop()
        verifyJob?.cancel()
        verifyJob = null
        session?.cancel()
        session = null
        channel?.close()
        channel = null
    }

    private fun updateLink(transform: (PartyCompanionLink) -> PartyCompanionLink) {
        _state.update { current -> current.link?.let { current.copy(link = transform(it)) } ?: current }
    }

    private suspend fun <T> runRemote(block: suspend () -> T): T? =
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.w(error) { "Companion call failed" }
            null
        }

    private fun deviceId(): String = SyncClientIdentity.currentClientId()

    private const val ENDED = "party_ended"
    private val VERIFY_DEBOUNCE = 2.seconds
}
