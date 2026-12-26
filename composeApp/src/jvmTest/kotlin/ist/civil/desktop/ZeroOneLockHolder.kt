package ist.civil.desktop

import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * Stands in for a civil.ist 0.1.x desktop process: it locks `.civilist-profile.lock` the way 0.1.x's
 * `DesktopProfileLock` did (the whole file, through `FileChannel.tryLock`), prints `LOCKED`, and holds
 * it until its standard input closes. Run by [DesktopLegacyLockJvmTest] in a JVM of its own, because a
 * file lock excludes processes, not threads.
 */
object ZeroOneLockHolder {
    @JvmStatic
    fun main(args: Array<String>) {
        val channel = FileChannel.open(
            Path.of(args.single()),
            StandardOpenOption.CREATE,
            StandardOpenOption.READ,
            StandardOpenOption.WRITE,
        )
        val lock = checkNotNull(channel.tryLock()) { "the 0.1.x lock was already held" }
        println("LOCKED")
        System.out.flush()
        while (System.`in`.read() != -1) Unit
        lock.release()
        channel.close()
    }
}
