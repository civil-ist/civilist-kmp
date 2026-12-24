package ist.civil.compose.assets

import kotlin.time.Clock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * What the register needs to know about where the person is: today's date, and which character
 * they write before the cents.
 */
object AssetLocale {
    /**
     * Languages whose numbers put a comma before the minor units. The list is the common ones, not
     * every one: an amount typed with the other separator is still read (`Money.parse` takes the
     * last of two separators as the decimal), so a language missing here costs a person nothing
     * but the hint.
     */
    private val commaLanguages = setOf(
        "af", "de", "fr", "es", "it", "pt", "nl", "ru", "pl", "sv", "nb", "nn", "no", "da", "fi",
        "cs", "sk", "tr", "id", "ro", "hu", "el", "uk", "bg", "hr", "sr", "sl", "lt", "lv", "et",
        "is", "ca", "gl", "eu", "vi", "az", "kk", "be", "mk", "sq", "bs", "zu", "xh", "st", "tn",
    )

    fun decimalSeparatorFor(languageTag: String): Char =
        if (languageTag.substringBefore('-').substringBefore('_').lowercase() in commaLanguages) ',' else '.'

    fun today(clock: Clock = Clock.System, timeZone: TimeZone = TimeZone.currentSystemDefault()): LocalDate =
        clock.now().toLocalDateTime(timeZone).date
}
