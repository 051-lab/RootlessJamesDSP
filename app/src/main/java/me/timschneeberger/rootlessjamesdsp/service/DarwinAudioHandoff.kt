package me.timschneeberger.rootlessjamesdsp.service

internal enum class DarwinCommitResult { APPLIED, BUSY, STALE, FAILED }

/** Single capture-producer ownership, created before that producer starts. */
internal class DarwinAudioHandoff<T : Any> {
    // Force enum initialization on the control caller before the capture producer starts.
    @PublishedApi internal val busyResult = DarwinCommitResult.BUSY
    @PublishedApi internal var pending: T? = null
    @PublishedApi internal var waiting = false
    val isWaiting get() = waiting

    fun offer(update: T) { check(pending == null); pending = update }

    inline fun attempt(commit: (T) -> DarwinCommitResult, retire: (T) -> Unit): DarwinCommitResult {
        val current = checkNotNull(pending)
        val result = commit(current)
        if (result == busyResult) waiting = true
        else {
            if (result != DarwinCommitResult.APPLIED) retire(current)
            pending = null; waiting = false
        }
        return result
    }

    fun silence(buffer: FloatArray, count: Int): Boolean {
        if (!waiting) return false
        buffer.fill(0f, 0, count); return true
    }
    fun silence(buffer: ShortArray, count: Int): Boolean {
        if (!waiting) return false
        buffer.fill(0, 0, count); return true
    }
    fun abandon(): T? = pending.also { pending = null; waiting = false }
}
