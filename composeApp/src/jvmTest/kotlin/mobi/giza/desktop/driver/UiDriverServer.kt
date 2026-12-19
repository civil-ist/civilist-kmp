package mobi.giza.desktop.driver

import kotlinx.serialization.json.Json
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local-only newline-delimited JSON server over a `0600` Unix domain socket.
 *
 * Strictly lives in `jvmTest` — never packaged in `jvmMain` or `createDistributable`.
 */
class UiDriverServer(
    val socketPath: Path,
    private val controller: UiDriverController,
) : Closeable {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val running = AtomicBoolean(false)
    private lateinit var serverChannel: ServerSocketChannel
    private lateinit var acceptThread: Thread
    private val clientPool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "giza-ui-driver-client").apply { isDaemon = true }
    }

    fun start() {
        val absPath = socketPath.toAbsolutePath().normalize()
        val pathBytes = absPath.toString().toByteArray(StandardCharsets.UTF_8).size
        require(pathBytes <= 103) {
            "Unix domain socket path exceeds portable length limit ($pathBytes > 103 bytes): $absPath"
        }

        val parent = absPath.parent
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent)
            runCatching {
                Files.setPosixFilePermissions(parent, PosixFilePermissions.fromString("rwx------"))
            }
        }

        if (Files.exists(absPath)) {
            val active = runCatching {
                SocketChannel.open(UnixDomainSocketAddress.of(absPath)).use { true }
            }.getOrDefault(false)
            check(!active) { "Another Giza UI driver is already listening at $absPath" }
            Files.deleteIfExists(absPath)
        }

        serverChannel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        serverChannel.bind(UnixDomainSocketAddress.of(absPath))
        runCatching {
            Files.setPosixFilePermissions(absPath, PosixFilePermissions.fromString("rw-------"))
        }

        running.set(true)
        acceptThread = Thread(
            {
                while (running.get()) {
                    val client = runCatching { serverChannel.accept() }.getOrNull() ?: break
                    clientPool.submit { handleClient(client) }
                }
            },
            "giza-ui-driver-accept",
        ).apply {
            isDaemon = true
            start()
        }
    }

    private fun handleClient(channel: SocketChannel) {
        channel.use { ch ->
            val reader = BufferedReader(InputStreamReader(Channels.newInputStream(ch), StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(Channels.newOutputStream(ch), StandardCharsets.UTF_8))
            while (running.get()) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val response = runCatching {
                    val request = json.decodeFromString(DriverRequest.serializer(), line)
                    controller.handle(request)
                }.getOrElse { err ->
                    DriverResponse(ok = false, error = "Invalid request: ${err.message}")
                }
                val encoded = json.encodeToString(DriverResponse.serializer(), response)
                writer.write(encoded)
                writer.newLine()
                writer.flush()
            }
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverChannel.close() }
        clientPool.shutdownNow()
        runCatching { Files.deleteIfExists(socketPath.toAbsolutePath().normalize()) }
    }
}
