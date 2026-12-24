package ist.civil.desktop.driver

import kotlinx.serialization.json.Json
import ist.civil.compose.security.DesktopStoragePermissions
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
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local-only newline-delimited JSON server over a verified `0600` Unix domain socket inside a
 * verified private (`0700` on POSIX) non-symlink parent directory.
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
        if (Files.isSymbolicLink(absPath)) {
            throw SecurityException("Refusing to bind UI driver socket on symlink: $absPath")
        }

        val parent = absPath.parent
            ?: throw SecurityException("UI driver socket path must have a parent directory: $absPath")
        if (Files.isSymbolicLink(parent)) {
            throw SecurityException("Refusing to bind UI driver socket in symlinked directory: $parent")
        }
        if (!Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) {
            DesktopStoragePermissions.createPrivateDirectory(parent)
        } else if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            throw SecurityException("UI driver socket parent path is not a directory: $parent")
        }
        if (supportsPosix()) {
            val parentPerms = Files.getPosixFilePermissions(parent, LinkOption.NOFOLLOW_LINKS)
            val nonOwner = parentPerms.filter {
                it.name.startsWith("GROUP_") || it.name.startsWith("OTHERS_")
            }
            if (nonOwner.isNotEmpty()) {
                throw SecurityException(
                    "Refusing to bind UI driver socket in non-private directory ($parentPerms): $parent",
                )
            }
        }

        if (Files.exists(absPath, LinkOption.NOFOLLOW_LINKS)) {
            val active = runCatching {
                SocketChannel.open(UnixDomainSocketAddress.of(absPath)).use { true }
            }.getOrDefault(false)
            check(!active) { "Another Giza UI driver is already listening at $absPath" }
            Files.deleteIfExists(absPath)
        }

        serverChannel = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        try {
            serverChannel.bind(UnixDomainSocketAddress.of(absPath))
            if (supportsPosix()) {
                val expected = PosixFilePermissions.fromString("rw-------")
                Files.setPosixFilePermissions(absPath, expected)
                val actual = Files.getPosixFilePermissions(absPath, LinkOption.NOFOLLOW_LINKS)
                if (actual != expected) {
                    throw SecurityException(
                        "UI driver socket permissions mismatch: expected $expected, got $actual",
                    )
                }
            }
        } catch (t: Throwable) {
            runCatching { serverChannel.close() }
            runCatching { Files.deleteIfExists(absPath) }
            throw t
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

    private fun supportsPosix(): Boolean =
        FileSystems.getDefault().supportedFileAttributeViews().contains("posix")

    private fun handleClient(channel: SocketChannel) {
        channel.use { ch ->
            val reader = BufferedReader(InputStreamReader(Channels.newInputStream(ch), StandardCharsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(Channels.newOutputStream(ch), StandardCharsets.UTF_8))
            while (running.get()) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val (response, afterFlush) = runCatching {
                    val request = json.decodeFromString(DriverRequest.serializer(), line)
                    controller.handleRequest(request)
                }.getOrElse { err ->
                    DriverResponse(ok = false, error = "Invalid request: ${err.message}") to null
                }
                val encoded = json.encodeToString(DriverResponse.serializer(), response)
                writer.write(encoded)
                writer.newLine()
                writer.flush()
                if (afterFlush != null) {
                    runCatching { ch.shutdownOutput() }
                    afterFlush.invoke()
                    break
                }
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
