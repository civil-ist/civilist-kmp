package mobi.giza.android

import androidx.compose.ui.semantics.SemanticsModifier
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.w3c.dom.Element

class MainActivityManifestAndroidTest {

    @Test
    fun `MainActivity declares windowSoftInputMode adjustResize for edge-to-edge IME insets`() {
        val manifestFile = listOf(
            File("src/androidMain/AndroidManifest.xml"),
            File("composeApp/src/androidMain/AndroidManifest.xml"),
        ).firstOrNull { it.isFile }
        assertNotNull(manifestFile, "Expected AndroidManifest.xml in composeApp module")

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = factory.newDocumentBuilder().parse(manifestFile)
        val androidNs = "http://schemas.android.com/apk/res/android"
        val activities = doc.getElementsByTagName("activity")

        var mainActivity: Element? = null
        for (i in 0 until activities.length) {
            val element = activities.item(i) as? Element ?: continue
            if (element.getAttributeNS(androidNs, "name") == "mobi.giza.android.MainActivity") {
                mainActivity = element
                break
            }
        }
        val activity = assertNotNull(mainActivity, "MainActivity entry missing from AndroidManifest.xml")

        val modes = activity.getAttributeNS(androidNs, "windowSoftInputMode")
            .split('|')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        assertTrue("adjustResize" in modes, "Expected adjustResize in windowSoftInputMode, was $modes")
        assertFalse("adjustPan" in modes, "adjustPan conflicts with enableEdgeToEdge() + Compose imePadding()")
        assertFalse("adjustNothing" in modes, "adjustNothing suppresses Compose IME insets")
    }

    @Test
    fun `rootAccessibilityModifier enables testTagsAsResourceId only when debug flag is true`() {
        fun exposesTestTagsAsResourceId(enable: Boolean): Boolean =
            rootAccessibilityModifier(enable).foldIn(false) { acc, element ->
                val enabledHere = (element as? SemanticsModifier)
                    ?.semanticsConfiguration
                    ?.any { (key, value) -> key.name == "TestTagsAsResourceId" && value == true } == true
                acc || enabledHere
            }

        assertFalse(
            exposesTestTagsAsResourceId(false),
            "Release builds must not expose UiTestTags via testTagsAsResourceId",
        )
        assertTrue(
            exposesTestTagsAsResourceId(true),
            "Debug builds should retain testTagsAsResourceId for giza-ui automation",
        )
    }
}
