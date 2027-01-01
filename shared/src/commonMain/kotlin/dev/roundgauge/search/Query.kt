package dev.roundgauge.search

import dev.roundgauge.decomposed

/** What a driver may mean with the words of a search, and which place fits best */
class Query(text: String) {
    val words = split(text)

    /** For MATCH of the table words: a place fits when it fits one of them */
    val matches: List<String>
    val kinds: List<String>
    val number: Boolean // starts with the number of a house
    private val plain: String

    init {
        val useful = words.filter { it !in IDLE }
        // "chick fil a", "in n out": words that look idle belong to a name; then only "near me" and the like go
        val all = if (words.any { it in NEAR } && useful.isNotEmpty()) useful else words
        plain = joined(all)
        val phrase = useful.joinToString(" ")
        kinds = KINDS[phrase] ?: KINDS[singular(phrase)] ?: emptyList()
        number = all.firstOrNull()?.matches(HOUSE) == true

        var some = listOf("")
        all.forEachIndexed { i, w ->
            val forms = setOf(form(w, last = i == all.lastIndex)) + ALSO[w].orEmpty()
            some = forms.flatMap { f -> some.map { if (it.isEmpty()) f else "$it $f" } }.take(MOST)
        }
        matches = buildSet {
            addAll(some.filter { it.isNotEmpty() })
            if (all.size == 2 && all[0].length > 1 && !number) add(all[0] + all[1] + "*") // wal-mart
            for (k in kinds) add(split(k).joinToString(" ") { "detail:$it" })
        }.toList()
    }

    /** All words are in the name, not only in the town: "home depot" is no depot in Homewood */
    private fun named(name: List<String>, joined: String) = joined.startsWith(plain) || words.all { w ->
        val stem = if (w.length > 3) w.removeSuffix("s") else w
        w in IDLE || name.any { it.startsWith(stem) || brief(it) == brief(w) }
    }

    /** Smaller is better: the distance, and more for a poor fit */
    fun score(name: String, kind: String, meters: Double): Double {
        val parts = split(name)
        val n = joined(parts)
        if ((kind == "City" || kind == "Town") && n == plain) return if (kind == "City") 0.0 else meters / 1e4
        var factor = when {
            kind == "Address" -> if (!number) 30.0 else if (n.startsWith(plain)) 0.5 else 1.0
            n == plain || n == plain + "s" || plain == n + "s" -> if (kinds.isEmpty()) 0.5 else 1.0
            kind in kinds -> if (kind == kinds[0]) 1.0 else 1.3
            n.startsWith(plain) && plain.length > 2 -> if (kinds.isEmpty()) 1.0 else 3.0
            kind == "Street" -> 4.0
            else -> if (kinds.isEmpty()) 2.0 else 4.0
        }
        if (kind == "Street" && !number) factor *= 2
        if (kinds.isEmpty() && kind != "Address" && !named(parts, n)) factor *= 3
        if (kind == "Parking" && "Parking" !in kinds) factor *= 4 // the lot of the store
        return (meters + 500) * factor
    }

    /** The same search without "in", the state and the postal code, which the search file does not have: "golden gate in springfield, il 62704". Null: it has none */
    fun shorter(): String? {
        val all = words.joinToString(" ")
        val less = all.replace(COUNTRY, "").replace(POSTAL, "").replace(STATE, "").split(" ").filter { it.isNotEmpty() && it !in IDLE }.joinToString(" ")
        return less.takeIf { it.isNotEmpty() && it != all }
    }

    /** The same search with a word spelled another way */
    fun with(word: Int, other: String) = words.mapIndexed { i, w -> if (i == word) other else w }.joinToString(" ")

    companion object {
        private const val MOST = 12 // spellings
        private val IDLE = "the near nearby nearest closest me a an to in at around here".split(" ").toSet()
        private val NEAR = setOf("near", "nearby", "nearest", "closest")
        private val HOUSE = Regex("[0-9]+[a-z]?")
        private val COUNTRY = Regex(" (usa|us|united states)$")
        private val POSTAL = Regex("(?<=[^0-9]) [0-9]{5}( [0-9]{4})?$")
        private val STATE = Regex(
            " (a[klrz]|c[aot]|d[ce]|fl|ga|hi|i[adln]|k[sy]|la|m[adeinost]|n[cdehjmvy]|o[hkr]|pa|ri|s[cd]|t[nx]|ut|v[at]|w[aivy]|" +
                "alabama|alaska|arizona|arkansas|california|colorado|connecticut|delaware|florida|georgia|hawaii|idaho|illinois|indiana|iowa|kansas|kentucky|louisiana|maine|" +
                "maryland|massachusetts|michigan|minnesota|mississippi|missouri|montana|nebraska|nevada|new hampshire|new jersey|new mexico|new york|north carolina|north dakota|" +
                "ohio|oklahoma|oregon|pennsylvania|rhode island|south carolina|south dakota|tennessee|texas|utah|vermont|west virginia|virginia|washington|wisconsin|wyoming)$"
        )
        private val CAMEL = Regex("(?<=[a-z])(?=[A-Z])")
        private val OWNER = Regex("['\u2019\u2018`]s\\b")
        private val LETTERS = setOf(
            CharCategory.UPPERCASE_LETTER, CharCategory.LOWERCASE_LETTER, CharCategory.TITLECASE_LETTER, CharCategory.MODIFIER_LETTER, CharCategory.OTHER_LETTER,
            CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER,
        )
        private val ACCENTS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK)

