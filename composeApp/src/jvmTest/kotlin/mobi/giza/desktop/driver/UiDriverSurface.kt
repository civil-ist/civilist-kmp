@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, ComposeToolingApi::class)

package mobi.giza.desktop.driver

import androidx.compose.runtime.tooling.ComposeToolingApi
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skiko.SkiaLayer
import java.awt.Component
import java.awt.Container
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import java.awt.event.MouseEvent
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * Abstraction over a Compose Desktop UI surface so [UiDriverController] can inspect semantics,
 * inject pointer/key events, and capture PNGs uniformly in both windowed and headless modes.
 */
interface UiDriverSurface {
    val mode: String

    fun <T> runOnUiThread(block: () -> T): T

    fun semanticsOwners(): Collection<SemanticsOwner>

    fun pumpFrame()

    fun dispatchPointerClick(xPx: Float, yPx: Float)

    fun dispatchKey(
        keyName: String,
        ctrl: Boolean = false,
        shift: Boolean = false,
        alt: Boolean = false,
        meta: Boolean = false,
    )

    fun capturePng(): ByteArray

    fun currentSize(): Pair<Int, Int>

    fun requestClose()
}

class WindowedUiDriverSurface(
    private val window: ComposeWindow,
    private val onClose: () -> Unit,
) : UiDriverSurface {

    override val mode: String = "windowed"

    override fun <T> runOnUiThread(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) {
            return block()
        }
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait {
            result = runCatching(block)
        }
        return result!!.getOrThrow()
    }

    override fun semanticsOwners(): Collection<SemanticsOwner> = window.semanticsOwners

    override fun pumpFrame() {
        window.renderImmediately()
    }

    override fun dispatchPointerClick(xPx: Float, yPx: Float) {
        val layer = findSkiaLayer(window.contentPane)
            ?: error("Unable to locate SkiaLayer inside ComposeWindow")
        val target: Component = layer.takeIf { it.mouseListeners.isNotEmpty() } ?: layer.canvas
        val transform = layer.graphicsConfiguration?.defaultTransform
        val scaleX = (transform?.scaleX ?: 1.0).coerceAtLeast(0.5)
        val scaleY = (transform?.scaleY ?: 1.0).coerceAtLeast(0.5)
        val xLogical = (xPx / scaleX).toInt().coerceAtLeast(0)
        val yLogical = (yPx / scaleY).toInt().coerceAtLeast(0)
        val now = System.currentTimeMillis()
        val loc = target.locationOnScreenOrNull()
        val xAbs = (loc?.x ?: 0) + xLogical
        val yAbs = (loc?.y ?: 0) + yLogical

        target.dispatchEvent(
            MouseEvent(
                target,
                MouseEvent.MOUSE_MOVED,
                now,
                0,
                xLogical,
                yLogical,
                xAbs,
                yAbs,
                0,
                false,
                MouseEvent.NOBUTTON,
            ),
        )
        target.dispatchEvent(
            MouseEvent(
                target,
                MouseEvent.MOUSE_PRESSED,
                now + 1,
                InputEvent.BUTTON1_DOWN_MASK,
                xLogical,
                yLogical,
                xAbs,
                yAbs,
                1,
                false,
                MouseEvent.BUTTON1,
            ),
        )
        target.dispatchEvent(
            MouseEvent(
                target,
                MouseEvent.MOUSE_RELEASED,
                now + 2,
                0,
                xLogical,
                yLogical,
                xAbs,
                yAbs,
                1,
                false,
                MouseEvent.BUTTON1,
            ),
        )
        target.dispatchEvent(
            MouseEvent(
                target,
                MouseEvent.MOUSE_CLICKED,
                now + 3,
                0,
                xLogical,
                yLogical,
                xAbs,
                yAbs,
                1,
                false,
                MouseEvent.BUTTON1,
            ),
        )
        window.renderImmediately()
    }

    override fun dispatchKey(
        keyName: String,
        ctrl: Boolean,
        shift: Boolean,
        alt: Boolean,
        meta: Boolean,
    ) {
        val layer = findSkiaLayer(window.contentPane)
            ?: error("Unable to locate SkiaLayer inside ComposeWindow")
        val target: Component = layer.takeIf { it.keyListeners.isNotEmpty() } ?: layer.canvas
        val mapped = mapKey(keyName)
        var modifiers = 0
        if (ctrl) modifiers = modifiers or InputEvent.CTRL_DOWN_MASK
        if (shift) modifiers = modifiers or InputEvent.SHIFT_DOWN_MASK
        if (alt) modifiers = modifiers or InputEvent.ALT_DOWN_MASK
        if (meta) modifiers = modifiers or InputEvent.META_DOWN_MASK
        val now = System.currentTimeMillis()
        val awtChar = mapped.awtChar ?: AwtKeyEvent.CHAR_UNDEFINED

        target.dispatchEvent(
            AwtKeyEvent(
                target,
                AwtKeyEvent.KEY_PRESSED,
                now,
                modifiers,
                mapped.awtKeyCode,
                awtChar,
            ),
        )
        if (mapped.awtChar != null && !ctrl && !alt && !meta) {
            target.dispatchEvent(
                AwtKeyEvent(
                    target,
                    AwtKeyEvent.KEY_TYPED,
                    now + 1,
                    modifiers,
                    AwtKeyEvent.VK_UNDEFINED,
                    mapped.awtChar,
                ),
            )
        }
        target.dispatchEvent(
            AwtKeyEvent(
                target,
                AwtKeyEvent.KEY_RELEASED,
                now + 2,
                modifiers,
                mapped.awtKeyCode,
                awtChar,
            ),
        )
        window.renderImmediately()
    }

    override fun capturePng(): ByteArray {
        window.renderImmediately()
        val layer = findSkiaLayer(window.contentPane)
            ?: error("Unable to locate SkiaLayer inside ComposeWindow")
        val bitmap = layer.screenshot()
            ?: error("SkiaLayer.screenshot() returned null (window not realized or not rendered yet)")
        return Image.makeFromBitmap(bitmap).use { img ->
            val data = img.encodeToData(EncodedImageFormat.PNG)
                ?: error("Failed to encode Skia image to PNG")
            data.use { it.bytes }
        }
    }

    override fun currentSize(): Pair<Int, Int> {
        val layer = findSkiaLayer(window.contentPane)
        val transform = layer?.graphicsConfiguration?.defaultTransform
        val scaleX = (transform?.scaleX ?: 1.0)
        val scaleY = (transform?.scaleY ?: 1.0)
        val w = ((layer?.width ?: window.width) * scaleX).toInt().coerceAtLeast(1)
        val h = ((layer?.height ?: window.height) * scaleY).toInt().coerceAtLeast(1)
        return w to h
    }

    override fun requestClose() {
        onClose()
    }

    private fun Component.locationOnScreenOrNull(): java.awt.Point? =
        runCatching { if (isShowing) locationOnScreen else null }.getOrNull()

    private fun findSkiaLayer(component: Component?): SkiaLayer? {
        if (component == null) return null
        if (component is SkiaLayer) return component
        if (component is Container) {
            for (child in component.components) {
                val found = findSkiaLayer(child)
                if (found != null) return found
            }
        }
        return null
    }
}

