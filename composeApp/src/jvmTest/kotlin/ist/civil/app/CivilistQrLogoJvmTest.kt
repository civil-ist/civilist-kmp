package ist.civil.app

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import ist.civil.app.resources.Res
import ist.civil.app.resources.civilist_logo
import mobi.giza.compose.ui.extension.HostQrLogo
import org.jetbrains.compose.resources.painterResource
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * civil.ist's QR codes carry its braces, not the library's mark (giza-kmp #173). Compared by the
 * pixels each mark draws, so the library's artwork in civil.ist's wrapper would fail.
 */
@OptIn(ExperimentalTestApi::class)
class CivilistQrLogoJvmTest {
    @Test
    fun `civil_ist's QR mark draws its braces, not the library's default`() = runDesktopComposeUiTest(200, 200) {
        lateinit var civilist: Painter
        lateinit var braces: Painter
        lateinit var library: Painter
        setContent {
            civilist = CivilistQrLogo.painter()
            braces = painterResource(Res.drawable.civilist_logo)
            library = HostQrLogo.Default.painter()
        }
        waitForIdle()

        val drawn = pixels(civilist)
        assertTrue(drawn.any { it != 0 }, "the mark should draw something")
        assertContentEquals(pixels(braces), drawn, "the mark should be civil.ist's braces")
        assertFalse(pixels(library).contentEquals(drawn), "the mark should not be the library's")
    }

    private fun pixels(painter: Painter, side: Int = 64): IntArray {
        val bitmap = ImageBitmap(side, side)
        val size = Size(side.toFloat(), side.toFloat())
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), size) {
            with(painter) { draw(size) }
        }
        val map = bitmap.toPixelMap()
        return IntArray(side * side) { i -> map[i % side, i / side].toArgb() }
    }
}