        private fun table(text: String) = text.split(";").associate { line -> line.split("=").map { it.split(",") }.let { it[0] to it[1] } }

        // Short and long words of addresses
        private val PAIRS = table(
            "st=street,saint;rd=road;ave=avenue;av=avenue;blvd=boulevard;dr=drive;ln=lane;ct=court;cir=circle;pkwy=parkway;hwy=highway;pl=place;sq=square;" +
                "trl=trail;ter=terrace;expy=expressway;n=north;s=south;e=east;w=west;ne=northeast;nw=northwest;se=southeast;sw=southwest;mt=mount;ft=fort;" +
                "center=centre;theater=theatre"
        ).flatMap { (short, long) -> long.map { short[0] to it } }
        private val SHORT = PAIRS.associate { (short, long) -> long to short }
        private val ALSO = (PAIRS + PAIRS.map { (short, long) -> long to short }).groupBy({ it.first }, { it.second })

        // What the driver types, and the kinds of places that he wants, the best one first
        private val KINDS = table(
            "coffee,coffee shop,cafe=Cafe;food,eat,restaurant,lunch,dinner=Restaurant,Fast food,Food court;gas,gas station,fuel,petrol=Gas station;" +
                "ev,ev charger,ev charging,charger,charging,charging station,car charger=Charging station;grocery,groceries,grocery store,supermarket=Supermarket;" +
                "store,shopping=Supermarket,Mall,Convenience store;pharmacy,drugstore,drug store,chemist=Pharmacy;hotel,motel,lodging=Hotel,Motel;bank=Bank;atm,cash=ATM;" +
                "hospital,emergency room=Hospital;doctor,clinic,urgent care=Doctor,Clinic;mechanic,car repair,auto repair=Car repair;movie,cinema,movie theater=Cinema;" +
                "church=Place of worship;airport=Airport;police,police station=Police;parking,parking lot=Parking;school=School;park=Park;bar,pub=Bar;museum=Museum;" +
                "library=Library;post office=Post office;car wash=Car wash;mall=Mall;fire station=Fire station"
        ).flatMap { (words, kinds) -> words.map { it to kinds } }.toMap()

        private fun brief(w: String) = SHORT[w] ?: w

        /** One string to compare: "The Main Street" and "main st" are the same */
        private fun joined(words: List<String>) = words.filter { it != "the" }.joinToString("") { brief(it) }

        private fun singular(w: String) = if (w.endsWith("ss")) w else w.removeSuffix("s")

        private fun form(w: String, last: Boolean) = when {
            w.length == 1 || !last && w.all { it in '0'..'9' } -> w // the start of too many words
            else -> (if (w.length > 3) singular(w) else w) + "*" // McDonald's, restaurants
        }

        /** As the search file splits them, but the 's of a name goes */
        fun split(text: String): List<String> {
            // GoldenGateNoodleBBQ is Golden Gate Noodle BBQ, but McDonald's and AutoZone stay one word (spaced() in tools/make_places.py)
            val spaced = text.split(' ', '\t', '\n', '\r').joinToString(" ") { w -> if (CAMEL.findAll(w).count() > 1) w.replace(CAMEL, " ") else w }
            val plain = decomposed(spaced.lowercase()).filterNot { it.category in ACCENTS }.replace(OWNER, "s")
            val all = StringBuilder()
            plain.forEachIndexed { i, c ->
                // Of the characters in two halves, the rare Chinese ones are letters, and the pictures are not
                val letter = if (c.isLowSurrogate()) i > 0 && plain[i - 1].isRareLetter() else c.isRareLetter() || c.category in LETTERS
                all.append(if (letter) c else ' ')
            }
            return all.split(' ').filter { it.isNotEmpty() }
        }

        private fun Char.isRareLetter() = this in '\uD840'..'\uD8BF'

        /** Faults between what was typed and a word, or the start of a word; 9: too many. Two letters in the wrong order are one fault. */
        fun faults(typed: String, word: String): Int {
            val a = typed.length
            val b = minOf(word.length, a + 2)
            val most = if (a < 4) 0 else if (a < 8) 1 else 2
            if (most == 0 || word.length < a - most) return 9
            val d = Array(a + 1) { i -> IntArray(b + 1) { j -> if (i == 0) j else i } }
            for (i in 1..a) for (j in 1..b) {
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (typed[i - 1] == word[j - 1]) 0 else 1)
                if (i > 1 && j > 1 && typed[i - 1] == word[j - 2] && typed[i - 2] == word[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
            }
            val best = (maxOf(1, a - most)..b).minOf { d[a][it] }
            return if (best <= most) best else 9
        }
    }
}
