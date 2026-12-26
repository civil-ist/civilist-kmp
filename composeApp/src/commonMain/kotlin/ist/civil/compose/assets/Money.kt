package ist.civil.compose.assets

/**
 * The currencies a register offers (docs/asset-management.md, D7): ISO 4217, metals included, no
 * bitcoin denomination. Each with the number of minor-unit digits an amount in it carries.
 *
 * ISO gives the metals no minor unit. Four digits here is the register's own choice, so that a
 * tenth of an ounce of gold can be written down; it is part of what D3 signs, and changing it would
 * make every signed metal amount read as changed.
 */
object Currencies {
    private val exponents: Map<String, Int> = linkedMapOf(
        "ZAR" to 2, "USD" to 2, "EUR" to 2, "GBP" to 2, "CHF" to 2, "JPY" to 0, "CNY" to 2,
        "INR" to 2, "CAD" to 2, "AUD" to 2, "NZD" to 2, "BRL" to 2, "MXN" to 2, "ARS" to 2,
        "CLP" to 0, "COP" to 2, "PEN" to 2, "NGN" to 2, "KES" to 2, "GHS" to 2, "EGP" to 2,
        "MAD" to 2, "TND" to 3, "BWP" to 2, "NAD" to 2, "ZMW" to 2, "MZN" to 2, "UGX" to 0,
        "TZS" to 2, "RWF" to 0, "ETB" to 2, "XOF" to 0, "XAF" to 0, "AED" to 2, "SAR" to 2,
        "QAR" to 2, "KWD" to 3, "BHD" to 3, "OMR" to 3, "JOD" to 3, "ILS" to 2, "TRY" to 2,
        "SEK" to 2, "NOK" to 2, "DKK" to 2, "ISK" to 0, "PLN" to 2, "CZK" to 2, "HUF" to 2,
        "RON" to 2, "KRW" to 0, "SGD" to 2, "HKD" to 2, "TWD" to 2, "THB" to 2, "MYR" to 2,
        "IDR" to 2, "PHP" to 2, "VND" to 0, "PKR" to 2, "BDT" to 2, "LKR" to 2,
        "XAU" to 4, "XAG" to 4, "XPT" to 4, "XPD" to 4,
    )

    /** Every code offered, in the order a picker lists them. */
    val codes: List<String> get() = exponents.keys.toList()

    fun isKnown(code: String): Boolean = code in exponents

    /** Minor-unit digits of [code]; throws for a code the register does not offer. */
    fun exponentOf(code: String): Int =
        exponents[code] ?: throw IllegalArgumentException("$code is not a currency this register offers")
}

/**
 * An amount of a currency, held exactly as minor units (D6). Never a float: a `Double` cannot
 * hold R 95 000.10.
 */
data class Money(val amountMinor: Long, val currency: String) {
    init {
        require(amountMinor >= 0) { "an asset's value is never negative" }
        require(Currencies.isKnown(currency)) { "$currency is not a currency this register offers" }
    }

    /**
     * The decimal string D3 signs: `.` as the separator, no grouping, exactly as many decimals as
     * the currency has. `95000.00` for ZAR, `95000` for JPY.
     */
    fun canonical(): String {
        val exponent = Currencies.exponentOf(currency)
        if (exponent == 0) return amountMinor.toString()
        val digits = amountMinor.toString().padStart(exponent + 1, '0')
        return digits.dropLast(exponent) + "." + digits.takeLast(exponent)
    }

    /**
     * For a person to read: the code, then the amount grouped in threes with a no-break space and
     * [decimalSeparator] before the minor units. `ZAR 95 000,10`.
     */
    fun display(decimalSeparator: Char = '.'): String {
        val exponent = Currencies.exponentOf(currency)
        val canonical = canonical()
        val whole = canonical.substringBefore('.')
        val grouped = whole.reversed().chunked(3).joinToString(" ").reversed()
        val amount = if (exponent == 0) grouped else grouped + decimalSeparator + canonical.substringAfter('.')
        return "$currency $amount"
    }

    companion object {
        /** Fifteen digits keeps every amount well inside a Long, minor units included. */
        private const val MAX_DIGITS = 15

        /**
         * Reads what a person typed. Spaces, no-break spaces and apostrophes are grouping. Where
         * both `,` and `.` appear, the last one is the decimal separator; where only one kind
         * does, it is the decimal separator if it is [decimalSeparator], and grouping otherwise.
         * Null for anything that is not an amount of [currency], or that has more decimals than
         * the currency does.
         */
        fun parse(text: String, currency: String, decimalSeparator: Char = '.'): Money? {
            if (!Currencies.isKnown(currency)) return null
            val exponent = Currencies.exponentOf(currency)
            val stripped = text.trim().filterNot { it == ' ' || it == ' ' || it == ' ' || it == '\'' || it == '’' }
            if (stripped.isEmpty()) return null
            if (stripped.any { !(it.isDigit() || it == ',' || it == '.') }) return null
            if (stripped.any { it.isDigit() && it !in '0'..'9' }) return null

            val hasComma = ',' in stripped
            val hasDot = '.' in stripped
            val separator: Char? = when {
                hasComma && hasDot -> if (stripped.lastIndexOf(',') > stripped.lastIndexOf('.')) ',' else '.'
                hasComma -> if (decimalSeparator == ',') ',' else null
                hasDot -> if (decimalSeparator == '.') '.' else null
                else -> null
            }
            val whole: String
            val fraction: String
            if (separator != null) {
                if (stripped.count { it == separator } > 1) return null
                whole = stripped.substringBefore(separator).filter { it.isDigit() }
                fraction = stripped.substringAfter(separator)
                if (fraction.any { !it.isDigit() }) return null
            } else {
                whole = stripped.filter { it.isDigit() }
                fraction = ""
            }
            if (fraction.length > exponent) return null
            val digits = (whole.ifEmpty { "0" } + fraction.padEnd(exponent, '0')).trimStart('0').ifEmpty { "0" }
            if (digits.length > MAX_DIGITS) return null
            return Money(digits.toLong(), currency)
        }

        /** The inverse of [canonical], for reading a stored or signed amount back. */
        fun fromCanonical(text: String, currency: String): Money? = parse(text, currency, '.')
            ?.takeIf { it.canonical() == text }
    }
}
