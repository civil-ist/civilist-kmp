package ist.civil.desktop.driver

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import ist.civil.compose.security.DesktopProfileLock
import ist.civil.compose.security.DesktopStoragePermissions
import ist.civil.compose.ui.theme.CivilistTheme
import ist.civil.desktop.PassphraseGate
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.UnixDomainSocketAddress
import java.nio.channels.Channels
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopUiDriverJvmTest {

    private val isPosixFilesystem: Boolean =
        FileSystems.getDefault().supportedFileAttributeViews().contains("posix")

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private fun withDriver(
        isUnlocked: () -> Boolean = { true },
        content: @Composable () -> Unit,
        block: (sockPath: Path, controller: UiDriverController) -> Unit,
    ) {
        val dir = Files.createTempDirectory(Path.of("/tmp"), "giza-drv-")
        val sock = dir.resolve("ui.sock")
        val surface = HeadlessUiDriverSurface(width = 800, height = 600, density = 1.0f, content = content)
        val controller = UiDriverController(surface = surface, isUnlocked = isUnlocked)
        val server = UiDriverServer(socketPath = sock, controller = controller)
        try {
            server.start()
            block(sock, controller)
        } finally {
            runCatching { server.close() }
            runCatching { surface.close() }
            runCatching { Files.deleteIfExists(sock) }
            runCatching { dir.toFile().deleteRecursively() }
        }
    }

    private fun send(sock: Path, req: DriverRequest): DriverResponse {
        SocketChannel.open(UnixDomainSocketAddress.of(sock)).use { ch ->
            val writer = BufferedWriter(OutputStreamWriter(Channels.newOutputStream(ch), StandardCharsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(Channels.newInputStream(ch), StandardCharsets.UTF_8))
            writer.write(json.encodeToString(DriverRequest.serializer(), req))
            writer.newLine()
            writer.flush()
            val line = reader.readLine() ?: error("Driver closed socket without reply")
            return json.decodeFromString(DriverResponse.serializer(), line)
        }
    }

    @Test
    fun `socket permissions are 0600 and ping returns headless info`() {
        withDriver(content = {
            CivilistTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Text("Hello Giza", modifier = Modifier.testTag("greeting"))
                }
            }
        }) { sock, _ ->
            if (isPosixFilesystem) {
                val perms = Files.getPosixFilePermissions(sock)
                assertEquals("rw-------", PosixFilePermissions.toString(perms))
            }

            val ping = send(sock, DriverRequest(cmd = "ping"))
            assertTrue(ping.ok, ping.error ?: "ping failed")
            assertEquals("headless", ping.info?.mode)
            assertEquals(800, ping.info?.width)
            assertEquals(600, ping.info?.height)
        }
    }

    @Test
    fun `tree redacts password fields and type works on value and TextFieldState fields`() {
        var submittedValue = ""
        var submittedState = ""
        var lastKeySeen = ""
        var buttonTaps = 0
        var descTaps = 0
        var xyTaps = 0

        withDriver(content = {
            CivilistTheme {
                var valueText by remember { mutableStateOf("old") }
                var secretText by remember { mutableStateOf("") }
                val tf2State = remember { TextFieldState("init") }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown) {
                                lastKeySeen = ev.key.toString()
                                ev.key == Key.Escape
                            } else {
                                false
                            }
                        },
                ) {
                    OutlinedTextField(
                        value = valueText,
                        onValueChange = { valueText = it },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submittedValue = valueText }),
                        modifier = Modifier.testTag("tf1"),
                    )
                    OutlinedTextField(
                        state = tf2State,
                        modifier = Modifier.testTag("tf2"),
                    )
                    OutlinedTextField(
                        value = secretText,
                        onValueChange = { secretText = it },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.testTag("secret"),
                    )
                    Row {
                        Button(
                            onClick = { buttonTaps++ },
                            modifier = Modifier.testTag("btn-tag"),
                        ) { Text("Tap Me") }
                        Button(
                            onClick = { descTaps++ },
                            modifier = Modifier.semantics { contentDescription = "Desc Action" },
                        ) { Text("Other") }
                        Button(
                            onClick = { xyTaps++ },
                            modifier = Modifier.testTag("btn-xy"),
                        ) { Text("Pointer") }
                    }
                    Text(
                        text = "KeyCatcher",
                        modifier = Modifier.testTag("key-target"),
                    )
                    Button(
                        onClick = { submittedState = tf2State.text.toString() },
                        modifier = Modifier.testTag("read-tf2"),
                    ) { Text("Read TF2") }
                }
            }
        }) { sock, _ ->
            // Type into TextField1 with replace + submit
            val t1 = send(sock, DriverRequest(cmd = "type", tag = "tf1", text = "hello", replace = true, submit = true))
            assertTrue(t1.ok, t1.error ?: "type tf1 failed")
            assertEquals("hello", submittedValue)

            // Type into TextField2 (TextFieldState) with replace and then append
            val t2 = send(sock, DriverRequest(cmd = "type", tag = "tf2", text = "first", replace = true))
            assertTrue(t2.ok, t2.error ?: "type tf2 replace failed")
            val t2b = send(sock, DriverRequest(cmd = "type", tag = "tf2", text = " second", replace = false))
            assertTrue(t2b.ok, t2b.error ?: "type tf2 append failed")
            assertTrue(send(sock, DriverRequest(cmd = "tap", tag = "read-tf2")).ok)
            assertEquals("first second", submittedState)

            // Type into password field and verify tree never exposes plaintext
            val secretPhrase = "super-secret-value-99"
            val ts = send(sock, DriverRequest(cmd = "type", tag = "secret", text = secretPhrase, replace = true))
            assertTrue(ts.ok, ts.error ?: "type secret failed")

            val tree = send(sock, DriverRequest(cmd = "tree"))
            assertTrue(tree.ok)
            val nodes = assertNotNull(tree.nodes)
            val secretNode = nodes.first { it.tag == "secret" }
            assertTrue(secretNode.isPassword)
            assertFalse((secretNode.editableText ?: "").contains("super-secret"))
            assertEquals("***", secretNode.editableText)
            assertFalse(nodes.any { it.text.any { txt -> txt.contains("super-secret") } })

            // Tap by text, desc, and raw pointer x/y
            assertTrue(send(sock, DriverRequest(cmd = "tap", text = "Tap Me")).ok)
            assertEquals(1, buttonTaps)
            assertTrue(send(sock, DriverRequest(cmd = "tap", desc = "Desc Action")).ok)
            assertEquals(1, descTaps)

            val xyNode = nodes.first { it.tag == "btn-xy" }
            val cx = (xyNode.bounds.left + xyNode.bounds.right) / 2f
            val cy = (xyNode.bounds.top + xyNode.bounds.bottom) / 2f
            assertTrue(send(sock, DriverRequest(cmd = "tap", x = cx, y = cy)).ok)
            assertEquals(1, xyTaps)

            // Key dispatch reaches onPreviewKeyEvent
            assertTrue(send(sock, DriverRequest(cmd = "tap", tag = "tf1")).ok)
            assertTrue(send(sock, DriverRequest(cmd = "key", key = "Escape")).ok)
            assertTrue(lastKeySeen.isNotEmpty(), "Expected key event to reach onPreviewKeyEvent")
        }
    }

    @Test
    fun `wait handles delayed appearance, absence, timeout, and screenshot produces valid PNG`() {
        val showDelayed = mutableStateOf(false)
        withDriver(content = {
            CivilistTheme {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (showDelayed.value) {
                        Text("Arrived!", modifier = Modifier.testTag("delayed"))
                    }
                    Button(
                        onClick = { showDelayed.value = false },
                        modifier = Modifier.testTag("hide"),
                    ) { Text("Hide") }
                }
            }
        }) { sock, _ ->
            CoroutineScope(Dispatchers.Default).launch {
                delay(200)
                showDelayed.value = true
            }
            val appeared = send(sock, DriverRequest(cmd = "wait", tag = "delayed", timeoutMs = 3000))
            assertTrue(appeared.ok, appeared.error ?: "wait appear failed")

            assertTrue(send(sock, DriverRequest(cmd = "tap", tag = "hide")).ok)
            val gone = send(sock, DriverRequest(cmd = "wait", tag = "delayed", absent = true, timeoutMs = 3000))
            assertTrue(gone.ok, gone.error ?: "wait absent failed")

            val timedOut = send(sock, DriverRequest(cmd = "wait", tag = "never-there", timeoutMs = 250))
            assertFalse(timedOut.ok)

            val shot = send(sock, DriverRequest(cmd = "screenshot"))
            assertTrue(shot.ok, shot.error ?: "screenshot failed")
            val bytes = Base64.getDecoder().decode(assertNotNull(shot.screenshotBase64))
            assertTrue(bytes.size > 16)
            assertEquals(0x89.toByte(), bytes[0])
            assertEquals('P'.code.toByte(), bytes[1])
            assertEquals('N'.code.toByte(), bytes[2])
            assertEquals('G'.code.toByte(), bytes[3])
        }
    }

    @Test
    fun `PassphraseGate unlock transitions cleanly without leaking passphrase`() {
        val appDir = Files.createTempDirectory("giza-passgate-").toFile()
        DesktopStoragePermissions.prepareApplicationDirectory(appDir)
        val unlocked = AtomicBoolean(false)

        try {
            withDriver(
                isUnlocked = { unlocked.get() },
                content = {
                    var isUnlocked by remember { mutableStateOf(false) }
                    CivilistTheme {
                        if (isUnlocked) {
                            Text("Unlocked Root", modifier = Modifier.testTag("unlocked-root"))
                        } else {
                            PassphraseGate(
                                appDir = appDir,
                                onUnlocked = {
                                    isUnlocked = true
                                    unlocked.set(true)
                                },
                            )
                        }
                    }
                },
            ) { sock, _ ->
                val resp = send(
                    sock,
                    DriverRequest(
                        cmd = "unlock",
                        passphrase = "test-only-passphrase",
                        timeoutMs = 15_000,
                    ),
                )
                assertTrue(resp.ok, resp.error ?: "unlock failed")
                assertEquals(true, resp.info?.unlocked)

                val waitUnlocked = send(sock, DriverRequest(cmd = "wait", tag = "unlocked-root", timeoutMs = 3000))
                assertTrue(waitUnlocked.ok, waitUnlocked.error ?: "unlocked-root missing")

                val tree = send(sock, DriverRequest(cmd = "tree"))
                assertTrue(tree.ok)
                val dumped = tree.nodes.orEmpty().joinToString(" ") {
                    (it.text + listOfNotNull(it.editableText)).joinToString(" ")
                }
                assertFalse(dumped.contains("test-only-passphrase"))
            }
        } finally {
            appDir.deleteRecursively()
        }
    }

    @Test
    fun `parseDriverArgs supports data-dir CLI flag and env fallback`() {
        val fromEnv = parseDriverArgs(
            args = arrayOf("--headless"),
            env = mapOf("GIZA_UI_DRIVER_DATA_DIR" to "/tmp/giza-env-dir"),
        )
        assertTrue(fromEnv.headless)
        assertEquals("/tmp/giza-env-dir", fromEnv.dataDir?.path)

        val fromCli = parseDriverArgs(
            args = arrayOf("--data-dir", "/tmp/giza-cli-dir", "--socket", "/tmp/s.sock"),
            env = mapOf("GIZA_UI_DRIVER_DATA_DIR" to "/tmp/giza-env-dir"),
        )
        assertFalse(fromCli.headless)
        assertEquals("/tmp/giza-cli-dir", fromCli.dataDir?.path)
        assertEquals("/tmp/s.sock", fromCli.socketPath?.toString())
    }

    @Test
    fun `UiDriverServer refuses non-private parent directory and leaves no socket`() {
        if (!isPosixFilesystem) return
        val nonPrivateDir = Files.createTempDirectory(Path.of("/tmp"), "giza-pub-")
        val sock = nonPrivateDir.resolve("ui.sock")
        val surface = HeadlessUiDriverSurface(width = 320, height = 240) { Text("x") }
        val server = UiDriverServer(socketPath = sock, controller = UiDriverController(surface))
        try {
            Files.setPosixFilePermissions(nonPrivateDir, PosixFilePermissions.fromString("rwxr-xr-x"))
            assertFailsWith<SecurityException> {
                server.start()
            }
            assertFalse(Files.exists(sock))
        } finally {
            runCatching { server.close() }
            runCatching { surface.close() }
            nonPrivateDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `DesktopProfileLock enforces single active holder and rejects symlink lock`() {
        val appDir = Files.createTempDirectory("giza-lock-").toFile()
        try {
            val first = DesktopProfileLock.acquire(appDir)
            try {
                assertFailsWith<IllegalStateException> {
                    DesktopProfileLock.acquire(appDir)
                }
            } finally {
                first.close()
            }

            // Re-acquiring succeeds once closed.
            val second = DesktopProfileLock.acquire(appDir)
            second.close()

            // Symlinked lock file is rejected fail-closed.
            val lockPath = appDir.toPath().resolve(DesktopProfileLock.LOCK_FILE_NAME)
            Files.deleteIfExists(lockPath)
            val target = appDir.toPath().resolve("other")
            Files.writeString(target, "x")
            Files.createSymbolicLink(lockPath, target)
            assertFailsWith<SecurityException> {
                DesktopProfileLock.acquire(appDir)
            }
        } finally {
            appDir.deleteRecursively()
        }
    }

    @Test
    fun `quit flushes response before onQuitRequested closes server`() {
        repeat(20) { attempt ->
            val dir = Files.createTempDirectory(Path.of("/tmp"), "giza-quit-")
            if (isPosixFilesystem) {
                Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"))
            }
            val sock = dir.resolve("ui.sock")
            val surface = HeadlessUiDriverSurface(width = 320, height = 240) { Text("x") }
            val quitCalls = AtomicInteger(0)
            val quitInvoked = CountDownLatch(1)
            lateinit var server: UiDriverServer
            val controller = UiDriverController(
                surface = surface,
                onQuitRequested = {
                    quitCalls.incrementAndGet()
                    server.close()
                    quitInvoked.countDown()
                },
            )
            server = UiDriverServer(socketPath = sock, controller = controller)
            try {
                server.start()
                val resp = send(sock, DriverRequest(cmd = "quit"))
                assertTrue(resp.ok, "attempt $attempt quit response was not ok: ${resp.error}")
                assertTrue(quitInvoked.await(5, TimeUnit.SECONDS), "attempt $attempt should invoke onQuitRequested")
                assertEquals(1, quitCalls.get(), "attempt $attempt should invoke onQuitRequested exactly once")
            } finally {
                runCatching { server.close() }
                runCatching { surface.close() }
                runCatching { Files.deleteIfExists(sock) }
                runCatching { dir.toFile().deleteRecursively() }
            }
        }
    }

    private fun startHeadlessDriverChild(appDir: Path, sockPath: Path): Pair<Process, CompletableFuture<String>> {
        val javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val classpath = System.getProperty("java.class.path")
        val process = ProcessBuilder(
            javaBin,
            "-cp",
            classpath,
            "ist.civil.desktop.driver.DesktopUiDriverMainKt",
            "--headless",
            "--data-dir",
            appDir.toString(),
            "--socket",
            sockPath.toString(),
        ).apply {
            redirectErrorStream(true)
        }.start()

        val readyFuture = CompletableFuture<String>()
        Thread {
            runCatching {
                BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).use { reader ->
                    val output = StringBuilder()
                    while (true) {
                        val line = reader.readLine() ?: break
                        output.appendLine(line)
                        if (!readyFuture.isDone && line.startsWith("GIZA_UI_DRIVER_READY ")) {
                            readyFuture.complete(line)
                        }
                    }
                    if (!readyFuture.isDone) {
                        readyFuture.completeExceptionally(
                            IllegalStateException("Child exited before READY:\n$output"),
                        )
                    }
                }
            }.onFailure { err ->
                if (!readyFuture.isDone) {
                    readyFuture.completeExceptionally(err)
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        return process to readyFuture
    }

    @Test
    fun `two-process DesktopProfileLock blocks concurrent child and releases cleanly on quit for restart`() {
        val appDir = Files.createTempDirectory(Path.of("/tmp"), "giza-p2p-")
        if (isPosixFilesystem) {
            Files.setPosixFilePermissions(appDir, PosixFilePermissions.fromString("rwx------"))
        }
        val sockPath = appDir.resolve("ui.sock")
        val processes = mutableListOf<Process>()
        try {
            val (firstProc, firstReady) = startHeadlessDriverChild(appDir, sockPath)
            processes += firstProc
            val readyLine = firstReady.get(45, TimeUnit.SECONDS)
            assertTrue(readyLine.contains("mode=headless"))

            // Cross-process FileChannel.tryLock() blocks acquisition in another JVM.
            assertFailsWith<IllegalStateException> {
                DesktopProfileLock.acquire(appDir.toFile())
            }

            // A second headless child against the same profile fails immediately instead of clobbering.
            val (dupProc, _) = startHeadlessDriverChild(appDir, sockPath)
            processes += dupProc
            assertTrue(dupProc.waitFor(20, TimeUnit.SECONDS))
            assertNotEquals(0, dupProc.exitValue())

            val ping = send(sockPath, DriverRequest(cmd = "ping"))
            assertTrue(ping.ok)
            val quit = send(sockPath, DriverRequest(cmd = "quit"))
            assertTrue(quit.ok)

            assertTrue(firstProc.waitFor(15, TimeUnit.SECONDS))
            assertEquals(0, firstProc.exitValue())

            // Lock is cleanly released after process termination, allowing immediate restart.
            val (restartedProc, restartedReady) = startHeadlessDriverChild(appDir, sockPath)
            processes += restartedProc
            restartedReady.get(45, TimeUnit.SECONDS)
            val ping2 = send(sockPath, DriverRequest(cmd = "ping"))
            assertTrue(ping2.ok)
            val quit2 = send(sockPath, DriverRequest(cmd = "quit"))
            assertTrue(quit2.ok)
            assertTrue(restartedProc.waitFor(15, TimeUnit.SECONDS))
            assertEquals(0, restartedProc.exitValue())
        } finally {
            processes.forEach { proc ->
                if (proc.isAlive) {
                    proc.destroyForcibly()
                }
            }
            appDir.toFile().deleteRecursively()
        }
    }
}
