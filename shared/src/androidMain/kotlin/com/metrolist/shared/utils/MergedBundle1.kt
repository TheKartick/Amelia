package com.metrolist.shared.utils

import android.icu.text.DateTimePatternGenerator
import android.webkit.CookieManager
import android.webkit.WebStorage
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import timber.log.Timber

internal actual fun historyMonthPattern(locale: Locale): String = DateTimePatternGenerator.getInstance(locale).getBestPattern("yMMMM")

actual object Logger {
    actual fun d(
        tag: String,
        message: String,
    ) {
        Timber.tag(tag).d(message)
    }

    actual fun i(
        tag: String,
        message: String,
    ) {
        Timber.tag(tag).i(message)
    }

    actual fun w(
        tag: String,
        message: String,
        throwable: Throwable?,
    ) {
        Timber.tag(tag).w(throwable, message)
    }

    actual fun e(
        tag: String,
        message: String,
        throwable: Throwable?,
    ) {
        Timber.tag(tag).e(throwable, message)
    }
}

actual suspend fun clearWebCookies() =
    withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { continuation ->
            CookieManager.getInstance().removeAllCookies { continuation.resume(Unit) }
        }
        CookieManager.getInstance().flush()
        try {
            WebStorage.getInstance().deleteAllData()
        } catch (_: Exception) {
        }
    }
