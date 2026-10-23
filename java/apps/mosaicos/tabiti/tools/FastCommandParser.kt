/*
 * Copyright (C) 2026 The MosaicOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package apps.mosaicos.tabiti.tools

import java.text.Normalizer
import java.util.Locale

private val contactName = Regex("""\p{L}+(?:[- ]\p{L}+){0,5}""")
private val appLabel = Regex("""[\p{L}\p{N}][\p{L}\p{N} -]{0,119}""")
private val placeName = Regex("""[\p{L}\p{N}][\p{L}\p{N} ,.'&/-]{0,199}""")
private val navigatePattern = Regex("""(?:navigate(?: me)?|take me|drive me) to (.+)""")
// App choices and phone screens are not places, so the model handles requests naming them.
private val notPlaceWords = setOf(
    "using", "via", "with", "waze", "maps", "app", "application", "screen", "setting", "settings", "menu", "page",
)
// A whole destination naming a settings screen is a phone request; "home" and "mobile" are also places.
private val settingsTargets = SettingsSections.ACTIONS.keys.map { it.replace('_', ' ').replace('-', ' ') }.toSet() -
    setOf("home", "mobile") + setOf("airplane mode", "flight mode", "mobile data", "lock screen", "face unlock",
        "date and time", "developer options", "about phone", "text to speech", "sounds")
// Travel modes and route preferences follow the place, so the model handles them instead of searching for them.
private val travelMode = Regex(
    """\s(?:on|by|in) (?:a |an |the |my |our )?(?:foot|bike|bicycle|car|bus|coach|train|tram|metro|subway|""" +
        """ferry|boat|taxi|cab|transit|public transport|public transportation)\b|\s(?:walking|driving|cycling|""" +
        """biking)$|\s(?:avoid|avoiding|without|no) (?:the )?(?:tolls?|toll roads|highways?|motorways?|ferries)\b|""" +
        """\s(?:the )?(?:fastest|shortest|quickest) (?:way|route)\b""",
)
private val horizontalSpace = Regex("[ \\t]+")
private val wordBreak = Regex("[^\\p{L}]+")
private val spokenSuffix = Regex("""(?<=\p{L})-(?:ot|et|öt|at|t)(?![\p{L}\p{N}-])""")
private val digits = Regex("[0-9]+")
private val hyphenatedAccusative = Regex("""(.+)-(?:ot|et|öt|at|t)""")
private val accusativeSuffix = Regex("""(.+?)(?:ot|et|öt|at)""")

internal enum class CommandLanguage(val tag: String) { EN("en"), HU("hu") }

internal enum class CommandFamily(val path: String) {
    TIME("fast_time"), TIMER("fast_timer"), ALARM("fast_alarm"), TOGGLE("fast_toggle"),
    MEDIA("fast_media"), APP("fast_app"), CALL("fast_call"), CALC("fast_calc"), CONVERT("fast_convert"),
    NAVIGATE("fast_navigate"),
}

internal data class FastCommand(
    val family: CommandFamily,
    val language: CommandLanguage,
    val arguments: Map<String, Any> = emptyMap(),
)

internal object FastCommandParser {
    private val forbidden = setOf(
        "not", "no", "never", "dont", "don't", "and", "then", "if", "or", "unless", "without",
        "ne", "nem", "nincs", "és", "majd", "ha", "vagy", "de", "utána", "előtt", "után",
        "now", "later", "tomorrow", "today", "maybe", "instead", "except", "but", "when",
        "most", "később", "holnap", "ma", "talán", "helyett", "kivéve", "amikor",
    )
    private val quotes = "\"'\u0060“”„«»‘’‹›"
    private val name = contactName
    private val label = appLabel
    private val numberWordsEn = words(
        "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen " +
            "sixteen seventeen eighteen nineteen twenty"
    ) + mapOf("thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60)
    private val numberWordsHu = words(
        "egy kettő három négy öt hat hét nyolc kilenc tíz tizenegy tizenkettő tizenhárom tizennégy " +
            "tizenöt tizenhat tizenhét tizennyolc tizenkilenc húsz"
    ) + mapOf("két" to 2, "tizenkét" to 12, "harminc" to 30, "negyven" to 40, "ötven" to 50, "hatvan" to 60)
    private val featuresEn = mapOf(
        "wi-fi" to "wifi", "wifi" to "wifi", "bluetooth" to "bluetooth", "nfc" to "nfc",
        "airplane mode" to "airplane", "location" to "location", "flashlight" to "flashlight",
        "rotation" to "rotation", "auto-rotation" to "rotation", "battery saver" to "battery_saver",
    )
    private val featuresHu = mapOf(
        "wi-fit" to "wifi", "wi-fi-t" to "wifi", "wifit" to "wifi", "bluetooth-t" to "bluetooth",
        "bluetoothot" to "bluetooth",
        "nfc-t" to "nfc", "repülőgép üzemmódot" to "airplane", "helymeghatározást" to "location",
        "zseblámpát" to "flashlight", "automatikus forgatást" to "rotation",
        "energiatakarékos módot" to "battery_saver",
    )
    private val mediaEn = mapOf(
        "pause" to "pause", "pause the music" to "pause", "pause playback" to "pause",
        "resume" to "resume", "resume the music" to "resume", "resume playback" to "resume",
        "next track" to "next", "previous track" to "previous",
        "next song" to "next", "previous song" to "previous",
    )
    private val mediaHu = mapOf(
        "szüneteltesd a zenét" to "pause", "szüneteltesse a zenét" to "pause",
        "szüneteltesd a lejátszást" to "pause", "szüneteltesse a lejátszást" to "pause",
        "folytasd a zenét" to "resume", "folytassa a zenét" to "resume",
        "folytasd a lejátszást" to "resume", "folytassa a lejátszást" to "resume",
        "következő szám" to "next", "előző szám" to "previous",
        "következő dal" to "next", "előző dal" to "previous",
    )

    private val callPatterns by lazy {
        CommandLanguage.values().associateWith { language ->
            val call = if (language == CommandLanguage.EN) "call (.+)"
                else "(?:(?:hívd|hívj|hívjad|hívja)(?: fel)?|hív fel(?:re)?) (.+)"
            Regex(call)
        }
    }

    private val timerPatterns by lazy {
        listOf(true, false).associateWith { en ->
            val timer = if (en) """set (?:a )?timer for ([\p{L}0-9]+) (seconds?|minutes?|hours?)"""
                else """(?:állíts|állítson) be (?:egy )?időzítőt ([\p{L}0-9]+) (másodpercre|percre|órára)"""
            Regex(timer)
        }
    }

    private val alarmPatterns by lazy {
        listOf(true, false).associateWith { en ->
            val alarm = if (en) """set an alarm for ([0-9]{1,2}):([0-9]{2})(?: (am|pm))?"""
                else """(?:állíts|állítson) be (?:egy )?ébresztőt ([0-9]{1,2}):([0-9]{2})-(?:ra|re)"""
            Regex(alarm)
        }
    }

    private val togglePatterns by lazy {
        listOf(true, false).associateWith { en ->
            val toggle = if (en) """turn (?:the )?(.+) (on|off)|turn (on|off) (?:the )?(.+)"""
                else """(?:kapcsold|kapcsolja) (be|ki) (?:a |az )?(.+)"""
            Regex(toggle)
        }
    }

    private val openPatterns by lazy {
        listOf(true, false).associateWith { en ->
            val open = if (en) "open (?:the )?(.+)" else "(?:nyisd|nyissa) meg (?:a |az )?(.+)"
            Regex(open)
        }
    }

    private val arithmeticPatterns by lazy {
        listOf(true, false).associateWith { en ->
        val number = if (en) """-?[0-9]+(?:\.[0-9]+)?""" else """-?[0-9]+(?:,[0-9]+)?"""
        val arithmetic = if (en) "what is ($number) ?(plus|minus|times|divided by|[+−×÷*/-]) ?($number)"
            else "mennyi ($number)(?: ?(plusz|mínusz|szor|szer|ször|osztva|[+−×÷*/-]) ?|-(szor|szer|ször) )" +
                "($number)"
            Regex(arithmetic)
        }
    }

    private val convertPatterns by lazy {
        listOf(true, false).associateWith { en ->
        val number = if (en) """-?[0-9]+(?:\.[0-9]+)?""" else """-?[0-9]+(?:,[0-9]+)?"""
        val huSources = units.flatMap { it.hungarianFrom }.sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) }
        val huTargets = units.flatMap { it.hungarianTo }.sortedByDescending { it.length }
            .joinToString("|") { Regex.escape(it) }
        val convert = if (en) "convert ($number) (.+) to (.+)"
            else "(?:válts|váltson) át ($number) ($huSources) ($huTargets)"
            Regex(convert)
        }
    }

    fun parse(original: String): FastCommand? {
        if (original.length !in 1..512 || original.any { it.isISOControl() && it != '\t' } ||
            original.trimStart().firstOrNull() in quotes.toList()) return null
        val normalized = Normalizer.normalize(original, Normalizer.Form.NFC)
            .trim().lowercase(Locale.ROOT).replace(horizontalSpace, " ")
        if (normalized.split(wordBreak).any { it in forbidden }) return null
        val spoken = TranscriptNormalizer.normalize(normalized)
        if (spoken.split(' ').any { it in forbidden }) return null
        for (language in CommandLanguage.values()) {
            val suffix = if (language == CommandLanguage.EN) " please" else " kérem"
            val callText = if (language == CommandLanguage.HU) TranscriptNormalizer.normalize(
                normalized.replace(spokenSuffix, "")
            ) else spoken
            parseCall(callText.removeSuffix(suffix), language)?.let { return it }
        }
        if (original.any { it in quotes }) return null
        val text = if (normalized.lastOrNull() in listOf('.', '?', '!')) normalized.dropLast(1) else normalized
        for (language in CommandLanguage.values()) {
            val suffix = if (language == CommandLanguage.EN) " please" else " kérem"
            parseCommand(text.removeSuffix(suffix), language)?.let { return it }
        }
        return null
    }

    private fun parseCall(text: String, language: CommandLanguage): FastCommand? {
        val target = callPatterns.getValue(language).matchEntire(text)?.groupValues?.get(1) ?: return null
        val verbs = setOf("call", "turn", "open", "set", "hívd", "hívj", "hívjad", "hívja", "hív",
            "kapcsold", "kapcsolja", "nyisd", "nyissa", "állíts", "állítson")
        if (target.length > 120 || !name.matches(target) || target.split(' ').any { it in verbs }) return null
        return FastCommand(CommandFamily.CALL, language, mapOf("query" to target))
    }

    private fun parseCommand(text: String, language: CommandLanguage): FastCommand? {
        val en = language == CommandLanguage.EN
        fun command(family: CommandFamily, vararg args: Pair<String, Any>) =
            FastCommand(family, language, mapOf(*args))
        if (text in if (en) setOf("what time is it") else setOf("mennyi az idő", "hány óra van")) {
            return command(CommandFamily.TIME)
        }
        timerPatterns.getValue(en).matchEntire(text)?.let {
            val amount = it.groupValues[1]
            val count = if (digits.matches(amount)) amount.toLongOrNull()
                else (if (en) numberWordsEn else numberWordsHu)[amount]?.toLong()
            val unit = when (it.groupValues[2]) {
                "second", "seconds", "másodpercre" -> 1L
                "minute", "minutes", "percre" -> 60L
                else -> 3600L
            }
            if (count == null || count !in 1..86_400L / unit) return null
            return command(CommandFamily.TIMER, "seconds" to (count * unit).toInt())
        }
        alarmPatterns.getValue(en).matchEntire(text)?.let {
            var hour = it.groupValues[1].toInt()
            val minute = it.groupValues[2].toInt()
            val meridiem = it.groupValues.getOrNull(3).orEmpty()
            if (minute !in 0..59) return null
            if (meridiem.isNotEmpty()) {
                if (hour !in 1..12) return null
                hour = hour % 12 + if (meridiem == "pm") 12 else 0
            } else if (hour !in 0..23) return null
            return command(CommandFamily.ALARM, "hour" to hour, "minute" to minute)
        }
        togglePatterns.getValue(en).matchEntire(text)?.let {
            val groups = it.groupValues
            val (spoken, state) = when {
                !en -> groups[2] to groups[1]
                groups[1].isNotEmpty() -> groups[1] to groups[2]
                else -> groups[4] to groups[3]
            }
            val feature = (if (en) featuresEn else featuresHu)[spoken] ?: return null
            return command(CommandFamily.TOGGLE, "feature" to feature, "on" to (state in setOf("on", "be")))
        }
        (if (en) mediaEn else mediaHu)[text]?.let {
            return command(CommandFamily.MEDIA, "action" to it, "app" to "current")
        }
        if (en) {
            if (text in setOf("navigate home", "navigate me home", "take me home", "drive me home")) {
                return command(CommandFamily.NAVIGATE, "destination" to "home")
            }
            navigatePattern.matchEntire(text)?.let {
                val destination = it.groupValues[1]
                val words = destination.split(wordBreak)
                val target = destination.removePrefix("the ").removePrefix("my ").replace('-', ' ')
                if (!placeName.matches(destination) || words.any { it in notPlaceWords } ||
                    target in settingsTargets || travelMode.containsMatchIn(destination)
                ) return null
                return command(CommandFamily.NAVIGATE, "destination" to destination)
            }
        }
        openPatterns.getValue(en).matchEntire(text)?.let {
            val target = it.groupValues[1]
            if (label.matches(target) && target == target.trim()) {
                return command(CommandFamily.APP, "name" to target)
            }
            return null
        }
        arithmeticPatterns.getValue(en).matchEntire(text)?.let {
            val left = decimal(it.groupValues[1])
            val right = decimal(it.groupValues[if (en) 3 else 4])
            if (left == null || right == null) return null
            val operation = it.groupValues[2].ifEmpty { it.groupValues[3] }
            val symbol = when (operation) {
                "plus", "plusz", "+" -> "+"
                "minus", "mínusz", "-", "−" -> "-"
                "times", "szor", "szer", "ször", "*", "×" -> "*"
                else -> "/"
            }
            return command(CommandFamily.CALC, "expression" to "$left $symbol $right")
        }
        convertPatterns.getValue(en).matchEntire(text)?.let {
            val value = decimal(it.groupValues[1])?.toDoubleOrNull()?.takeIf { n -> n.isFinite() } ?: return null
            val from = units.firstOrNull { unit ->
                it.groupValues[2] in if (en) unit.english else unit.hungarianFrom
            } ?: return null
            val to = units.firstOrNull { unit ->
                it.groupValues[3] in if (en) unit.english else unit.hungarianTo
            } ?: return null
            if (from.dimension != to.dimension) return null
            return command(CommandFamily.CONVERT, "value" to value, "from" to from.key, "to" to to.key)
        }
        return null
    }

    // Hungarian accusatives ("számológépet", "kamerát", "chrome-ot") also try their bare label.
    fun appNames(spoken: String, language: CommandLanguage): List<String> {
        if (language != CommandLanguage.HU) return listOf(spoken)
        val bare = buildList {
            hyphenatedAccusative.matchEntire(spoken)?.let { add(it.groupValues[1]) }
            accusativeSuffix.matchEntire(spoken)?.let { add(it.groupValues[1]) }
            if (spoken.endsWith("t")) {
                val stem = spoken.dropLast(1)
                add(stem)
                when (stem.lastOrNull()) {
                    'á' -> add(stem.dropLast(1) + "a")
                    'é' -> add(stem.dropLast(1) + "e")
                }
            }
        }
        return (listOf(spoken) + bare.filter { it.length >= 2 }).distinct()
    }

    private fun words(value: String): Map<String, Int> =
        value.split(' ').mapIndexed { index, word -> word to index + 1 }.toMap()

    private fun decimal(value: String): String? = value.replace(',', '.')
        .takeIf { it.toDoubleOrNull()?.isFinite() == true }

    private data class UnitNames(
        val key: String,
        val dimension: String,
        val english: List<String>,
        val hungarianFrom: List<String>,
        val hungarianTo: List<String>,
    )

    private fun unit(key: String, dimension: String, en: String, huFrom: String, huTo: String) =
        UnitNames(key, dimension, en.split('|'), huFrom.split('|'), huTo.split('|'))

    private val units = listOf(
        unit("m", "length", "m|meter|meters|metre|metres", "métert|m-t", "méterre|m-re"),
        unit("km", "length", "km|kilometer|kilometers|kilometre|kilometres", "kilométert|km-t", "kilométerre|km-re"),
        unit("cm", "length", "cm|centimeter|centimeters|centimetre|centimetres",
            "centimétert|cm-t", "centiméterre|cm-re"),
        unit("mm", "length", "mm|millimeter|millimeters|millimetre|millimetres",
            "millimétert|mm-t", "milliméterre|mm-re"),
        unit("mi", "length", "mi|mile|miles", "mérföldet", "mérföldre"),
        unit("yd", "length", "yd|yard|yards", "yardot", "yardra"),
        unit("ft", "length", "ft|foot|feet", "lábat", "lábra"),
        unit("in", "length", "in|inch|inches", "hüvelyket", "hüvelykre"),
        unit("nmi", "length", "nmi|nautical mile|nautical miles", "tengeri mérföldet", "tengeri mérföldre"),
        unit("g", "mass", "g|gram|grams", "grammot|g-t", "grammra|g-ra"),
        unit("kg", "mass", "kg|kilogram|kilograms", "kilogrammot|kg-t", "kilogrammra|kg-ra"),
        unit("mg", "mass", "mg|milligram|milligrams", "milligrammot|mg-t", "milligrammra|mg-ra"),
        unit("t", "mass", "t|tonne|tonnes|metric ton", "tonnát", "tonnára"),
        unit("lb", "mass", "lb|lbs|pound|pounds", "fontot", "fontra"),
        unit("oz", "mass", "oz|ounce|ounces", "unciát", "unciára"),
        unit("st", "mass", "st|stone|stones", "stone-t", "stone-ra"),
        unit("k", "temperature", "k|kelvin", "kelvint", "kelvinre"),
        unit("c", "temperature", "c|celsius|centigrade", "celsius-fokot", "celsius-fokra"),
        unit("f", "temperature", "f|fahrenheit", "fahrenheit-fokot", "fahrenheit-fokra"),
        unit("l", "volume", "l|litre|litres|liter|liters", "litert|l-t", "literre|l-re"),
        unit("ml", "volume", "ml|millilitre|millilitres|milliliter|milliliters",
            "millilitert|ml-t", "milliliterre|ml-re"),
        unit("gal", "volume", "gal|gallon|gallons", "gallont", "gallonra"),
        unit("pt", "volume", "pt|pint|pints", "pintet", "pintre"),
        unit("cup", "volume", "cup|cups", "csészét", "csészére"),
        unit("m/s", "speed", "m/s|mps|meters per second", "m/s-t", "m/s-ra"),
        unit("km/h", "speed", "km/h|kmh|kph|kilometers per hour", "km/h-t", "km/h-ra"),
        unit("mph", "speed", "mph|miles per hour", "mph-t", "mph-ra"),
        unit("kn", "speed", "kn|knot|knots", "csomót", "csomóra"),
        unit("b", "data", "b|byte|bytes", "bájtot", "bájtra"),
        unit("kb", "data", "kb|kilobyte|kilobytes", "kilobájtot", "kilobájtra"),
        unit("mb", "data", "mb|megabyte|megabytes", "megabájtot", "megabájtra"),
        unit("gb", "data", "gb|gigabyte|gigabytes", "gigabájtot", "gigabájtra"),
        unit("tb", "data", "tb|terabyte|terabytes", "terabájtot", "terabájtra"),
        unit("kib", "data", "kib|kibibyte|kibibytes", "kibibájtot", "kibibájtra"),
        unit("mib", "data", "mib|mebibyte|mebibytes", "mebibájtot", "mebibájtra"),
        unit("gib", "data", "gib|gibibyte|gibibytes", "gibibájtot", "gibibájtra"),
    )
}
