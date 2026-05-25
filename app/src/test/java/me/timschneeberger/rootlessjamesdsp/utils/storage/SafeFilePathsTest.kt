package me.timschneeberger.rootlessjamesdsp.utils.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafeFilePathsTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun archiveEntry_acceptsNestedFileWithinRoot() {
        val root = temporaryFolder.newFolder("restore")

        val result = SafeFilePaths.archiveEntry(root, "profiles/headphones/profile.json")

        assertEquals(root.resolve("profiles/headphones/profile.json").canonicalFile, result)
    }

    @Test
    fun archiveEntry_rejectsParentTraversal() {
        val root = temporaryFolder.newFolder("restore")

        assertNull(SafeFilePaths.archiveEntry(root, "profiles/../../../shared_prefs/dsp_attack.xml"))
    }

    @Test
    fun archiveEntry_rejectsAbsolutePath() {
        val root = temporaryFolder.newFolder("restore")

        assertNull(SafeFilePaths.archiveEntry(root, requireNotNull(root.parentFile).resolve("attack").absolutePath))
    }

    @Test
    fun directChild_rejectsNestedOrTraversingDisplayNames() {
        val root = temporaryFolder.newFolder("library")

        assertNull(SafeFilePaths.directChild(root, "../attack.irs"))
        assertNull(SafeFilePaths.directChild(root, "subdir/attack.irs"))
    }

    @Test
    fun directChild_acceptsOrdinaryAssetName() {
        val root = temporaryFolder.newFolder("library")

        val result = SafeFilePaths.directChild(root, "headphones.irs")

        assertEquals(root.resolve("headphones.irs").canonicalFile, result)
    }
}
