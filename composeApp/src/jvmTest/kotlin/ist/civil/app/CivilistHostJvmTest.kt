package ist.civil.app

import ist.civil.app.theme.CivilistColorSchemes
import androidx.compose.ui.graphics.Color
import mobi.giza.compose.defaultAppDataDir
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

/**
 * That civil.ist on the library is the civil.ist people already installed (docs/civilist-fork.md).
 *
 * Each value was a constant in the standalone app. Moving one changes what civil.ist puts on the wire
 * (the client tags, the NIP-46 metadata) or strands every desktop install (the directory).
 */
class CivilistHostJvmTest {

    private val osName: String? = System.getProperty("os.name")

    @AfterTest
    fun restoreOsName() {
        if (osName == null) System.clearProperty("os.name") else System.setProperty("os.name", osName)
    }

    @Test
    fun `civil_ist's values are the constants they replaced`() {
        assertEquals("civil.ist", CivilistHost.appName)
        assertEquals("civil.ist", CivilistHost.clientTag)
        assertEquals("civilist", CivilistHost.keyPackageClientName)
        assertEquals("civil.ist", CivilistHost.remoteSignerClientName)
        assertEquals("https://civil.ist", CivilistHost.remoteSignerClientUrl)
        assertEquals("civilist", CivilistHost.desktopDataDirName)
    }

    @Test
    fun `the desktop directory is civilist on linux, macos and windows, never giza`() {
        for (os in listOf("Linux", "Mac OS X", "Windows 11")) {
            System.setProperty("os.name", os)
            val dir = defaultAppDataDir(CivilistHost.desktopDataDirName)
            assertEquals("civilist", dir.name, "on $os")
            assertNotEquals("giza", dir.name, "on $os")
        }
    }

    @Test
    fun `the screens draw in civil_ist's blue`() {
        assertSame(CivilistColorSchemes, CivilistUi.colorSchemes)
        // docs/civilist-fork.md, D9: the primary is the brand colour itself.
        assertEquals(Color(0xFF2563EB), CivilistColorSchemes.light.primary)
    }
}
