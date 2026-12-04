package com.metrolist.shared.update

const val NIGHTLY_TAG = "nightly"
const val UPDATE_CHANNEL_STABLE = "stable"
const val UPDATE_CHANNEL_NIGHTLY = "nightly"

/** The short commit in a nightly version such as `14.0.0+a0d7aaf`. */
fun nightlyBuildCommit(version: String): String? =
    version.substringAfter('+', "").takeIf { commit -> commit.length >= 7 && commit.all { it in '0'..'9' || it in 'a'..'f' } }

/** An unset channel follows the kind of build that is running. */
fun followsNightlyUpdates(
    channel: String,
    currentVersion: String,
): Boolean =
    when (channel) {
        UPDATE_CHANNEL_NIGHTLY -> true
        UPDATE_CHANNEL_STABLE -> false
        else -> nightlyBuildCommit(currentVersion) != null
    }

data class NightlyCheck(
    val available: Boolean,
    val installedDigest: String,
)

/**
 * The nightly tag moves on every build, so the package digest tells whether the published package changed since the
 * one this install last confirmed. A nightly built from the running commit confirms its digest as installed.
 */
fun checkNightly(
    currentVersion: String,
    targetCommit: String?,
    assetDigest: String?,
    installedDigest: String,
): NightlyCheck {
    val commit = nightlyBuildCommit(currentVersion)
    return when {
        assetDigest.isNullOrBlank() || assetDigest == installedDigest -> NightlyCheck(false, installedDigest)
        commit != null && targetCommit?.startsWith(commit) == true -> NightlyCheck(false, assetDigest)
        else -> NightlyCheck(true, installedDigest)
    }
}

data class ReleaseVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val prerelease: List<String>,
) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int {
        major.compareTo(other.major).takeIf { it != 0 }?.let { return it }
        minor.compareTo(other.minor).takeIf { it != 0 }?.let { return it }
        patch.compareTo(other.patch).takeIf { it != 0 }?.let { return it }
        if (prerelease.isEmpty() && other.prerelease.isNotEmpty()) return 1
        if (prerelease.isNotEmpty() && other.prerelease.isEmpty()) return -1
        repeat(maxOf(prerelease.size, other.prerelease.size)) { index ->
            val left = prerelease.getOrNull(index) ?: return -1
            val right = other.prerelease.getOrNull(index) ?: return 1
            val leftNumber = left.toIntOrNull()
            val rightNumber = right.toIntOrNull()
            val comparison =
                when {
                    leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
                    leftNumber != null -> -1
                    rightNumber != null -> 1
                    else -> left.compareTo(right)
                }
            if (comparison != 0) return comparison
        }
        return 0
    }

    companion object {
        private val pattern = Regex("^v?(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$")

        fun parse(value: String): ReleaseVersion? {
            val match = pattern.matchEntire(value) ?: return null
            return ReleaseVersion(
                major = match.groupValues[1].toIntOrNull() ?: return null,
                minor = match.groupValues[2].toIntOrNull() ?: return null,
                patch = match.groupValues[3].toIntOrNull() ?: return null,
                prerelease =
                    match.groupValues[4]
                        .takeIf(String::isNotEmpty)
                        ?.replace(Regex("(?i)^(alpha|beta|rc)([0-9]+)(?=\\.|$)"), "$1.$2")
                        ?.split('.')
                        .orEmpty(),
            )
        }
    }
}
