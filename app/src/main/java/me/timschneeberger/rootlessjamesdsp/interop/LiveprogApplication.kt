package me.timschneeberger.rootlessjamesdsp.interop

import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogCoordinator
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogControlStatus
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.loadLiveprogFile
import me.timschneeberger.rootlessjamesdsp.liveprog.EelParser

/** Application file/control boundary; every accepted mutation shares the owned worker queue. */
class LiveprogApplication(private val worker: LiveprogCoordinator) {
    fun load(enabled: Boolean, fullPath: String, documentToken: String? = null): Boolean =
        try {
            loadLiveprogFile(enabled, fullPath,
                disable = { worker.setEnabled(false); true },
                submit = { source ->
                    val parser = EelParser().apply { contents = source.text; parse() }
                    worker.submit(source.copyBytes(), fullPath, true, documentToken, parser.initialParameters())
                    true
                })
        } catch (_: IllegalStateException) {
            // A close racing a preference read rejects submission without touching the active program.
            false
        }

    fun requestVariables() = worker.requestVariables()

    fun updateParameter(name: String, value: Float, reloadSavedFile: () -> Unit) =
        worker.setParameter(name, value).thenApply { result ->
            if (result.status == LiveprogControlStatus.RELOAD_REQUIRED) reloadSavedFile()
            result
        }
}
