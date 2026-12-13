package com.emilioeh.voicenotes.listen

/**
 * Turns written text into the words a narrator would say: numbers, money, percentages, years,
 * ordinals, units and common abbreviations are written out, so the voice never spells them or
 * guesses. Plain Kotlin, so it can be tested off the phone.
 */
object Speakable {

    private val ones = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val tens = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
    private val scales = listOf("" to 1L, "thousand" to 1_000L, "million" to 1_000_000L, "billion" to 1_000_000_000L, "trillion" to 1_000_000_000_000L)

    fun number(n: Long): String {
        if (n < 0) return "minus " + number(-n)
        if (n < 20) return ones[n.toInt()]
        if (n < 100) return tens[(n / 10).toInt()] + (if (n % 10 != 0L) "-" + ones[(n % 10).toInt()] else "")
        if (n < 1000) return ones[(n / 100).toInt()] + " hundred" + (if (n % 100 != 0L) " " + number(n % 100) else "")
        val parts = mutableListOf<String>()
        var rest = n
        for ((name, size) in scales.reversed()) {
            if (size == 1L) {
                if (rest > 0) parts += number(rest)
                break
            }
            val q = rest / size
            if (q > 0) {
                parts += number(q) + " " + name
                rest %= size
            }
        }
        return parts.joinToString(" ")
    }

    /** 1984 -> "nineteen eighty-four", 2005 -> "two thousand five", 2026 -> "twenty twenty-six". */
    fun year(y: Int): String = when {
        y in 2000..2009 -> number(y.toLong())
        y % 100 == 0 -> number((y / 100).toLong()) + " hundred"
        y % 100 < 10 -> number((y / 100).toLong()) + " oh " + number((y % 100).toLong())
        else -> number((y / 100).toLong()) + " " + number((y % 100).toLong())
    }

    fun ordinal(n: Long): String {
        val w = number(n)
        val irregular = mapOf(
            "one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth",
            "nine" to "ninth", "twelve" to "twelfth",
        )
        val last = Regex("[a-z]+$").find(w) ?: return w + "th"
        val word = last.value
        val ord = irregular[word] ?: when {
            word.endsWith("y") -> word.dropLast(1) + "ieth"
            else -> word + "th"
        }
        return w.substring(0, last.range.first) + ord
    }

    private fun digits(s: String) = s.map { if (it.isDigit()) ones[it - '0'] else "" }.filter { it.isNotEmpty() }.joinToString(" ")

    /** "3.25" -> "three point two five"; "1,200" -> "one thousand two hundred". */
    fun decimal(raw: String): String {
        val s = raw.replace(",", "")
        val parts = s.split('.')
        val whole = parts[0].ifEmpty { "0" }.toLongOrNull() ?: return raw
        val base = number(whole)
        return if (parts.size > 1 && parts[1].isNotEmpty()) "$base point ${digits(parts[1])}" else base
    }

    private val units = linkedMapOf(
        "km/h" to "kilometers per hour", "mph" to "miles per hour", "m/s" to "meters per second",
        "kWh" to "kilowatt hours", "km" to "kilometers", "cm" to "centimeters", "mm" to "millimeters",
        "kg" to "kilograms", "mg" to "milligrams", "µg" to "micrograms", "mcg" to "micrograms", "g" to "grams",
        "lbs" to "pounds", "lb" to "pounds", "oz" to "ounces", "ft" to "feet", "mi" to "miles", "m" to "meters",
        "ml" to "milliliters", "mL" to "milliliters", "L" to "liters", "GB" to "gigabytes", "MB" to "megabytes",
        "TB" to "terabytes", "KB" to "kilobytes", "GHz" to "gigahertz", "MHz" to "megahertz", "Hz" to "hertz",
        "dB" to "decibels", "kW" to "kilowatts", "MW" to "megawatts", "W" to "watts", "V" to "volts", "ms" to "milliseconds",
        "hrs" to "hours", "hr" to "hours", "min" to "minutes", "mins" to "minutes", "sec" to "seconds", "s" to "seconds",
        "°C" to "degrees Celsius", "°F" to "degrees Fahrenheit", "°" to "degrees", "x" to "times",
    )

