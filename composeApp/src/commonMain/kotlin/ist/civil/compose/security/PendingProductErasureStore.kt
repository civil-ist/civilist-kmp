package ist.civil.compose.security

import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.extensions.toHex
import okio.FileSystem
import okio.Path
import okio.SYSTEM

/**
 * Crash-durable pending product erasure queue (`civilist-product-pending-erasure.txt`) stored under
 * the hardened product database key directory.
 *
 * Recorded before any destructive deletion touches credentials, metadata, or SQLite so an
 * interrupted or busy erasure (per-owner forget or whole-database wipe) completes automatically on
 * next open. Cleared via atomic empty-payload durable replacement (temp fsync + atomic rename +
 * parent directory fsync) so cleared markers cannot resurrect after power loss.
 */
object PendingProductErasureStore {
    data class PendingErasureState(
        val wipeAll: Boolean = false,
        val owners: Set<HexKey> = emptySet(),
    ) {
        val isEmpty: Boolean get() = !wipeAll && owners.isEmpty()
    }

    const val FILE_NAME: String = "civilist-product-pending-erasure.txt"
    const val TEMP_FILE_NAME: String = "civilist-product-pending-erasure.txt.tmp"
    const val WIPE_ALL_MARKER: String = "WIPE_ALL"

    fun recordPendingOwner(dir: Path, owner: HexKey) {
        val normalized = owner.trim().lowercase()
        if (normalized.isEmpty()) return
        withDatabaseKeyDirectoryLock(dir) {
            val current = readStateLocked(dir)
            if (normalized in current.owners) return@withDatabaseKeyDirectoryLock
            writeStateLocked(dir, current.copy(owners = current.owners + normalized))
        }
    }

    fun recordPendingWipeAll(dir: Path) {
        withDatabaseKeyDirectoryLock(dir) {
            val current = readStateLocked(dir)
            if (current.wipeAll) return@withDatabaseKeyDirectoryLock
            writeStateLocked(dir, current.copy(wipeAll = true))
        }
    }

    fun loadPendingState(dir: Path): PendingErasureState =
        withDatabaseKeyDirectoryLock(dir) {
            readStateLocked(dir)
        }

    fun loadPendingOwners(dir: Path): Set<HexKey> = loadPendingState(dir).owners

    fun clearPendingState(dir: Path, clearWipeAll: Boolean, owners: Set<HexKey> = emptySet()) {
        if (!clearWipeAll && owners.isEmpty()) return
        val normalized = owners.map { it.trim().lowercase() }.toSet()
        withDatabaseKeyDirectoryLock(dir) {
            val current = readStateLocked(dir)
            val remaining = PendingErasureState(
                wipeAll = current.wipeAll && !clearWipeAll,
                owners = current.owners - normalized,
            )
            if (remaining == current) return@withDatabaseKeyDirectoryLock
            // Replace with an empty payload via durable write (temp fsync + atomic rename +
            // parent-directory fsync) rather than an unfsynced unlink that can resurrect on crash.
            writeStateLocked(dir, remaining)
        }
    }

    fun clearPendingOwners(dir: Path, owners: Set<HexKey>) =
        clearPendingState(dir, clearWipeAll = false, owners = owners)

    private fun readStateLocked(dir: Path): PendingErasureState {
        val file = dir.resolve(FILE_NAME)
        verifyDatabaseKeyFileBeforeRead(file)
        val bytes = readDatabaseKeyFileNoFollow(file) ?: return PendingErasureState()
        var wipeAll = false
        val owners = linkedSetOf<HexKey>()
        for (rawLine in bytes.decodeToString().lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.equals(WIPE_ALL_MARKER, ignoreCase = true)) {
                wipeAll = true
            } else {
                owners += line.lowercase()
            }
        }
        return PendingErasureState(wipeAll = wipeAll, owners = owners)
    }

    private fun writeStateLocked(dir: Path, state: PendingErasureState) {
        hardenDatabaseKeyDirectory(dir)
        if (!FileSystem.SYSTEM.exists(dir)) {
            FileSystem.SYSTEM.createDirectories(dir)
        }
        hardenDatabaseKeyDirectory(dir)
        val target = dir.resolve(FILE_NAME)
        verifyDatabaseKeyFileBeforeRead(target)
        verifyDatabaseKeyFileBeforeRead(dir.resolve(TEMP_FILE_NAME))
        val lines = buildList {
            if (state.wipeAll) add(WIPE_ALL_MARKER)
            addAll(state.owners.sorted())
        }
        val payload = if (lines.isEmpty()) ByteArray(0) else lines.joinToString("\n").encodeToByteArray()
        val suffix = RandomInstance.bytes(8).toHex()
        writeDatabaseKeyFileDurably(
            dir = dir,
            fileName = FILE_NAME,
            temporaryFileName = "$TEMP_FILE_NAME.$suffix",
            bytes = payload,
        )
        hardenDatabaseKeyFile(target)
    }
}
