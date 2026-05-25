package me.timschneeberger.rootlessjamesdsp.utils.storage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CacheReleasePathTest {
    private lateinit var releaseDir: File

    @Before
    fun setUp() {
        releaseDir = Files.createTempDirectory("releases").toFile()
    }

    @After
    fun tearDown() {
        releaseDir.deleteRecursively()
    }

    @Test
    fun resolveReleaseFile_acceptsDirectApkFilename() {
        val resolved = Cache.resolveReleaseFile(releaseDir, "123.apk")

        assertEquals(File(releaseDir, "123.apk").canonicalFile, resolved)
    }

    @Test
    fun resolveReleaseFile_rejectsPathsOutsideReleaseDirectory() {
        assertNull(Cache.resolveReleaseFile(releaseDir, "../secret.apk"))
        assertNull(Cache.resolveReleaseFile(releaseDir, "nested/secret.apk"))
    }

    @Test
    fun resolveReleaseFile_rejectsNonApkFiles() {
        assertNull(Cache.resolveReleaseFile(releaseDir, "settings.xml"))
    }
}