/**
 * Headless Compose Desktop surface backed by [ImageComposeScene] running on [Dispatchers.Main]
 * (Swing EDT) so `LifecycleRegistry` and Navigation Compose main-thread checks pass without any
 * AWT window, X11, or Wayland display.
 */
class HeadlessUiDriverSurface(
    private val width: Int = 1100,
    private val height: Int = 800,
    density: Float = 1.0f,
    content: @androidx.compose.runtime.Composable () -> Unit,
) : UiDriverSurface, AutoCloseable {

    override val mode: String = "headless"

    private val closed = AtomicBoolean(false)
    private val pumpExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "giza-ui-driver-pump").apply { isDaemon = true }
    }
    private val scene: ImageComposeScene
    private val closeCallbacks = mutableListOf<() -> Unit>()

    init {
        scene = runOnUiThread {
            ImageComposeScene(
                width = width,
                height = height,
                density = Density(density),
                coroutineContext = Dispatchers.Main,
                content = content,
            ).also {
                it.render(System.nanoTime())
            }
        }
        // Pump invalidations on Swing EDT so LaunchedEffect / coroutines advance smoothly.
        pumpExecutor.scheduleAtFixedRate(
            {
                if (!closed.get()) {
                    SwingUtilities.invokeLater {
                        if (!closed.get() && scene.hasInvalidations()) {
                            runCatching { scene.render(System.nanoTime()) }
                        }
                    }
                }
            },
            33L,
            33L,
            TimeUnit.MILLISECONDS,
        )
    }

    fun onCloseRequested(callback: () -> Unit) {
        synchronized(closeCallbacks) {
            closeCallbacks += callback
        }
    }

    override fun <T> runOnUiThread(block: () -> T): T {
        if (closed.get()) error("Headless UI surface is closed")
        if (SwingUtilities.isEventDispatchThread()) {
            return block()
        }
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait {
            result = runCatching(block)
        }
        return result!!.getOrThrow()
    }

    override fun semanticsOwners(): Collection<SemanticsOwner> {
        scene.render(System.nanoTime())
        return scene.semanticsOwners
    }

    override fun pumpFrame() {
        scene.render(System.nanoTime())
    }

    override fun dispatchPointerClick(xPx: Float, yPx: Float) {
        val pos = Offset(xPx, yPx)
        val now = System.currentTimeMillis()
        scene.sendPointerEvent(
            eventType = PointerEventType.Move,
            position = pos,
            timeMillis = now,
        )
        scene.sendPointerEvent(
            eventType = PointerEventType.Press,
            position = pos,
            timeMillis = now + 1,
            button = PointerButton.Primary,
        )
        scene.render(System.nanoTime())
        scene.sendPointerEvent(
            eventType = PointerEventType.Release,
            position = pos,
            timeMillis = now + 2,
            button = PointerButton.Primary,
        )
        scene.render(System.nanoTime())
    }

    override fun dispatchKey(
        keyName: String,
        ctrl: Boolean,
        shift: Boolean,
        alt: Boolean,
        meta: Boolean,
    ) {
        val mapped = mapKey(keyName)
        val down = KeyEvent(
            key = mapped.composeKey,
            type = KeyEventType.KeyDown,
            codePoint = mapped.codePoint,
            isCtrlPressed = ctrl,
            isMetaPressed = meta,
            isAltPressed = alt,
            isShiftPressed = shift,
        )
        val up = KeyEvent(
            key = mapped.composeKey,
            type = KeyEventType.KeyUp,
            codePoint = mapped.codePoint,
            isCtrlPressed = ctrl,
            isMetaPressed = meta,
            isAltPressed = alt,
            isShiftPressed = shift,
        )
        scene.sendKeyEvent(down)
        scene.render(System.nanoTime())
        scene.sendKeyEvent(up)
        scene.render(System.nanoTime())
    }

    override fun capturePng(): ByteArray {
        return scene.render(System.nanoTime()).use { img ->
            val data = img.encodeToData(EncodedImageFormat.PNG)
                ?: error("Failed to encode headless Skia image to PNG")
            data.use { it.bytes }
        }
    }

    override fun currentSize(): Pair<Int, Int> = width to height

    override fun requestClose() {
        val callbacks = synchronized(closeCallbacks) { closeCallbacks.toList() }
        callbacks.forEach { runCatching { it() } }
        close()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        pumpExecutor.shutdownNow()
        runCatching {
            if (SwingUtilities.isEventDispatchThread()) {
                scene.close()
            } else {
                SwingUtilities.invokeAndWait { scene.close() }
            }
        }
    }
}

