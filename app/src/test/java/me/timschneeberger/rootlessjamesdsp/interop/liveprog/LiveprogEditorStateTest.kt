package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import org.junit.Assert.*
import org.junit.Test

class LiveprogEditorStateTest {
    private val bytes = "@init\r\nx=1;\r\n@sample\r\nspl0*=x;".toByteArray()
    private fun result(ticket: String, source: ByteArray = bytes, path: String = "/library/gain.eel",
                       requestId: Long = 7, generation: Long = 91, line: Long = 4,
                       terminal: LiveprogTerminal = LiveprogTerminal.FAILED) =
        LiveprogResult(requestId, generation, path, source, terminal,
            diagnostic = LiveprogDiagnostic(loadCode = -3, sourceLine = line, message = "bad expression 999:"),
            documentToken = ticket)
    private fun state() = LiveprogEditorState().apply { bind("/library/gain.eel", bytes) }

    @Test fun matchingResultUsesOwnedNativeLocationOnce() {
        val state = state(); val ticket = state.beginRun()
        val completion = result(ticket)
        assertTrue(state.started(completion.submission()))
        val feedback = state.complete(completion.completion()) ?: error("Matching completion rejected")
        assertEquals(4, feedback.lineNumber)
        assertEquals("bad expression 999:", feedback.diagnostic.message)
        assertNull(state.complete(completion.completion())) // One delivery per accepted request.
    }

    @Test fun samePathNewBytesRejectsOldResult() {
        val state = state(); val ticket = state.beginRun(); val completion = result(ticket)
        assertTrue(state.started(completion.submission()))
        state.bind("/library/gain.eel", "@sample\nspl0=0;".toByteArray())
        assertNull(state.complete(completion.completion()))
    }

    @Test fun editThenUndoStillInvalidatesPendingRun() {
        val state = state(); val ticket = state.beginRun(); val completion = result(ticket)
        assertTrue(state.started(completion.submission()))
        state.invalidate()
        state.bind("/library/gain.eel", bytes)
        assertNull(state.complete(completion.completion()))
    }

    @Test fun switchingOrReopeningSameDocumentRejectsPendingRun() {
        val state = state(); val ticket = state.beginRun(); val completion = result(ticket)
        assertTrue(state.started(completion.submission()))
        state.bind("/other.eel", bytes); state.bind("/library/gain.eel", bytes)
        assertNull(state.complete(completion.completion()))
    }

    @Test fun latestRunRejectsOldTokenAndWrongSourceIdentity() {
        val state = state(); val old = state.beginRun(); val current = state.beginRun()
        assertFalse(state.started(result(old).submission()))
        assertFalse(state.started(result(current, source = "changed".toByteArray()).submission()))
        assertFalse(state.started(result(current, path = "/other.eel").submission()))
        assertTrue(state.started(result(current).submission()))
        assertNull(state.complete(result(old).completion()))
        assertNotNull(state.complete(result(current).completion()))
    }

    @Test fun completionMustMatchAcceptedEngineAndRequest() {
        val state = state(); val ticket = state.beginRun()
        assertFalse(state.started(result(ticket, requestId = 0).submission()))
        assertFalse(state.started(result(ticket, generation = 0).submission()))
        assertTrue(state.started(result(ticket).submission()))
        assertNull(state.complete(result(ticket, generation = 92).completion()))
        assertNull(state.complete(result(ticket, requestId = 8).completion()))
        assertNotNull(state.complete(result(ticket).completion()))
    }

    @Test fun unknownOrOutOfDocumentLocationsHaveNoHighlight() {
        for (line in listOf(0L, -1L, 5L, Long.MAX_VALUE)) {
            val state = state(); val ticket = state.beginRun(); val completion = result(ticket, line = line)
            assertTrue(state.started(completion.submission()))
            assertNull(state.complete(completion.completion())!!.lineNumber)
        }
    }

    @Test fun cancellationAndSupersessionDoNotDisplayErrors() {
        for (terminal in listOf(LiveprogTerminal.CANCELLED, LiveprogTerminal.SUPERSEDED)) {
            val state = state(); val ticket = state.beginRun(); val completion = result(ticket, terminal = terminal)
            assertTrue(state.started(completion.submission()))
            assertNull(state.complete(completion.completion()))
            assertNull(state.complete(result(ticket).completion()))
        }
    }
    @Test fun typedCompletionRetainsBindingAndNativeDiagnosticThroughBroadcastSerialization() {
        val ticket = state().beginRun()
        val original = result(ticket).completion()
        val bytes = java.io.ByteArrayOutputStream()
        java.io.ObjectOutputStream(bytes).use { it.writeObject(original) }
        val restored = java.io.ObjectInputStream(java.io.ByteArrayInputStream(bytes.toByteArray())).use {
            it.readObject() as LiveprogCompletion
        }
        assertEquals(original, restored)
        assertEquals(4L, restored.diagnostic.sourceLine)
    }

    @Test fun newerAcceptedEngineCannotBeReboundByOlderStartEvent() {
        val state = state(); val ticket = state.beginRun()
        assertTrue(state.started(result(ticket, generation = 92).submission()))
        assertFalse(state.started(result(ticket, generation = 91).submission()))
        assertFalse(state.started(result(ticket, generation = 92, requestId = 6).submission()))
        assertNotNull(state.complete(result(ticket, generation = 92).completion()))
    }
}
