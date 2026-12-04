package com.metrolist.shared.utils

import java.security.MessageDigest
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

fun formatHistoryMonth(
    playedAt: Long,
    locale: Locale = Locale.getDefault(),
): String =
    DateTimeFormatter
        .ofPattern(historyMonthPattern(locale), locale)
        .format(Instant.ofEpochMilli(playedAt).atZone(ZoneId.systemDefault()))

internal expect fun historyMonthPattern(locale: Locale): String

internal actual fun localeDecimalSeparator(): Char = DecimalFormatSymbols.getInstance().decimalSeparator

actual fun md5Hex(input: String): String =
    MessageDigest
        .getInstance("MD5")
        .digest(input.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

object SystemLocale {
    @Volatile
    var current: Locale = Locale.getDefault()
}

internal actual fun systemCountryCode(): String = SystemLocale.current.country
