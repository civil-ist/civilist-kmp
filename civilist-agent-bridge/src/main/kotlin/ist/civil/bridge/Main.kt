package ist.civil.bridge

import co.touchlab.kermit.Logger
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import ist.civil.compose.extensions.QuartzLogRedaction

fun main(args: Array<String>) {
    QuartzLogRedaction.install()
    var profilesRoot = Path.of("/var/lib/hermes-profiles")
    // brand-exempt: the socket path deployments of the bridge already use (docs/civilist-fork.md)
    var socketPath = Path.of("/run/giza-agent-bridge/bridge.sock")

    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--profiles-root" -> {
                profilesRoot = Path.of(args.getOrNull(i + 1) ?: error("Missing value for --profiles-root"))
                i += 2
            }
            "--socket" -> {
                socketPath = Path.of(args.getOrNull(i + 1) ?: error("Missing value for --socket"))
                i += 2
            }
            else -> error("Unknown argument: ${args[i]}")
        }
    }

    val logger = Logger.withTag("civilist-agent-bridge")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val transport = KtorBridgeNostrTransport(scope)
    val ipcServer = BridgeIpcServer(
        socketPath = socketPath,
        profilesRoot = profilesRoot,
        transport = transport,
        scope = scope,
    )

    val shutdownLatch = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            try {
                runBlocking {
                    try {
                        ipcServer.stop()
                    } catch (t: Throwable) {
                        logger.e("Error stopping IPC server during shutdown", t)
                    } finally {
                        runCatching { transport.close() }
                            .onFailure { logger.w("Error closing Nostr transport during shutdown: ${it.message}") }
                    }
                }
            } finally {
                scope.cancel()
                shutdownLatch.countDown()
            }
        }
    )

    runBlocking {
        ipcServer.startServer()
        ipcServer.loadExistingProfiles()
    }
    logger.i("civilist-agent-bridge running (profilesRoot=$profilesRoot, socket=$socketPath)")
    shutdownLatch.await()
}
