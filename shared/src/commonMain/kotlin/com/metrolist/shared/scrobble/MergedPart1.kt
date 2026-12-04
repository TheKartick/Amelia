package com.metrolist.shared.scrobble

import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.metrolist.shared.api.lastfm.LastFM
import com.metrolist.shared.api.listenbrainz.ListenBrainz
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.daos.PendingScrobbleDao
import com.metrolist.shared.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import org.koin.mp.KoinPlatform

@Serializable
enum class ScrobbleProvider { LAST_FM, LISTEN_BRAINZ }

@Serializable
@Entity(tableName = "pending_scrobble")
data class PendingScrobble(
    @PrimaryKey val id: String,
    val provider: ScrobbleProvider,
    val account: String,
    val track: String,
    val artist: String,
    val album: String? = null,
    val albumArtist: String? = null,
    val duration: Long? = null,
    val timestamp: Long,
    val attemptCount: Int = 0,
    val nextAttemptAtMs: Long = 0L,
)

object PendingScrobbleStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val revision = MutableStateFlow(0L)
    internal val changes = revision.asStateFlow()
    private val mutex = Mutex()

    internal var daoForTest: PendingScrobbleDao? = null

    private suspend fun dao(): PendingScrobbleDao {
        val dao = daoForTest ?: KoinPlatform.getKoin().get<MusicDatabase>().pendingScrobbleDao()
        val raw = Settings.shared.pendingScrobblesJson
        if (raw != "[]") {
            val entries = readLegacy(raw)
            dao.importLegacy(entries)
            Settings.shared.pendingScrobblesJson = "[]"
        }
        return dao
    }

    suspend fun all(): List<PendingScrobble> = mutex.withLock { dao().all() }

    suspend fun get(id: String): PendingScrobble? = mutex.withLock { dao().get(id) }

    suspend fun enqueue(scrobble: PendingScrobble) = upsert(scrobble)

    suspend fun upsert(scrobble: PendingScrobble) = upsert(listOf(scrobble))

    suspend fun upsert(scrobbles: List<PendingScrobble>) =
        mutex.withLock {
            if (scrobbles.isEmpty()) return@withLock
            dao().upsert(scrobbles)
            revision.update { it + 1L }
        }

    internal suspend fun replaceIfUnchanged(
        previous: PendingScrobble,
        updated: PendingScrobble,
    ) = mutex.withLock {
        val dao = dao()
        if (dao.get(previous.id) != previous) return@withLock
        dao.upsert(listOf(updated))
        revision.update { it + 1L }
    }

    suspend fun remove(id: String) =
        mutex.withLock {
            dao().remove(id)
            revision.update { it + 1L }
        }

    suspend fun clear(provider: ScrobbleProvider) =
        mutex.withLock {
            dao().clear(provider)
            revision.update { it + 1L }
        }

    private fun readLegacy(raw: String): List<PendingScrobble> =
        runCatching {
            val elements = json.parseToJsonElement(raw).jsonArray
            val valid = elements.mapNotNull { runCatching { json.decodeFromJsonElement<PendingScrobble>(it) }.getOrNull() }
            if (valid.size != elements.size) Settings.shared.corruptPendingScrobblesJson = raw.take(MAX_QUARANTINE_LENGTH)
            valid
        }.getOrElse {
            Settings.shared.corruptPendingScrobblesJson = raw.take(MAX_QUARANTINE_LENGTH)
            emptyList()
        }

    private const val MAX_QUARANTINE_LENGTH = 1_000_000
}

data class ScrobbleAccount(
    val provider: ScrobbleProvider,
    val account: String,
    val credential: String,
)

object ScrobbleSessions {
    private val mutex = Mutex()

    private val _lastFmAccount = MutableStateFlow<ScrobbleAccount?>(loadLastFmAccount())
    val lastFmAccount: StateFlow<ScrobbleAccount?> = _lastFmAccount.asStateFlow()

    private val _listenBrainzAccount = MutableStateFlow<ScrobbleAccount?>(loadListenBrainzAccount())
    val listenBrainzAccount: StateFlow<ScrobbleAccount?> = _listenBrainzAccount.asStateFlow()

    private val _showLastFmExpiredNotice = MutableStateFlow<Boolean>(Settings.shared.lastFmSessionExpired)
    val showLastFmExpiredNotice: StateFlow<Boolean> = _showLastFmExpiredNotice.asStateFlow()

    /** Shows (true) or clears (false) a system notification for an expired Last.fm session; platforms set it at startup. */
    var onLastFmSessionExpiredChanged: ((Boolean) -> Unit)? = null

    fun current(provider: ScrobbleProvider): ScrobbleAccount? =
        when (provider) {
            ScrobbleProvider.LAST_FM -> _lastFmAccount.value
            ScrobbleProvider.LISTEN_BRAINZ -> _listenBrainzAccount.value
        }