    private val abbreviations = listOf(
        "e.g." to "for example", "i.e." to "that is", "etc." to "et cetera", "vs." to "versus", "approx." to "approximately",
        "Dr." to "Doctor", "Mr." to "Mister", "Mrs." to "Missus", "Ms." to "Miz", "Prof." to "Professor", "St." to "Saint",
        "Jr." to "Junior", "Sr." to "Senior", "No." to "number", "Fig." to "figure", "fig." to "figure", "et al." to "and colleagues",
        "U.S." to "U S", "U.K." to "U K", "a.m." to "A M", "p.m." to "P M", "Jan." to "January", "Feb." to "February",
        "Aug." to "August", "Sept." to "September", "Oct." to "October", "Nov." to "November", "Dec." to "December",
    )

    /** Abbreviations that can close a sentence (titles like Dr. are always followed by a name). */
    private val sentenceEnders = setOf("etc.", "et al.", "a.m.", "p.m.", "U.S.", "U.K.", "Jr.", "Sr.", "approx.")

    private const val NUM = "\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?"

    // Patterns are built once: compiling them for every paragraph is slow on a phone.
    private val abbreviationRules = abbreviations.map { (a, b) ->
        Triple(
            if (a in sentenceEnders) Regex("(?<![\\w.])" + Regex.escape(a) + "(?=\\s*$|\\s+[A-Z])") else null,
            Regex("(?<![\\w.])" + Regex.escape(a) + "(?=\\W)"),
            b,
        )
    }
    private val moneyRx = Regex("([$€£])\\s?($NUM)(\\s+(?:thousand|million|billion|trillion)|(?:k|K|m|M|bn|b|B|tn)\\b)?")
    private val percentRangeRx = Regex("($NUM)\\s?[–-]\\s?($NUM)\\s?%")
    private val percentRx = Regex("($NUM)\\s?%")
    private val ordinalRx = Regex("\\b(\\d+)(st|nd|rd|th)\\b")
    private val decadeRx = Regex("\\b(1[5-9]\\d0|20[0-9]0)s\\b")
    private val yearRangeRx = Regex("\\b(1[5-9]\\d\\d|20\\d\\d)\\s?[–-]\\s?(1[5-9]\\d\\d|20\\d\\d)\\b")
    private val yearRx = Regex("(?<![\\d.,])(1[5-9]\\d\\d|20\\d\\d)(?![\\d.,]\\d)")
    private val timeRx = Regex("\\b(\\d{1,2}):(\\d{2})\\b")
    private val rangeRx = Regex("(?<![\\w.])($NUM)\\s?[–—-]\\s?($NUM)(?![\\w.]\\d)")
    private val unitRx = Regex("($NUM)\\s?(${units.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }})(?![\\w°])")
    private val plainNumberRx = Regex("(?<![\\w.])($NUM)(?![\\w])")
    private val dashRx = Regex("\\s*[–—]\\s*")
    private val symbolRx = Regex("[*#_~^|<>{}\\[\\]\"“”]")
    private val parenRx = Regex("\\(([^)]*)\\)")
    private val doubleCommaRx = Regex(",\\s*,")
    private val commaStopRx = Regex(",\\s*([.!?])")
    private val spacesRx = Regex("\\s+")
    private val spaceBeforeRx = Regex(" ([,.;:!?])")

