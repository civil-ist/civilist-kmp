package ist.civil.desktop

import ist.civil.app.CivilistHost
import mobi.giza.compose.HostLegacyNames
import mobi.giza.compose.security.DesktopProfileLock
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * civil.ist's desktop app and a civil.ist 0.1.x process still running on the same data directory
 * exclude each other (docs/civilist-fork.md, Phase 10). 0.1.x locked `.civilist-profile.lock`; the
 * library locks `.giza-profile.lock`, and `Main.kt` passes `CivilistHost.legacyNames` so it takes
 * 0.1.x's file too. The 0.1.x process is a JVM of its own, as it would be.
 */
class DesktopLegacyLockJvmTest {

    private val dir: File = Files.createTempDirectory("civilist-legacy-lock").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `civil_ist will not start beside a running 0_1 process`() {
        holdingZeroOneLock {
            assertFailsWith<IllegalStateException> { DesktopProfileLock.acquire(dir, CivilistHost.legacyNames) }
        }
        // Once 0.1.x has quit, civil.ist starts, holding both names.
        DesktopProfileLock.acquire(dir, CivilistHost.legacyNames).close()
    }

    /** The control: without civil.ist's legacy names, the two would both run. */
    @Test
    fun `without the legacy names both would run`() {
        holdingZeroOneLock {
            DesktopProfileLock.acquire(dir, HostLegacyNames.NONE).close()
        }
    }

    private fun holdingZeroOneLock(block: () -> Unit) {
        val legacyLock = File(dir, CivilistHost.legacyNames.desktopProfileLockFileNames.single())
        val java = File(System.getProperty("java.home"), "bin/java").absolutePath
        val child = ProcessBuilder(
            java, "-cp", System.getProperty("java.class.path"),
            ZeroOneLockHolder::class.java.name, legacyLock.absolutePath,
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        try {
            // Blocks until the child holds the lock: no sleeping.
            assertEquals("LOCKED", child.inputStream.bufferedReader().readLine())
            block()
        } finally {
            child.outputStream.close()
            child.waitFor()
        }
    }
}
