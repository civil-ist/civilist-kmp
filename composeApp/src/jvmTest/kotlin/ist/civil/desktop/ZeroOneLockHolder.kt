package ist.civil.desktop

import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.system.exitProcess

/**
 * Stands in for a civil.ist 0.1.x desktop process: it locks `.civilist-profile.lock` the way 0.1.x's
 * `DesktopProfileLock` did (the whole file, through `FileChannel.tryLock`). Holding it, it prints
 * `LOCKED` and keeps it until its standard input closes; finding it held, as 0.1.x would refuse to
 * start, it prints `BUSY` and exits. Run by [DesktopLegacyLockJvmTest] in a JVM of its own, because a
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
        val lock = channel.tryLock()
        if (lock == null) {
            println("BUSY")
            System.out.flush()
            channel.close()
            exitProcess(3)
        }
        println("LOCKED")
        System.out.flush()
        while (System.`in`.read() != -1) Unit
        lock.release()
        channel.close()
    }
}
