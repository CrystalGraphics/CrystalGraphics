package cgbuildlogic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExpandedArchiveSweepTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun unpacked(name: String, written: Long): File {
        val dir = folder.root.resolve(name)
        dir.resolve("com/a").mkdirs()
        dir.resolve("com/a/B.class").writeText("x")
        dir.resolve("A.txt").writeText("x")
        assertTrue(dir.setLastModified(written))
        return dir
    }

    @Test
    fun removesOnlyWhatIsOlderThanTheCutoff() {
        val now = System.currentTimeMillis()
        val old = unpacked("zip_old", now - 48L * 3600 * 1000)
        val fresh = unpacked("zip_fresh", now)
        val lock = folder.newFile("expanded.lock")
        lock.setLastModified(now - 48L * 3600 * 1000)

        assertEquals(1, sweepExpanded(folder.root, now - 24L * 3600 * 1000))
        assertFalse(old.exists())
        assertTrue(fresh.resolve("com/a/B.class").exists())
        assertTrue(lock.exists())
    }

    @Test
    fun aCopyAnotherBuildHoldsOpenIsLeftWhole() {
        val now = System.currentTimeMillis()
        val old = unpacked("zip_old", now - 48L * 3600 * 1000)
        // java.io's stream, which is what keeps Windows from renaming the folder; elsewhere nothing does
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        java.io.FileInputStream(old.resolve("com/a/B.class")).use {
            assertEquals(0, sweepExpanded(folder.root, now - 24L * 3600 * 1000))
            assertTrue(old.resolve("com/a/B.class").exists())
            assertTrue("a file nobody holds stays too", old.resolve("A.txt").exists())
        }
    }

    @Test
    fun aMissingFolderIsNothingToDo() {
        assertEquals(0, sweepExpanded(folder.root.resolve("none"), System.currentTimeMillis()))
    }
}
