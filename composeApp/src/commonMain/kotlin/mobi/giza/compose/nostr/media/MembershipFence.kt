package mobi.giza.compose.nostr.media

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The line between a member's removal and what this device does with them about a torrent.
 * docs/p2p-media-webtorrent.md, D4.
 *
 * An effect is something that cannot be taken back: a wrap carrying this device's network
 * addresses on its way to someone, or someone's signal handed to libtorrent. Each runs through
 * [admit], with the person it concerns.
 *
 * [membersAre] is told a room's members wherever a commit changes them, before the change is
 * written to the database. From that moment nobody who left is admitted, and any of their effects
 * already running is cancelled. It returns only once those effects have finished, so once it has
 * returned no effect for someone removed is still in progress. An effect admitted before a removal
 * is cut short by it, where it has not already finished; one that would come after never starts.
 *
 * A room this process has not seen a commit for has no entry. Then the database's roster, which
 * the caller checks before [admit], is all there is to go by. An entry is only ever stricter than
 * that roster: a member must be in both.
 */
class MembershipFence {
    private val lock = Mutex()
    private val members = mutableMapOf<String, Set<HexKey>>()
    private val running = mutableSetOf<Running>()

    private class Running(val chatRoomId: String, val key: HexKey, val job: Job)

    /**
     * Runs [effect] for [key] in [chatRoomId] unless they are known to have left, or leave while
     * it runs. Null when it did not run, or was cut short by their removal.
     */
    suspend fun <T> admit(chatRoomId: String, key: HexKey, effect: suspend () -> T): T? = coroutineScope {
        val lowered = key.lowercase()
        val job = async(start = CoroutineStart.LAZY) { effect() }
        val entry = Running(chatRoomId, lowered, job)
        val admitted = lock.withLock {
            val known = members[chatRoomId]
            (known == null || lowered in known).also { if (it) running += entry }
        }
        if (!admitted) {
            job.cancel()
            return@coroutineScope null
        }
        try {
            job.await()
        } catch (e: CancellationException) {
            // The caller's own cancellation goes on up; the effect's, by a removal, is a null.
            currentCoroutineContext().ensureActive()
            null
        } finally {
            withContext(NonCancellable) { lock.withLock { running -= entry } }
        }
    }

    /**
     * [chatRoomId]'s members are now [current]. Anyone not among them is admitted no more, and
     * whatever was running for them is cancelled and waited for before this returns.
     */
    suspend fun membersAre(chatRoomId: String, current: Collection<HexKey>) {
        val now = current.map { it.lowercase() }.toSet()
        val leaving = lock.withLock {
            members[chatRoomId] = now
            running.filter { it.chatRoomId == chatRoomId && it.key !in now }
        }
        leaving.forEach { it.job.cancel() }
        leaving.forEach { it.job.join() }
    }

    companion object {
        /** The process's fence: commits are applied once per process, whichever identity runs. */
        val shared = MembershipFence()
    }
}
