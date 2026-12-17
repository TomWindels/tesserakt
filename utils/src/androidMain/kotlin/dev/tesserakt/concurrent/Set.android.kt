package dev.tesserakt.concurrent

import java.util.concurrent.ConcurrentHashMap

actual fun <T> ConcurrentSet(): MutableSet<T> {
    if (android.os.Build.VERSION.SDK_INT < 24) {
        throw UnsupportedOperationException("Use of parallelism is only supported from Android SDK 24 and up")
    }
    return ConcurrentHashMap.newKeySet<T>()
}

actual fun <T> ConcurrentSet(initialCapacity: Int): MutableSet<T> {
    if (android.os.Build.VERSION.SDK_INT < 24) {
        throw UnsupportedOperationException("Use of parallelism is only supported from Android SDK 24 and up")
    }
    return ConcurrentHashMap.newKeySet<T>(initialCapacity)
}
