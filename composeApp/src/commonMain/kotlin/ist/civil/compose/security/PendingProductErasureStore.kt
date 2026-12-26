package ist.civil.compose.security

import mobi.giza.compose.security.HostDatabaseKeyFiles.withDatabaseKeyDirectoryLock
import mobi.giza.compose.security.HostDatabaseKeyFiles.hardenDatabaseKeyDirectory
import mobi.giza.compose.security.HostDatabaseKeyFiles.verifyDatabaseKeyFileBeforeRead
import mobi.giza.compose.security.HostDatabaseKeyFiles.readDatabaseKeyFileNoFollow
import mobi.giza.compose.security.HostDatabaseKeyFiles.writeDatabaseKeyFileDurably
import mobi.giza.compose.security.HostDatabaseKeyFiles.hardenDatabaseKeyFile
import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import mobi.giza.compose.extensions.toHex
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
        val seq: Long = 0L,
        val wipeAllGeneration: Long = 0L,
        val ownerGenerations: Map<HexKey, Long> = emptyMap(),
    ) {
        val wipeAll: Boolean get() = wipeAllGeneration > 0L
        val owners: Set<HexKey> get() = ownerGenerations.keys
        val isEmpty: Boolean get() = wipeAllGeneration == 0L && ownerGenerations.isEmpty()
    }

    const val FILE_NAME: String = "civilist-product-pending-erasure.txt"
    const val TEMP_FILE_NAME: String = "civilist-product-pending-erasure.txt.tmp"
    const val WIPE_ALL_MARKER: String = "WIPE_ALL"
    private const val SEQ_PREFIX: String = "SEQ:"
    private const val PENDING_WIPE_PREFIX: String = "PENDING_WIPE:"
    private const val PENDING_OWNER_PREFIX: String = "PENDING_OWNER:"

    fun recordPendingOwner(dir: Path, owner: HexKey): Long {
        val normalized = owner.trim().lowercase()
        if (normalized.isEmpty()) return 0L
        return withDatabaseKeyDirectoryLock(dir) {
            val current = readStateLocked(dir)
            val nextSeq = current.seq + 1L
            writeStateLocked(
                dir,
                PendingErasureState(
                    seq = nextSeq,
                    wipeAllGeneration = current.wipeAllGeneration,
                    ownerGenerations = current.ownerGenerations + (normalized to nextSeq),
                ),
            )
            nextSeq
        }
    }

    fun recordPendingWipeAll(dir: Path): Long =
        withDatabaseKeyDirectoryLock(dir) {
            val current = readStateLocked(dir)
            val nextSeq = current.seq + 1L
            writeStateLocked(
                dir,
                PendingErasureState(
                    seq = nextSeq,
                    wipeAllGeneration = nextSeq,
                    ownerGenerations = current.ownerGenerations,
                ),
            )
            nextSeq
        }

    fun loadPendingState(dir: Path): PendingErasureState =
        withDatabaseKeyDirectoryLock(dir) {
            readStateLocked(dir)
        }

    fun loadPendingOwners(dir: Path): Set<HexKey> = loadPendingState(dir).owners

    fun clearPendingState(
        dir: Path,
        servicedWipeGen: Long? = null,
        servicedOwnerGens: Map<HexKey, Long> = emptyMap(),
    ): PendingErasureState {
        val normalizedOwners = servicedOwnerGens.entries.associate { (k, v) -> k.trim().lowercase() to v }
        return withDatabaseKeyDirectoryLock(dir) {
            val current = readStateLocked(dir)
            if (servicedWipeGen == null && normalizedOwners.isEmpty()) return@withDatabaseKeyDirectoryLock current
            val nextWipeGen = if (
                servicedWipeGen != null &&
                current.wipeAllGeneration > 0L &&
                current.wipeAllGeneration <= servicedWipeGen
            ) {
                0L
            } else {
                current.wipeAllGeneration
            }
            val nextOwners = current.ownerGenerations.filter { (owner, gen) ->
                val clearedByWipe = servicedWipeGen != null && gen <= servicedWipeGen
                val clearedByOwner = normalizedOwners[owner]?.let { gen <= it } ?: false
                !clearedByWipe && !clearedByOwner
            }
            val remaining = PendingErasureState(
                seq = current.seq,
                wipeAllGeneration = nextWipeGen,
                ownerGenerations = nextOwners,
            )
            if (remaining == current) return@withDatabaseKeyDirectoryLock current
            // Always replace durably (temp fsync + atomic rename + parent-directory fsync) and
            // preserve SEQ:<n> so generations never reset across clears or restarts.
            writeStateLocked(dir, remaining)
            remaining
        }
    }

    fun clearPendingOwners(dir: Path, owners: Set<HexKey>) {
        if (owners.isEmpty()) return
        clearPendingState(
            dir = dir,
            servicedWipeGen = null,
            servicedOwnerGens = owners.associate { it.trim().lowercase() to Long.MAX_VALUE },
        )
    }

    private fun readStateLocked(dir: Path): PendingErasureState {
        val file = dir.resolve(FILE_NAME)
        verifyDatabaseKeyFileBeforeRead(file)
        val bytes = readDatabaseKeyFileNoFollow(file) ?: return PendingErasureState()
        var seq = 0L
        var wipeAllGen = 0L
        val owners = linkedMapOf<HexKey, Long>()
        for (rawLine in bytes.decodeToString().lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith(SEQ_PREFIX) -> {
                    val parsed = line.removePrefix(SEQ_PREFIX).toLongOrNull() ?: continue
                    if (parsed > seq) seq = parsed
                }
                line.startsWith(PENDING_WIPE_PREFIX) -> {
                    val parsed = line.removePrefix(PENDING_WIPE_PREFIX).toLongOrNull() ?: continue
                    if (parsed > wipeAllGen) wipeAllGen = parsed
                    if (parsed > seq) seq = parsed
                }
                line.startsWith(PENDING_OWNER_PREFIX) -> {
                    val body = line.removePrefix(PENDING_OWNER_PREFIX)
                    val sep = body.lastIndexOf(':')
                    if (sep <= 0) continue
                    val owner = body.substring(0, sep).trim().lowercase()
                    val gen = body.substring(sep + 1).toLongOrNull() ?: continue
                    if (owner.isEmpty()) continue
                    val existing = owners[owner] ?: 0L
                    if (gen > existing) owners[owner] = gen
                    if (gen > seq) seq = gen
                }
                line.equals(WIPE_ALL_MARKER, ignoreCase = true) -> {
                    if (wipeAllGen < 1L) wipeAllGen = 1L
                    if (seq < 1L) seq = 1L
                }
                else -> {
                    val owner = line.lowercase()
                    val existing = owners[owner] ?: 0L
                    if (1L > existing) owners[owner] = 1L
                    if (seq < 1L) seq = 1L
                }
            }
        }
        return PendingErasureState(seq = seq, wipeAllGeneration = wipeAllGen, ownerGenerations = owners)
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
            if (state.seq > 0L) add("$SEQ_PREFIX${state.seq}")
            if (state.wipeAllGeneration > 0L) add("$PENDING_WIPE_PREFIX${state.wipeAllGeneration}")
            for ((owner, gen) in state.ownerGenerations.entries.sortedBy { it.key }) {
                add("$PENDING_OWNER_PREFIX$owner:$gen")
            }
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
