package com.metrolist.shared.crash

import com.metrolist.shared.utils.redactDiagnosticText
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

internal class CrashLogsState(
    private val store: CrashStore,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private val _reports = MutableStateFlow<List<CrashReport>>(emptyList())
    val reports = _reports.asStateFlow()

    suspend fun load() =
        withContext(dispatcher) {
            mutex.withLock { _reports.value = store.list() }
        }

    suspend fun clear() =
        withContext(dispatcher) {
            mutex.withLock {
                store.clear()
                _reports.value = store.list()
            }
        }
}

@Serializable
data class CrashReport(
    val timestamp: Long,
    val version: String,
    val platform: String,
    val stackTrace: String,
    val id: String = "$timestamp-${Random.nextLong().toULong()}",
) {
    val text: String get() = "${Instant.fromEpochMilliseconds(timestamp)}\n$version\n$platform\n\n$stackTrace"

    fun redacted(): CrashReport =
        copy(
            version = redactCrashReport(version),
            platform = redactCrashReport(platform),
            stackTrace =
                redactCrashReport(stackTrace).take(256 * 1024),
        )

    companion object {
        fun create(
            version: String,
            platform: String,
            error: Throwable,
        ): CrashReport = CrashReport(Clock.System.now().toEpochMilliseconds(), version, platform, error.stackTraceToString()).redacted()
    }
}

fun redactCrashReport(value: String): String =
    redactDiagnosticText(
        value.replace(Regex("(?im)(\\b(?:authorization|cookie|set-cookie|client-token|x-csrf-token)[\\\"']?\\s*[:=]).*$"), "$1 <redacted>"),
    )

interface CrashStore {
    fun save(report: CrashReport)

    fun list(): List<CrashReport>

    fun clear()
}
