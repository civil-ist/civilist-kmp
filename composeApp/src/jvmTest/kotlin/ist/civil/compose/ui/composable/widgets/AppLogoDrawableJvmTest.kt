package ist.civil.compose.ui.composable.widgets

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.compose_multiplatform
import org.jetbrains.compose.resources.painterResource
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The in-app logo -- `compose-multiplatform.xml`, drawn in the middle of every QR code and as
 * the desktop window's icon -- is the braces from docs/brand/civilist-braces.svg, white on
 * civil.ist's blue.
 *
 * The drawable is generated (docs/scripts/app-icons.py), and nothing else would notice it
 * going wrong: a QR code with the wrong mark in it still scans. So this samples it where the
 * master is unambiguous -- each point sits in the middle of a 7 px patch of one colour in
 * ImageMagick's 256 px render of the master (the braces' strokes are 12 px wide there) --
 * and asks for the master's colour back:
 *
 *  - white in each brace's stem, above and below its point, which a dropped, recoloured or
 *    mirrored mark changes;
 *  - blue between the braces, which a mark whose outlines closed into one shape changes;
 *  - blue in the corner, which a dropped background changes.
 *
 * The test density is 1, so 256.dp is 256 pixels and the points are the render's own.
 * See docs/civilist-fork.md, Phase 5. (It was the sphinx on black, docs/giza-app-icon.md.)
 */
@OptIn(ExperimentalTestApi::class)
class AppLogoDrawableJvmTest {

    // The brand's own two colours, which the drawable is checked against.
    private val white = Color(0xFFFFFFFF)
    private val blue = Color(0xFF2563EB)

    private val expected = listOf(
        Triple("the left brace, above its point", Point(98, 95), white),
        Triple("the left brace, below its point", Point(98, 160), white),
        Triple("the right brace, above its point", Point(157, 95), white),
        Triple("the right brace, below its point", Point(157, 160), white),
        Triple("between the braces", Point(128, 128), blue),
        Triple("the corner", Point(10, 10), blue),
    )

    @Test
    fun `the logo is the braces on blue`() = runDesktopComposeUiTest(width = 256, height = 256) {
        setContent {
            Image(
                painter = painterResource(Res.drawable.compose_multiplatform),
                contentDescription = null,
                modifier = Modifier.size(256.dp).testTag(Logo),
            )
        }

        // A resource painter is empty until the file has been read, which happens off the
        // composition. Wait for the background to arrive rather than for idleness.
        waitUntil(timeoutMillis = 10_000) {
            onNodeWithTag(Logo).captureToImage().toPixelMap()[10, 10].alpha > 0.99f
        }

        val pixels = onNodeWithTag(Logo).captureToImage().toPixelMap()
        expected.forEach { (where, at, colour) ->
            val seen = pixels[at.x, at.y]
            assertTrue(seen.near(colour), "$where at (${at.x}, ${at.y}): expected $colour, saw $seen")
        }
    }

    private data class Point(val x: Int, val y: Int)

    /** Within two 8-bit steps per channel, for antialiasing and colour-space rounding. */
    private fun Color.near(other: Color) =
        abs(red - other.red) < 2.5f / 255 &&
            abs(green - other.green) < 2.5f / 255 &&
            abs(blue - other.blue) < 2.5f / 255

    private companion object {
        const val Logo = "logo"
    }
}
