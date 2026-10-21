package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/** Validated standard UTF-8; byte copies preserve the exact file submitted to the compiler. */
class LiveprogSource private constructor(private val bytes: ByteArray, val text: String) {
    fun copyBytes(): ByteArray = bytes.copyOf()

    companion object {
        fun read(file: File): LiveprogSource = fromBytes(file.readBytes())

        fun fromBytes(bytes: ByteArray): LiveprogSource {
            val owned = bytes.copyOf()
            if (owned.any { it == 0.toByte() }) throw IOException("LiveProg source contains NUL")
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            return LiveprogSource(owned, decoder.decode(ByteBuffer.wrap(owned)).toString())
        }

        fun fromText(text: String): LiveprogSource {
            val encoder = Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            val encoded = encoder.encode(CharBuffer.wrap(text))
            val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
            return fromBytes(bytes)
        }
    }
}

/** Read failure never reaches either engine operation; explicit disable does not read a file. */
fun loadLiveprogFile(
    enabled: Boolean,
    path: String,
    disable: () -> Boolean,
    submit: (LiveprogSource) -> Boolean
): Boolean {
    if (!enabled) return disable()
    val source = try { LiveprogSource.read(File(path)) }
    catch (_: IOException) { return false }
    catch (_: SecurityException) { return false }
    return submit(source)
}
