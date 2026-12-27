package ist.civil.desktop

import ist.civil.app.CivilistHost
import ist.civil.desktop.driver.driverProfileDir
import ist.civil.desktop.driver.parseDriverArgs
import mobi.giza.compose.HostLegacyNames
import mobi.giza.compose.defaultAppDataDir
import mobi.giza.compose.security.DesktopProfileLock
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

/**
 * civil.ist and a civil.ist 0.1.x process still running on the same data directory exclude each
 * other, in either order (docs/civilist-fork.md, Phase 10). 0.1.x locked `.civilist-profile.lock`;
 * the library locks `.giza-profile.lock`, and [lockCivilistProfile], which the desktop app and the UI
 * driver both lock through, takes 0.1.x's file too. The 0.1.x process is a JVM of its own, as it
 * would be.
 */
class DesktopLegacyLockJvmTest {

    private val dir: File = Files.createTempDirectory("civilist-legacy-lock").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `civil_ist will not start beside a running 0_1 process`() {
        holdingZeroOneLock(dir) {
            assertFailsWith<IllegalStateException> { lockCivilistProfile(dir) }
        }
        // Once 0.1.x has quit, civil.ist starts, holding both names.
        lockCivilistProfile(dir).close()
    }

    @Test
    fun `a 0_1 process will not start beside civil_ist`() {
        lockCivilistProfile(dir).use {
            assertEquals("BUSY", zeroOneTriesToStart(dir))
        }
        // Once civil.ist has quit, 0.1.x could start again.
        holdingZeroOneLock(dir) {}
    }

    @Test
    fun `the UI driver and a 0_1 process exclude each other on a custom data dir`() {
        val driverDir = driverProfileDir(parseDriverArgs(arrayOf("--data-dir", dir.path), env = emptyMap()))
        assertEquals(dir.absoluteFile, driverDir)
        holdingZeroOneLock(driverDir) {
            assertFailsWith<IllegalStateException> { lockCivilistProfile(driverDir) }
        }
        lockCivilistProfile(driverDir).use {
            assertEquals("BUSY", zeroOneTriesToStart(driverDir))
        }
    }

    /**
     * With no `--data-dir` the driver opens the app's own profile, which the two tests above lock
     * through the same [lockCivilistProfile]. Not locked here: it is the real profile on this machine.
     */
    @Test
    fun `by default the UI driver opens the desktop app's profile`() {
        assertEquals(
            defaultAppDataDir(CivilistHost.desktopDataDirName),
            driverProfileDir(parseDriverArgs(emptyArray(), env = emptyMap())),
        )
    }

    /** The control: without civil.ist's legacy names, the two would both run. */
    @Test
    fun `without the legacy names both would run`() {
        holdingZeroOneLock(dir) {
            DesktopProfileLock.acquire(dir, HostLegacyNames.NONE).close()
        }
    }

    private fun zeroOneLock(profile: File): File =
        File(profile, CivilistHost.legacyNames.desktopProfileLockFileNames.single())

    private fun startZeroOne(profile: File): Process {
        val java = File(System.getProperty("java.home"), "bin/java").absolutePath
        return ProcessBuilder(
            java, "-cp", System.getProperty("java.class.path"),
            ZeroOneLockHolder::class.java.name, zeroOneLock(profile).absolutePath,
        ).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    }

    /** Starts a 0.1.x process while the profile is locked; returns what it printed. */
    private fun zeroOneTriesToStart(profile: File): String? {
        val child = startZeroOne(profile)
        try {
            return child.inputStream.bufferedReader().readLine()
        } finally {
            child.outputStream.close()
            awaitExit(child)
        }
    }

    private fun holdingZeroOneLock(profile: File, block: () -> Unit) {
        val child = startZeroOne(profile)
        try {
            // Blocks until the child holds the lock, or has exited: no sleeping.
            assertEquals("LOCKED", child.inputStream.bufferedReader().readLine())
            block()
        } finally {
            child.outputStream.close()
            awaitExit(child)
        }
    }

    private fun awaitExit(child: Process) {
        if (!child.waitFor(CHILD_EXIT_SECONDS, TimeUnit.SECONDS)) {
            child.destroyForcibly()
            fail("the 0.1.x stand-in did not exit within $CHILD_EXIT_SECONDS s")
        }
    }

    private companion object {
        const val CHILD_EXIT_SECONDS = 30L
    }
}
