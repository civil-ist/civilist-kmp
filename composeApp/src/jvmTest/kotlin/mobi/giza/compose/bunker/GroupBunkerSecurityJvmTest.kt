package mobi.giza.compose.bunker

import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mobi.giza.compose.ui.composable.ClipboardExpiry

class GroupBunkerSecurityJvmTest {
    private val now = 1_765_000_000L

    private fun validate(
        kind: Int = 30_023,
        tags: Array<Array<String>> = emptyArray(),
        content: String = "note",
    ) = GroupBunkerPolicy.validate(
        kind = kind,
        tags = tags,
        content = content,
        createdAt = now,
        nowEpochSeconds = now,
    )

    @Test
    fun `event kinds are restricted to the NIP-01 unsigned 16-bit range`() {
        assertIs<GroupBunkerPolicy.Decision.Allowed>(validate(kind = 0, content = ""))
        assertIs<GroupBunkerPolicy.Decision.Allowed>(validate(kind = 65_535))
        for (kind in listOf(-1, 65_536, Int.MAX_VALUE, Int.MIN_VALUE)) {
            assertIs<GroupBunkerPolicy.Decision.Refused>(validate(kind = kind), "kind $kind")
            assertTrue(GroupBunkerPolicy.isBlockedKind(kind), "kind $kind")
        }
    }

    @Test
    fun `tag element limits count UTF-8 bytes and accept the exact boundary`() {
        val asciiBoundary = "x".repeat(GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES)
        assertIs<GroupBunkerPolicy.Decision.Allowed>(validate(tags = arrayOf(arrayOf("name", asciiBoundary))))
        assertEquals(asciiBoundary, BunkerSanitizer.cleanBound(asciiBoundary, GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES))
        assertIs<GroupBunkerPolicy.Decision.Refused>(
            validate(tags = arrayOf(arrayOf("name", asciiBoundary + "x"))),
        )
        assertEquals(
            GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES,
            BunkerSanitizer.cleanBound(asciiBoundary + "x", GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES).length,
        )

        val multibyteBoundary = "é".repeat(GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES / 2)
        assertTrue(multibyteBoundary.encodeToByteArray().size == GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES)
        assertIs<GroupBunkerPolicy.Decision.Allowed>(validate(tags = arrayOf(arrayOf(multibyteBoundary))))
        assertIs<GroupBunkerPolicy.Decision.Refused>(
            validate(tags = arrayOf(arrayOf(multibyteBoundary + "x"))),
        )
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `copied pairing secret expires without clearing newer clipboard content`() = runTest {
        val clipboard = RecordingClipboardManager()
        val uri = "bunker://transport?secret=live-pairing-secret"
        clipboard.setText(AnnotatedString(uri))
        ClipboardExpiry.clearLater(clipboard, uri, scope = backgroundScope)
        runCurrent()
        advanceTimeBy(59_000)
        runCurrent()
        assertEquals(uri, clipboard.copiedText)

        clipboard.setText(AnnotatedString("newer clipboard value"))
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals("newer clipboard value", clipboard.copiedText)

        clipboard.setText(AnnotatedString(uri))
        ClipboardExpiry.clearLater(clipboard, uri, scope = backgroundScope)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("", clipboard.copiedText)
    }

    @Test
    fun `aggregate tag limit accepts exact bytes and rejects the next byte across separate tags`() {
        val perTag = "x".repeat(GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES)
        val exact = Array(GroupBunkerPolicy.MAX_TOTAL_TAG_BYTES / GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES) {
            arrayOf(perTag)
        }
        assertIs<GroupBunkerPolicy.Decision.Allowed>(validate(tags = exact))
        assertIs<GroupBunkerPolicy.Decision.Refused>(validate(tags = exact + arrayOf("x")))

        val multibyteExact = Array(exact.size) {
            arrayOf("é".repeat(GroupBunkerPolicy.MAX_TAG_ELEMENT_BYTES / 2))
        }
        assertIs<GroupBunkerPolicy.Decision.Allowed>(validate(tags = multibyteExact))
        assertIs<GroupBunkerPolicy.Decision.Refused>(validate(tags = multibyteExact + arrayOf("é")))
    }

    @Suppress("DEPRECATION")
    private class RecordingClipboardManager : ClipboardManager {
        var copiedText: String? = null

        override fun setText(annotatedString: AnnotatedString) {
            copiedText = annotatedString.text
        }

        override fun getText(): AnnotatedString? = copiedText?.let(::AnnotatedString)
    }
}
