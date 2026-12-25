package ist.civil.compose.security

import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.extensions.toHex
import okio.FileSystem
import okio.Path
import okio.SYSTEM

/**
 * Crash-durable pending owner erasure queue (`civilist-product-pending-erasure.txt`) stored under
 * the hardened product database key directory.
 *
 * Recorded before [ist.civil.compose.database.CivilistProductDatabase.forgetOwner] touches SQLite
 * so an interrupted or blocked erasure (including a busy WAL checkpoint) is retried on next open
 * even after local credentials have been removed.
 */
object PendingProductErasureStore {
    const val FILE_NAME: String = "civilist-product-pending-erasure.txt"
    const val TEMP_FILE_NAME: String = "civilist-product-pending-erasure.txt.tmp"

    fun recordPendingOwner(dir: Path, owner: HexKey) {
        val normalized = owner.trim().lowercase()
        if (normalized.isEmpty()) return
        withDatabaseKeyDirectoryLock(dir) {
            val current = readOwnersLocked(dir)
            if (normalized in current) return@withDatabaseKeyDirectoryLock
            writeOwnersLocked(dir, current + normalized)
        }
    }

    fun loadPendingOwners(dir: Path): Set<HexKey> =
        withDatabaseKeyDirectoryLock(dir) {
            readOwnersLocked(dir)
        }

    fun clearPendingOwners(dir: Path, owners: Set<HexKey>) {
        if (owners.isEmpty()) return
        val normalized = owners.map { it.trim().lowercase() }.toSet()
        withDatabaseKeyDirectoryLock(dir) {
            val current = readOwnersLocked(dir)
            val remaining = current - normalized
            if (remaining.size == current.size) return@withDatabaseKeyDirectoryLock
            if (remaining.isEmpty()) {
                val target = dir.resolve(FILE_NAME)
                verifyDatabaseKeyFileBeforeRead(target)
                if (FileSystem.SYSTEM.exists(target)) {
                    FileSystem.SYSTEM.delete(target)
                }
            } else {
                writeOwnersLocked(dir, remaining)
            }
        }
    }

    private fun readOwnersLocked(dir: Path): Set<HexKey> {
        val file = dir.resolve(FILE_NAME)
        verifyDatabaseKeyFileBeforeRead(file)
        val bytes = readDatabaseKeyFileNoFollow(file) ?: return emptySet()
        return bytes.decodeToString()
            .lineSequence()
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    private fun writeOwnersLocked(dir: Path, owners: Set<HexKey>) {
        hardenDatabaseKeyDirectory(dir)
        if (!FileSystem.SYSTEM.exists(dir)) {
            FileSystem.SYSTEM.createDirectories(dir)
        }
        hardenDatabaseKeyDirectory(dir)
        val target = dir.resolve(FILE_NAME)
        verifyDatabaseKeyFileBeforeRead(target)
        verifyDatabaseKeyFileBeforeRead(dir.resolve(TEMP_FILE_NAME))
        val payload = owners.sorted().joinToString("\n").encodeToByteArray()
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
