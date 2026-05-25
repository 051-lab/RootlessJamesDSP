package me.timschneeberger.rootlessjamesdsp.utils.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.kamranzafar.jtar.TarEntry
import org.kamranzafar.jtar.TarOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class TarReaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun extract_rejectsEntryThatEscapesTargetFolder() {
        val targetFolder = temporaryFolder.newFolder("restore")
        val escapedFile = targetFolder.resolve("../escaped.xml").canonicalFile

        val result = Tar.Reader(archive("../escaped.xml")) { true }.extract(targetFolder)

        assertNull(result)
        assertFalse(escapedFile.exists())
        assertFalse(targetFolder.exists())
    }

    @Test
    fun extract_writesEntryWithinTargetFolder() {
        val targetFolder = temporaryFolder.newFolder("restore")

        Tar.Reader(archive("profiles/headphones.xml")) { true }.extract(targetFolder)

        assertEquals("data", targetFolder.resolve("profiles/headphones.xml").readText())
    }

    private fun archive(entryName: String): ByteArrayInputStream {
        val source = File.createTempFile("tar-entry", ".txt").apply {
            writeText("data")
            deleteOnExit()
        }
        val output = ByteArrayOutputStream()
        TarOutputStream(output).use { stream ->
            stream.putNextEntry(TarEntry(source, entryName))
            source.inputStream().use { it.copyTo(stream) }
        }
        return ByteArrayInputStream(output.toByteArray())
    }
}
