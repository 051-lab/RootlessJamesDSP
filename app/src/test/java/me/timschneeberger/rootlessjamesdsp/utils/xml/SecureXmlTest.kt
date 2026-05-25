package me.timschneeberger.rootlessjamesdsp.utils.xml

import org.junit.Assert.assertEquals
import org.junit.Test
import org.xml.sax.SAXException
import java.io.ByteArrayInputStream

class SecureXmlTest {
    @Test
    fun parse_readsNormalPreferenceXml() {
        val xml = """<map><string name="liveprog_file">Liveprog/demo.eel</string></map>"""

        val document = SecureXml.parse(ByteArrayInputStream(xml.toByteArray()))

        assertEquals("Liveprog/demo.eel", document.getElementsByTagName("string").item(0).textContent)
    }

    @Test(expected = SAXException::class)
    fun parse_rejectsDocumentsWithExternalEntities() {
        val xml = """
            <!DOCTYPE map [<!ENTITY payload SYSTEM "file:///etc/passwd">]>
            <map><string name="liveprog_file">&payload;</string></map>
        """.trimIndent()

        SecureXml.parse(ByteArrayInputStream(xml.toByteArray()))
    }
}
