package ist.civil.app

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runDesktopComposeUiTest
import ist.civil.app.resources.Res
import ist.civil.app.resources.civilist_logo
import mobi.giza.compose.ui.extension.HostQrLogo
import org.jetbrains.compose.resources.painterResource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

/** civil.ist's QR codes carry its braces, not the library's mark (giza-kmp #173). */
@OptIn(ExperimentalTestApi::class)
class CivilistQrLogoJvmTest {
    @Test
    fun `civil_ist's QR mark is its braces, not the library's default`() = runDesktopComposeUiTest(200, 200) {
        assertNotSame(HostQrLogo.Default, CivilistQrLogo)
        var drawn = Size.Unspecified
        var braces = Size.Unspecified
        setContent {
            drawn = CivilistQrLogo.painter().intrinsicSize
            braces = painterResource(Res.drawable.civilist_logo).intrinsicSize
        }
        waitForIdle()
        assertEquals(braces, drawn)
    }
}
