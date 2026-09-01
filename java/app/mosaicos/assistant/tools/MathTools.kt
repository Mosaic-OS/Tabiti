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
package app.mosaicos.assistant.tools

import org.json.JSONObject
import java.util.Locale
import kotlin.math.E
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cbrt
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

internal object ExpressionEvaluator {

    class SyntaxError(message: String) : Exception(message)

    fun evaluate(source: String): Double {
        val parser = Parser(source)
        val value = parser.parseSum()
        parser.expectEnd()
        return value
    }

    private class Parser(private val source: String) {
        private var index = 0

        private fun skipSpace() {
            while (index < source.length && source[index].isWhitespace()) index++
        }

        private fun peek(): Char? {
            skipSpace()
            return source.getOrNull(index)
        }

        fun expectEnd() {
            if (peek() != null) throw SyntaxError("Unexpected \"${source[index]}\"")
        }

        fun parseSum(): Double {
            var value = parseProduct()
            while (true) {
                when (peek()) {
                    '+' -> { index++; value += parseProduct() }
                    '-' -> { index++; value -= parseProduct() }
                    else -> return value
                }
            }
        }

        private fun parseProduct(): Double {
            var value = parsePower()
            while (true) {
                when (peek()) {
                    '*', '×' -> { index++; value *= parsePower() }
                    '/', '÷' -> {
                        index++
                        val divisor = parsePower()
                        if (divisor == 0.0) throw SyntaxError("Division by zero")
                        value /= divisor
                    }
                    '%' -> {
                        index++
                        val divisor = parsePower()
                        if (divisor == 0.0) throw SyntaxError("Division by zero")
                        value %= divisor
                    }
                    else -> return value
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            return if (peek() == '^') {
                index++
                base.pow(parsePower())
            } else {
                base
            }
        }

        private fun parseUnary(): Double = when (peek()) {
            '-' -> { index++; -parseUnary() }
            '+' -> { index++; parseUnary() }
            else -> parseAtom()
        }

        private fun parseAtom(): Double {
            val character = peek() ?: throw SyntaxError("Expression ended early")
            if (character == '(') {
                index++
                val value = parseSum()
                if (peek() != ')') throw SyntaxError("Missing closing bracket")
                index++
                return value
            }
            if (character.isLetter()) return parseNamed()
            val start = index
            while (index < source.length && (source[index].isDigit() || source[index] == '.')) {
                index++
            }
            if (start == index) throw SyntaxError("Unexpected \"$character\"")
            return source.substring(start, index).toDoubleOrNull()
                ?: throw SyntaxError("Bad number \"${source.substring(start, index)}\"")
        }

        private fun parseNamed(): Double {
            val start = index
            while (index < source.length && source[index].isLetterOrDigit()) {
                index++
            }
            val name = source.substring(start, index).lowercase(Locale.US)

            if (peek() != '(') {
                return CONSTANTS[name] ?: throw SyntaxError("Unknown name \"$name\"")
            }
            val function = FUNCTIONS[name] ?: throw SyntaxError("Unknown function \"$name\"")
            index++
            val argument = parseSum()
            if (peek() != ')') throw SyntaxError("Missing closing bracket after $name")
            index++

            val value = function(argument)
            if (!value.isFinite()) throw SyntaxError("$name is undefined at that value")
            return value
        }
    }

    private val CONSTANTS = mapOf("pi" to PI, "e" to E)

    private val FUNCTIONS: Map<String, (Double) -> Double> = mapOf(
        "sin" to { v -> sin(v) },
        "cos" to { v -> cos(v) },
        "tan" to { v -> tan(v) },
        "asin" to { v -> asin(v) },
        "acos" to { v -> acos(v) },
        "atan" to { v -> atan(v) },
        "sqrt" to { v -> sqrt(v) },
        "cbrt" to { v -> cbrt(v) },
        "ln" to { v -> ln(v) },
        "log" to { v -> log10(v) },
        "log10" to { v -> log10(v) },
        "log2" to { v -> log2(v) },
        "exp" to { v -> exp(v) },
        "abs" to { v -> abs(v) },
        "floor" to { v -> floor(v) },
        "ceil" to { v -> ceil(v) },
        "round" to { v -> round(v) },
    )
}


internal fun formatNumber(value: Double): String {
    if (!value.isFinite()) return "undefined"
    if (abs(value) < 1e15 && value == value.roundToLong().toDouble()) {
        return value.roundToLong().toString()
    }
    return String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')
}

class CalculateTool : Tool {
    override val name = "calculate"
    override val description =
        "Evaluate maths exactly. Supports + - * / % ^ ( ), pi, e, sin cos tan asin acos atan " +
            "sqrt cbrt ln log log2 exp abs floor ceil round. Radians."
    override val parameters = schema(
        Triple("expression", "string", ""),
        required = listOf("expression"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val expression = arguments.optString("expression").trim()
        if (expression.isEmpty()) {
            return ToolResult.failure("No expression was given.")
        }
        return try {
            val value = ExpressionEvaluator.evaluate(expression)
            if (!value.isFinite()) {
                ToolResult.failure("The result is not a finite number.")
            } else {
                ToolResult.of("expression" to expression, "result" to formatNumber(value))
            }
        } catch (error: ExpressionEvaluator.SyntaxError) {
            ToolResult.failure(error.message ?: "The expression could not be read.")
        }
    }
}

private data class UnitSpec(val canonical: String, val factor: Double, val offset: Double = 0.0)

class ConvertUnitsTool : Tool {
    override val name = "convert_units"
    override val description =
        "Convert between units of length, mass, temperature, volume, speed or data."
    override val parameters = schema(
        Triple("value", "number", ""),
        Triple("from", "string", "e.g. km, kg, celsius, litre, mph, mb"),
        Triple("to", "string", ""),
        required = listOf("value", "from", "to"),
    )