    fun restorePersistedAccounts() {
        _lastFmAccount.value = loadLastFmAccount()
        LastFM.sessionKey = _lastFmAccount.value?.credential
        _listenBrainzAccount.value = loadListenBrainzAccount()
        _showLastFmExpiredNotice.value = Settings.shared.lastFmSessionExpired
    }

    internal fun markLastFmSessionExpired(account: ScrobbleAccount) {
        if (current(ScrobbleProvider.LAST_FM) != account || Settings.shared.lastFmSessionExpired) return
        Settings.shared.lastFmSessionExpired = true
        _showLastFmExpiredNotice.value = true
        onLastFmSessionExpiredChanged?.invoke(true)
    }

    fun dismissLastFmExpiredNotice() {
        _showLastFmExpiredNotice.value = false
    }

    suspend fun enqueueIfCurrent(
        account: ScrobbleAccount,
        scrobble: PendingScrobble,
    ) = mutex.withLock {
        if (current(account.provider) == account) PendingScrobbleStore.upsert(scrobble)
    }

    suspend fun enqueueIfCurrent(scrobbles: List<Pair<ScrobbleAccount, PendingScrobble>>) =
        mutex.withLock {
            PendingScrobbleStore.upsert(scrobbles.filter { (account, _) -> current(account.provider) == account }.map { it.second })
        }

    suspend fun connectLastFm(
        account: String,
        credential: String,
    ) = mutex.withLock {
        require(account.isNotBlank() && credential.isNotBlank())
        // Plays held while the session was expired belong to this account, so signing back in sends them.
        val resumesExpiredAccount = Settings.shared.lastFmSessionExpired && account == Settings.shared.lastFmUsername
        if (!resumesExpiredAccount) PendingScrobbleStore.clear(ScrobbleProvider.LAST_FM)
        Settings.shared.lastFmSessionExpired = false
        _showLastFmExpiredNotice.value = false
        onLastFmSessionExpiredChanged?.invoke(false)
        Settings.shared.lastFmUsername = account
        Settings.shared.lastFmSession = credential
        LastFM.sessionKey = credential
        _lastFmAccount.value = ScrobbleAccount(ScrobbleProvider.LAST_FM, account, credential)
    }

    suspend fun connectListenBrainz(
        account: String,
        credential: String,
        apiRoot: String,
    ) = mutex.withLock {
        require(account.isNotBlank() && credential.isNotBlank())
        PendingScrobbleStore.clear(ScrobbleProvider.LISTEN_BRAINZ)
        Settings.shared.listenBrainzApiUrl = apiRoot.takeUnless { it == ListenBrainz.DEFAULT_API_ROOT }.orEmpty()
        Settings.shared.listenBrainzUsername = account
        Settings.shared.listenBrainzToken = credential
        Settings.shared.listenBrainzEnabled = true
        _listenBrainzAccount.value = ScrobbleAccount(ScrobbleProvider.LISTEN_BRAINZ, account, credential)
    }

    suspend fun disconnect(
        provider: ScrobbleProvider,
        expectedCredential: String? = null,
    ): Boolean =
        mutex.withLock {
            val current = current(provider)
            if (expectedCredential != null && current?.credential != expectedCredential) return@withLock false
            when (provider) {
                ScrobbleProvider.LAST_FM -> {
                    _lastFmAccount.value = null
                    LastFM.sessionKey = null
                    Settings.shared.lastFmSession = ""
                    Settings.shared.lastFmSessionExpired = false
                    _showLastFmExpiredNotice.value = false
                    onLastFmSessionExpiredChanged?.invoke(false)
                    Settings.shared.lastFmUsername = ""
                }

                ScrobbleProvider.LISTEN_BRAINZ -> {
                    _listenBrainzAccount.value = null
                    Settings.shared.listenBrainzToken = ""
                    Settings.shared.listenBrainzUsername = ""
                }
            }
            PendingScrobbleStore.clear(provider)
            true
        }

    private fun loadLastFmAccount(): ScrobbleAccount? {
        val credential = Settings.shared.lastFmSession
        val account = Settings.shared.lastFmUsername
        return if (credential.isBlank() || account.isBlank()) {
            null
        } else {
            ScrobbleAccount(ScrobbleProvider.LAST_FM, account, credential)
        }
    }

    private fun loadListenBrainzAccount(): ScrobbleAccount? {
        val credential = Settings.shared.listenBrainzToken
        val account = Settings.shared.listenBrainzUsername
        return if (credential.isBlank() || account.isBlank()) {
            null
        } else {
            ScrobbleAccount(ScrobbleProvider.LISTEN_BRAINZ, account, credential)
        }
    }
}
