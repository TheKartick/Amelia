package com.metrolist.shared.backup

import androidx.sqlite.SQLiteConnection
import com.metrolist.shared.constants.ArtistNameAliasesJsonKey
import com.metrolist.shared.db.HISTORY_EXCLUSION_TRIGGERS
import com.metrolist.shared.db.invalidateSongPlayTimeRepair
import com.metrolist.shared.settings.ArtistNameAliases
import com.metrolist.shared.settings.PortableSetting
import com.metrolist.shared.settings.PortableSettings
import com.metrolist.shared.settings.SettingType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

fun PortableSettings?.withLegacyArtistNameAliases(serialized: String): PortableSettings {
    val aliases = ArtistNameAliases.deserialize(serialized)
    val settings = this ?: PortableSettings(entries = emptyList())
    return settings.copy(
        entries =
            settings.entries.filterNot { it.key == ArtistNameAliasesJsonKey } +
                PortableSetting(ArtistNameAliasesJsonKey, SettingType.STRING, Json.encodeToString(aliases)),
    )
}

enum class AutoBackupFrequency(
    val intervalMillis: Long,
) {
    DAILY(24L * 60 * 60 * 1000),
    WEEKLY(7L * 24 * 60 * 60 * 1000),
    MONTHLY(30L * 24 * 60 * 60 * 1000),
    ;

    companion object {
        fun fromSetting(value: String): AutoBackupFrequency =
            entries.firstOrNull { it.name == value }
                ?: error("Unsupported automatic backup frequency")
    }
}

fun isAutoBackupDue(
    lastSuccessEpochMillis: Long,
    nowEpochMillis: Long,
    frequency: AutoBackupFrequency,
): Boolean =
    lastSuccessEpochMillis <= 0 ||
        (nowEpochMillis >= lastSuccessEpochMillis && nowEpochMillis - lastSuccessEpochMillis >= frequency.intervalMillis)

internal fun validateBackupDatabase(connection: SQLiteConnection) {
    validateBackupDatabaseIntegrity(connection)
    connection.prepare("PRAGMA foreign_key_check").use {
        check(!it.step()) { "Backup database contains invalid relationships" }
    }
}

internal fun validateBackupDatabaseIntegrity(connection: SQLiteConnection) {
    connection.prepare("PRAGMA integrity_check").use {
        check(it.step() && it.getText(0) == "ok") { "Backup database failed integrity check" }
    }
}

// A restored snapshot must recheck totals even if its source already completed the repair.
// Call only after validating the staged database, since this writes to it.
fun invalidateRestoredDataRepairs(connection: SQLiteConnection) {
    validateBackupDatabaseTriggers(connection)
    connection.invalidateSongPlayTimeRepair()
}

// Reject triggers before migrations or restore callbacks can write to the staged database.
// Only the app's own history-stat triggers, with their exact SQL, may remain.
fun validateBackupDatabaseTriggers(connection: SQLiteConnection) {
    connection.prepare("SELECT name, sql FROM sqlite_master WHERE type = 'trigger'").use {
        while (it.step()) {
            check(isAppTrigger(it.getText(0), if (it.isNull(1)) null else it.getText(1))) {
                "Backup database contains unexpected triggers"
            }
        }
    }
}

fun isAppTrigger(
    name: String,
    sql: String?,
): Boolean = sql != null && HISTORY_EXCLUSION_TRIGGERS[name] == sql

fun checkpointBackupDatabase(connection: SQLiteConnection) {
    connection.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use {
        check(it.step() && it.getLong(0) == 0L && it.getLong(1) == it.getLong(2)) {
            "Could not checkpoint backup database"
        }
    }
}

internal fun normalizeAbsoluteBackupPath(path: String): String {
    require(path.startsWith('/') && '\u0000' !in path) { "Backup path is invalid" }
    return path
        .split('/')
        .fold(mutableListOf<String>()) { parts, segment ->
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(segment)
            }
            parts
        }.joinToString("/", prefix = "/")
}