    override fun execute(arguments: JSONObject): ToolResult {
        val value = arguments.optDouble("value", Double.NaN)
        if (!value.isFinite()) {
            return ToolResult.failure("The value to convert was not a number.")
        }
        val fromKey = normalise(arguments.optString("from"))
        val toKey = normalise(arguments.optString("to"))
        val from = UNITS[fromKey] ?: return ToolResult.failure("Unknown unit \"$fromKey\".")
        val to = UNITS[toKey] ?: return ToolResult.failure("Unknown unit \"$toKey\".")
        if (from.canonical != to.canonical) {
            return ToolResult.failure("Cannot convert ${from.canonical} to ${to.canonical}.")
        }

        val base = value * from.factor + from.offset
        val converted = (base - to.offset) / to.factor
        return ToolResult.of(
            "value" to formatNumber(value),
            "from" to fromKey,
            "to" to toKey,
            "result" to formatNumber(converted),
        )
    }

    private fun normalise(raw: String) = raw.trim().lowercase(Locale.US).removeSuffix(".")

    private companion object {
        val UNITS: Map<String, UnitSpec> = buildMap {
            fun alias(spec: UnitSpec, vararg names: String) = names.forEach { put(it, spec) }

            alias(UnitSpec("length", 1.0), "m", "meter", "meters", "metre", "metres")
            alias(UnitSpec("length", 1000.0), "km", "kilometer", "kilometers", "kilometre", "kilometres")
            alias(UnitSpec("length", 0.01), "cm", "centimeter", "centimeters", "centimetre", "centimetres")
            alias(UnitSpec("length", 0.001), "mm", "millimeter", "millimeters", "millimetre", "millimetres")
            alias(UnitSpec("length", 1609.344), "mi", "mile", "miles")
            alias(UnitSpec("length", 0.9144), "yd", "yard", "yards")
            alias(UnitSpec("length", 0.3048), "ft", "foot", "feet")
            alias(UnitSpec("length", 0.0254), "in", "inch", "inches")
            alias(UnitSpec("length", 1852.0), "nmi", "nautical mile", "nautical miles")

            alias(UnitSpec("mass", 1.0), "g", "gram", "grams")
            alias(UnitSpec("mass", 1000.0), "kg", "kilogram", "kilograms")
            alias(UnitSpec("mass", 0.001), "mg", "milligram", "milligrams")
            alias(UnitSpec("mass", 1_000_000.0), "t", "tonne", "tonnes", "metric ton")
            alias(UnitSpec("mass", 453.59237), "lb", "lbs", "pound", "pounds")
            alias(UnitSpec("mass", 28.349523125), "oz", "ounce", "ounces")
            alias(UnitSpec("mass", 6350.29318), "st", "stone", "stones")

            alias(UnitSpec("temperature", 1.0), "k", "kelvin")
            alias(UnitSpec("temperature", 1.0, 273.15), "c", "celsius", "centigrade")
            alias(UnitSpec("temperature", 5.0 / 9.0, 273.15 - 32.0 * 5.0 / 9.0), "f", "fahrenheit")

            alias(UnitSpec("volume", 1.0), "l", "litre", "litres", "liter", "liters")
            alias(UnitSpec("volume", 0.001), "ml", "millilitre", "millilitres", "milliliter", "milliliters")
            alias(UnitSpec("volume", 3.785411784), "gal", "gallon", "gallons")
            alias(UnitSpec("volume", 0.473176473), "pt", "pint", "pints")
            alias(UnitSpec("volume", 0.2365882365), "cup", "cups")

            alias(UnitSpec("speed", 1.0), "m/s", "mps", "meters per second")
            alias(UnitSpec("speed", 1000.0 / 3600.0), "km/h", "kmh", "kph", "kilometers per hour")
            alias(UnitSpec("speed", 1609.344 / 3600.0), "mph", "miles per hour")
            alias(UnitSpec("speed", 1852.0 / 3600.0), "kn", "knot", "knots")

            alias(UnitSpec("data", 1.0), "b", "byte", "bytes")
            alias(UnitSpec("data", 1000.0), "kb", "kilobyte", "kilobytes")
            alias(UnitSpec("data", 1e6), "mb", "megabyte", "megabytes")
            alias(UnitSpec("data", 1e9), "gb", "gigabyte", "gigabytes")
            alias(UnitSpec("data", 1e12), "tb", "terabyte", "terabytes")
            alias(UnitSpec("data", 1024.0), "kib", "kibibyte", "kibibytes")
            alias(UnitSpec("data", 1024.0 * 1024), "mib", "mebibyte", "mebibytes")
            alias(UnitSpec("data", 1024.0 * 1024 * 1024), "gib", "gibibyte", "gibibytes")
        }
    }
}
