package me.timschneeberger.rootlessjamesdsp.flavor

import com.google.firebase.crashlytics.ktx.crashlytics
import com.google.firebase.ktx.Firebase

object CrashlyticsImpl {
    private var collectionEnabled = false

    fun setCollectionEnabled(on: Boolean) {
        collectionEnabled = on
        Firebase.crashlytics.setCrashlyticsCollectionEnabled(on)
    }

    fun setCustomKey(key: String, value: String) {
        if (collectionEnabled)
            Firebase.crashlytics.setCustomKey(key, value)
    }

    fun setCustomKey(key: String, value: Int) {
        if (collectionEnabled)
            Firebase.crashlytics.setCustomKey(key, value)
    }

    fun recordException(t: Throwable) {
        if (collectionEnabled)
            Firebase.crashlytics.recordException(t)
    }
}