private data class MappedKey(
    val composeKey: Key,
    val awtKeyCode: Int,
    val awtChar: Char?,
    val codePoint: Int,
)

private fun mapKey(rawName: String): MappedKey {
    val trimmed = rawName.trim()
    return when (trimmed.lowercase()) {
        "enter", "return" -> MappedKey(Key.Enter, AwtKeyEvent.VK_ENTER, '\n', '\n'.code)
        "escape", "esc" -> MappedKey(Key.Escape, AwtKeyEvent.VK_ESCAPE, null, 0)
        "tab" -> MappedKey(Key.Tab, AwtKeyEvent.VK_TAB, '\t', '\t'.code)
        "backspace" -> MappedKey(Key.Backspace, AwtKeyEvent.VK_BACK_SPACE, '\b', '\b'.code)
        "delete", "del" -> MappedKey(Key.Delete, AwtKeyEvent.VK_DELETE, null, 0)
        "up", "arrowup" -> MappedKey(Key.DirectionUp, AwtKeyEvent.VK_UP, null, 0)
        "down", "arrowdown" -> MappedKey(Key.DirectionDown, AwtKeyEvent.VK_DOWN, null, 0)
        "left", "arrowleft" -> MappedKey(Key.DirectionLeft, AwtKeyEvent.VK_LEFT, null, 0)
        "right", "arrowright" -> MappedKey(Key.DirectionRight, AwtKeyEvent.VK_RIGHT, null, 0)
        "home" -> MappedKey(Key.MoveHome, AwtKeyEvent.VK_HOME, null, 0)
        "end" -> MappedKey(Key.MoveEnd, AwtKeyEvent.VK_END, null, 0)
        "pageup" -> MappedKey(Key.PageUp, AwtKeyEvent.VK_PAGE_UP, null, 0)
        "pagedown" -> MappedKey(Key.PageDown, AwtKeyEvent.VK_PAGE_DOWN, null, 0)
        "space", " " -> MappedKey(Key.Spacebar, AwtKeyEvent.VK_SPACE, ' ', ' '.code)
        else -> {
            require(trimmed.length == 1) { "Unsupported key name: '$rawName'" }
            val ch = trimmed[0]
            val vk = AwtKeyEvent.getExtendedKeyCodeForChar(ch.code)
            val composeKey = singleCharComposeKey(ch)
            MappedKey(composeKey, vk, ch, ch.code)
        }
    }
}

private fun singleCharComposeKey(ch: Char): Key = when (ch.lowercaseChar()) {
    'a' -> Key.A
    'b' -> Key.B
    'c' -> Key.C
    'd' -> Key.D
    'e' -> Key.E
    'f' -> Key.F
    'g' -> Key.G
    'h' -> Key.H
    'i' -> Key.I
    'j' -> Key.J
    'k' -> Key.K
    'l' -> Key.L
    'm' -> Key.M
    'n' -> Key.N
    'o' -> Key.O
    'p' -> Key.P
    'q' -> Key.Q
    'r' -> Key.R
    's' -> Key.S
    't' -> Key.T
    'u' -> Key.U
    'v' -> Key.V
    'w' -> Key.W
    'x' -> Key.X
    'y' -> Key.Y
    'z' -> Key.Z
    '0' -> Key.Zero
    '1' -> Key.One
    '2' -> Key.Two
    '3' -> Key.Three
    '4' -> Key.Four
    '5' -> Key.Five
    '6' -> Key.Six
    '7' -> Key.Seven
    '8' -> Key.Eight
    '9' -> Key.Nine
    else -> Key(ch.code.toLong())
}
