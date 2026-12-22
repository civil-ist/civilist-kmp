package mobi.giza.compose.extensions

import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.utils.Log as QuartzLog
import com.vitorpamplona.quartz.utils.LogLevel
import com.vitorpamplona.quartz.utils.LogSink
import mobi.giza.compose.nostr.frost.signedTestEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class QuietEventParserTest {
    @Test
    fun validEventRoundTripsWithoutTouchingGlobalLogging() {
        val event = signedTestEvent(KeyPair(), 1, content = "hello")

        val decoded = assertNotNull(parseEventQuietlyOrNull(event.toJson()))
        assertEquals(event.toJson(), decoded.toJson())
    }

    @Test
    fun malformedJsonReturnsNull() {
        listOf("", "not json", "{", "{\"id\":", "[]").forEach {
            assertNull(parseEventQuietlyOrNull(it))
        }
    }

    @Test
    fun redactionIsRestrictedToEventParseWarnings() {
        val secret = "SECRET_KEY_MATERIAL_987654321"
        val warning = "Unable to parse event JSON: {\"secret\":\"$secret\"}"

        assertEquals("Unable to parse event JSON: <redacted>", QuartzLogRedaction.redact("Event", warning))
        assertEquals(warning, QuartzLogRedaction.redact("Other", warning))
        assertEquals(warning, QuartzLogRedaction.redact("event", warning))
        assertEquals("other: $secret", QuartzLogRedaction.redact("Event", "other: $secret"))
    }

    @Test
    fun installedSinkDropsSecretsAndThrowableButPreservesUnrelatedLogs() {
        val original = QuartzLog.sink
        val secret = "SUPER_SECRET_DECRYPTED_PLAINTEXT"
        val records = mutableListOf<Record>()
        val unrelatedFailure = IllegalStateException("safe failure")
        try {
            QuartzLog.sink = object : LogSink {
                override fun log(level: LogLevel, tag: String, message: String, throwable: Throwable?) {
                    records += Record(level, tag, message, throwable)
                }
            }
            QuartzLogRedaction.install()
            QuartzLogRedaction.install()
            QuartzLog.w("Event", "Unable to parse event JSON: $secret", IllegalArgumentException(secret))
            QuartzLog.w("Other", "Unable to parse event JSON: $secret", unrelatedFailure)
            QuartzLog.w("Event", "ordinary warning", unrelatedFailure)

            assertEquals(3, records.size, "install wrapped the sink more than once")
            assertEquals("Unable to parse event JSON: <redacted>", records[0].message)
            assertNull(records[0].throwable)
            assertTrue(records[0].message.contains(secret).not())
            assertSame(unrelatedFailure, records[1].throwable)
            assertSame(unrelatedFailure, records[2].throwable)
        } finally {
            QuartzLog.sink = original
        }
    }

    private data class Record(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val throwable: Throwable?,
    )
}
