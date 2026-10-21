package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import me.timschneeberger.rootlessjamesdsp.liveprog.EelParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveprogSourceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun rejectsMalformedUtf8InsteadOfReplacingBytes() {
        val file = temporary.newFile("malformed.eel").apply {
            writeBytes(byteArrayOf(0x40, 0x73, 0x61, 0x6d, 0x70, 0x6c, 0x65, 10, 0xc0.toByte(), 0xaf.toByte()))
        }
        val parser = EelParser()
        assertFalse(parser.load(file.path))
        assertFalse(parser.isFileLoaded)
        assertNull(parser.contents)
    }

    @Test fun rejectsEmbeddedNulBeforeParsing() {
        val file = temporary.newFile("nul.eel").apply { writeText("@sample\nspl0 = 1;\u0000spl0 = 0;") }
        assertFalse(EelParser().load(file.path))
    }

    @Test fun roundTripsExactUtf8CrLfAndSupplementaryUnicode() {
        val bytes = "// 🦊 café\r\n@init\r\nx=1;\r\n@sample\r\nspl0*=x;\r\n".toByteArray()
        val file = temporary.newFile("exact.eel").apply { writeBytes(bytes) }
        val parser = EelParser()
        assertTrue(parser.load(file.path))
        assertArrayEquals(bytes, parser.contents!!.toByteArray())
        assertTrue(parser.save())
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun failedSaveReturnsFalseAndRetainsUnsavedContents() {
        val file = temporary.newFile("save.eel").apply { writeText("@sample\nspl0=1;") }
        val parser = EelParser().apply { assertTrue(load(file.path)); contents = "@sample\nspl0=2;" }
        assertTrue(file.delete()); assertTrue(file.mkdir())
        assertFalse(parser.save())
        assertEquals("@sample\nspl0=2;", parser.contents)
    }

    @Test fun invalidEditorTextDoesNotTruncateExistingFile() {
        val file = temporary.newFile("invalid-editor.eel").apply { writeText("@sample\nspl0=1;") }
        val original = file.readBytes()
        val parser = EelParser().apply { assertTrue(load(file.path)); contents = "@sample\n\uD800" }
        assertFalse(parser.save())
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun directoryReadIsAnOrdinaryLoadFailure() {
        assertFalse(EelParser().load(temporary.newFolder("not-a-script").path))
    }
    @Test fun failedReplacementPreservesActiveProgramAndDoesNotDisable() {
        val valid = temporary.newFile("active.eel").apply { writeText("@sample\nspl0=0.25;") }
        var active = "previous program"
        var disables = 0
        val disable = { disables++; active = "disabled"; true }
        val submit = { source: LiveprogSource -> active = source.text; true }
        assertTrue(loadLiveprogFile(true, valid.path, disable, submit))
        assertEquals("@sample\nspl0=0.25;", active)
        val invalid = temporary.newFile("replacement.eel").apply { writeBytes(byteArrayOf(0xff.toByte())) }
        for (path in listOf(valid.path + ".missing", temporary.newFolder("directory").path, invalid.path)) {
            assertFalse(loadLiveprogFile(true, path, disable, submit))
            assertEquals("@sample\nspl0=0.25;", active)
        }
        assertEquals(0, disables)
    }

    @Test fun explicitDisableWorksWithoutReadingSelectedFile() {
        var disabled = false
        assertTrue(loadLiveprogFile(false, "missing.eel", { disabled = true; true }, { fail("Must not submit"); false }))
        assertTrue(disabled)
    }

    @Test fun submittedSourceOwnsExactBytes() {
        val bytes = "// 🦊\r\n@sample\r\nspl0=1;".toByteArray()
        val source = LiveprogSource.fromBytes(bytes)
        bytes.fill(0)
        val copy = source.copyBytes(); copy.fill(0)
        assertArrayEquals("// 🦊\r\n@sample\r\nspl0=1;".toByteArray(), source.copyBytes())
    }
    @Test fun restoringDefaultsReportsSaveFailure() {
        val file = temporary.newFile("defaults.eel").apply { writeText("gain:.5<0,1>Gain\n@init\ngain=.75;") }
        val parser = EelParser().apply { assertTrue(load(file.path)) }
        assertTrue(file.delete()); assertTrue(file.mkdir())
        assertFalse(parser.restoreDefaults())
    }
}
