package ist.civil.compose

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The desktop data directory is named `civilist` on every OS, and never `giza`, which is
 * Giza's, or `curated`, which is Bennu's. A civil.ist build that opened either would run
 * that app's database and key store under another schema (docs/civilist-fork.md, Phase 2).
 * Nothing on screen shows the name, so it is checked here.
 */
class AppDirJvmTest {

    private val osName: String? = System.getProperty("os.name")

    @AfterTest
    fun restoreOsName() {
        if (osName == null) System.clearProperty("os.name") else System.setProperty("os.name", osName)
    }

    @Test
    fun `the directory is civilist on linux, macos and windows`() {
        for (os in listOf("Linux", "Mac OS X", "Windows 11")) {
            System.setProperty("os.name", os)
            assertEquals("civilist", defaultCivilistDir().name, "on $os")
        }
    }
}
