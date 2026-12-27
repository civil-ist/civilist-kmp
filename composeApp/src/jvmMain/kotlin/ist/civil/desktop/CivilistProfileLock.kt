package ist.civil.desktop

import ist.civil.app.CivilistHost
import mobi.giza.compose.security.DesktopProfileLock
import java.io.File

/**
 * Locks a civil.ist profile directory against every other process that opens it: the library's
 * `.giza-profile.lock` and the `.civilist-profile.lock` civil.ist 0.1.x took, so neither this build
 * nor a 0.1.x process still running can open the profile while the other has it. The desktop app and
 * the UI driver both lock through here; never call [DesktopProfileLock.acquire] without
 * [CivilistHost.legacyNames]. Throws [IllegalStateException] when either lock is held.
 */
fun lockCivilistProfile(dir: File): DesktopProfileLock = DesktopProfileLock.acquire(dir, CivilistHost.legacyNames)
