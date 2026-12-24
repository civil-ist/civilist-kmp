package mobi.giza.compose.nostr.media

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Files being written for an attachment whose row is not recorded yet. docs/p2p-media-webtorrent.md,
 * D9.
 *
 * Whether a file is still wanted is read off the rows that name it, and between a send or a fetch
 * writing a file and recording its row there is none. The same file can be another attachment's,
 * since a file is named by its hash, so without this the sweeper could find it unused and delete
 * it under the writer. A writer holds its paths for as long as that gap lasts; the sweeper leaves a
 * claimed path alone, and the next sweep looks again.
 */
object MediaFileClaims {
    private val mutex = Mutex()
    private val claims = mutableMapOf<String, Int>()

    /** Runs [block] with [paths] claimed. Claims count, so two writers of one file both hold it. */
    suspend fun <T> holding(paths: Collection<String>, block: suspend () -> T): T {
        mutex.withLock { paths.forEach { claims[it] = (claims[it] ?: 0) + 1 } }
        try {
            return block()
        } finally {
            mutex.withLock {
                paths.forEach { path ->
                    val left = (claims[path] ?: 1) - 1
                    if (left <= 0) claims.remove(path) else claims[path] = left
                }
            }
        }
    }

    suspend fun isClaimed(path: String): Boolean = mutex.withLock { path in claims }
}
