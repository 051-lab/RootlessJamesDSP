package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import java.util.UUID

/** UI-thread document binding. Editing, switching, reopening and rerunning retire earlier tickets. */
class LiveprogEditorState {
    private data class Document(val path: String, val hash: String, val lines: Long)
    private var document: Document? = null
    private var token: String? = null
    private var accepted: LiveprogSubmission? = null

    fun bind(path: String, source: ByteArray) {
        invalidate()
        document = Document(path, liveprogSourceHash(source), source.count { it == 10.toByte() }.toLong() + 1)
    }

    fun invalidate() {
        token = null
        accepted = null
        document = null
    }

    fun beginRun(): String {
        checkNotNull(document) { "No saved document is bound" }
        accepted = null
        return UUID.randomUUID().toString().also { token = it }
    }

    fun started(submission: LiveprogSubmission): Boolean {
        val current = document ?: return false
        if (token == null || submission.documentToken != token || submission.path != current.path ||
            submission.sourceHash != current.hash || submission.requestId <= 0 || submission.generation <= 0) return false
        val previous = accepted
        if (previous != null && (submission.generation < previous.generation ||
                (submission.generation == previous.generation && submission.requestId <= previous.requestId))) return false
        accepted = submission
        return true
    }

    fun complete(completion: LiveprogCompletion): LiveprogEditorFeedback? {
        val current = document ?: return null
        if (accepted == null || completion.submission != accepted) return null
        token = null
        accepted = null
        if (completion.terminal != LiveprogTerminal.FAILED && completion.terminal != LiveprogTerminal.PUBLISHED) return null
        // CodeView's highlightErrorLines starts at one, as do native source locations.
        val line = completion.diagnostic.sourceLine.takeIf { it in 1..current.lines && it <= Int.MAX_VALUE }
        return LiveprogEditorFeedback(completion.terminal, completion.diagnostic,
            line?.toInt(), completion.failure)
    }
}

data class LiveprogEditorFeedback(
    val terminal: LiveprogTerminal, val diagnostic: LiveprogDiagnostic,
    val lineNumber: Int?, val failure: String?
)