    fun speak(input: String): String {
        var s = " " + input + " "
        for ((end, any, b) in abbreviationRules) {
            // At the end of a sentence the abbreviation's dot is also the full stop: keep one.
            if (end != null) s = s.replace(end, "$b.")
            s = s.replace(any, b)
        }
        s = s.replace("&", " and ").replace("…", "...")

        // Money: $12, $3.50, $1.2 million, €40, £5
        val currencies = mapOf('$' to ("dollar" to "cent"), '€' to ("euro" to "cent"), '£' to ("pound" to "penny"))
        val short = mapOf("k" to "thousand", "K" to "thousand", "m" to "million", "M" to "million", "bn" to "billion", "b" to "billion", "B" to "billion", "tn" to "trillion")
        s = moneyRx.replace(s) { m ->
            val (unit, sub) = currencies.getValue(m.groupValues[1][0])
            val amount = m.groupValues[2].replace(",", "")
            val scale = m.groupValues[3].let { short[it]?.let { w -> " $w" } ?: it }
            if (scale.isNotBlank()) "${decimal(amount)}${scale} ${unit}s"
            else {
                val whole = amount.substringBefore('.').toLongOrNull() ?: 0
                val centsRaw = amount.substringAfter('.', "")
                val cents = if (centsRaw.length == 2) centsRaw.toInt() else 0
                buildString {
                    append(number(whole)).append(' ').append(unit).append(if (whole == 1L) "" else "s")
                    if (cents > 0) append(" and ").append(number(cents.toLong())).append(' ').append(if (sub == "penny") (if (cents == 1) "penny" else "pence") else sub + (if (cents == 1) "" else "s"))
                }
            }
        }
        // Percentages and ranges of them: 25%, 10-20%
        s = percentRangeRx.replace(s) { "${decimal(it.groupValues[1])} to ${decimal(it.groupValues[2])} percent" }
        s = percentRx.replace(s) { "${decimal(it.groupValues[1])} percent" }
        // Ordinals: 1st, 22nd, 103rd, 4th
        s = ordinalRx.replace(s) { ordinal(it.groupValues[1].toLong()) }
        // Decades: 1990s, '90s
        s = decadeRx.replace(s) { m ->
            val w = year(m.groupValues[1].toInt())
            if (w.endsWith("y")) w.dropLast(1) + "ies" else w + "s"
        }
        // Year ranges and years: 1990-1995, in 2026
        s = yearRangeRx.replace(s) { "${year(it.groupValues[1].toInt())} to ${year(it.groupValues[2].toInt())}" }
        s = yearRx.replace(s) { year(it.groupValues[1].toInt()) }
        // Times: 9:30, 14:05
        s = timeRx.replace(s) { m ->
            val h = m.groupValues[1].toLong(); val mm = m.groupValues[2].toLong()
            number(h) + when { mm == 0L -> " o'clock"; mm < 10 -> " oh " + number(mm); else -> " " + number(mm) }
        }
        // Number ranges: 10-20 -> ten to twenty
        s = rangeRx.replace(s) { "${decimal(it.groupValues[1])} to ${decimal(it.groupValues[2])}" }
        // Numbers with units: 5 km, 3.2kg, 40°C, 2x
        s = unitRx.replace(s) { m ->
            val n = m.groupValues[1]
            val u = units.getValue(m.groupValues[2])
            val one = n == "1"
            "${decimal(n)} " + if (one && u.endsWith("s") && !u.endsWith("ss")) singular(u) else u
        }
        // Remaining plain numbers
        s = plainNumberRx.replace(s) { decimal(it.groupValues[1]) }

        // Symbols a voice reads badly.
        s = s.replace(dashRx, ", ")
            .replace("/", " or ")
            .replace("+", " plus ")
            .replace("=", " equals ")
            .replace(symbolRx, " ")
            .replace(parenRx, ", $1,")
            .replace(doubleCommaRx, ",")
            .replace(commaStopRx, "$1")
            .replace(spacesRx, " ")
            .replace(spaceBeforeRx, "$1")
        return s.trim()
    }

    private fun singular(u: String): String = when {
        u.endsWith("ies") -> u.dropLast(3) + "y"
        u == "feet" -> "foot"
        u.contains(" per ") -> singular(u.substringBefore(" per ")) + " per " + u.substringAfter(" per ")
        u.startsWith("degrees") -> "degree" + u.removePrefix("degrees")
        u.endsWith("s") -> u.dropLast(1)
        else -> u
    }
}
