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

private val combiningMarks = Regex("\\p{M}+")
private val accusativeEnding = Regex(".*[bcdfghjklmnpqrsztvwxz](ot|et|öt)$")
private val hungarianEnding = Regex(".*[aeiouíóöőúüűjlnrsyz]t$")
private val ordinaryCharacters = Regex("[+0-9 ()\\-.]+")
private val ordinaryNumber = Regex("\\+?[0-9]{3,15}")

internal object ContactNames {
    fun key(value: String): String = TranscriptNormalizer.normalize(value)
    fun fold(value: String): String = Normalizer.normalize(key(value), Normalizer.Form.NFD)
        .replace(combiningMarks, "")

    fun accusative(value: String, hungarian: Boolean = false): Set<String> {
        val tokens = key(value).split(' ')
        val candidates = linkedSetOf<String>()
        tokens.forEachIndexed { index, token ->
            val stem = when {
                token.length < 4 -> null
                token.endsWith("át") -> token.dropLast(2) + "a"
                token.endsWith("ét") -> token.dropLast(2) + "e"
                accusativeEnding.matches(token) -> token.dropLast(2)
                // A bare -t also follows English names such as Albert, so only Hungarian calls strip it.
                hungarian && hungarianEnding.matches(token) -> token.dropLast(1)
                else -> null
            }
            if (stem != null) candidates += tokens.toMutableList().apply { set(index, stem) }.joinToString(" ")
        }
        return candidates
    }

    data class IndexedName(val key: String, val folded: String, val cap: Double)

    fun index(names: List<Pair<String, Double>>): List<IndexedName> = names.mapNotNull { (name, cap) ->
        if (name.isBlank() || name.length > 120) null else IndexedName(key(name), fold(name), cap)
    }

    fun score(query: String, names: List<Pair<String, Double>>, hungarian: Boolean = false): Double =
        scoreIndexed(query, index(names), hungarian)

    fun scoreIndexed(query: String, names: List<IndexedName>, hungarian: Boolean = false): Double {
        val exact = key(query)
        val folded = fold(query)
        val stems = accusative(query, hungarian)
        val suffixes = stems.map(::fold)
        fun wholeWords(needle: String, haystack: String): Boolean {
            val words = needle.split(' ')
            val available = haystack.split(' ')
            return words.size <= available.size && words.distinct().size == words.size &&
                words.all { it.length >= 2 && it in available }
        }
        return names.maxOfOrNull { (candidate, foldedName, cap) ->
            when {
                exact == candidate -> cap
                folded == foldedName -> minOf(cap, 0.98)
                candidate in stems -> minOf(cap, 0.98)
                wholeWords(exact, candidate) || stems.any { wholeWords(it, candidate) } -> minOf(cap, 0.96)
                suffixes.any { stem -> stem.split(' ').all { it in foldedName.split(' ') } } -> minOf(cap, 0.92)
                folded.split(' ').size <= foldedName.split(' ').size &&
                    folded.split(' ').all { q ->
                        q.length >= 2 && foldedName.split(' ').any { it.startsWith(q) }
                    } -> minOf(cap, 0.85)
                else -> {
                    val a = folded.split(' ')
                    val b = foldedName.split(' ')
                    if (a.size != b.size || a.any { it.length < 4 }) 0.0 else {
                        val similarity = a.indices.minOf { i ->
                            1.0 - distance(a[i], b[i]).toDouble() / maxOf(a[i].length, b[i].length)
                        }
                        if (similarity >= 0.70) minOf(cap, 0.89, similarity) else 0.0
                    }
                }
            }
        } ?: 0.0
    }

    private fun distance(a: String, b: String): Int {
        if (a.length > 120 || b.length > 120) return maxOf(a.length, b.length)
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1,
                d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
            }
        }
        return d[a.length][b.length]
    }
}

internal object ContactChoicePolicy {
    fun numberIndex(types: List<Int>, defaults: List<Boolean>, requested: Int?): Int? {
        require(types.size == defaults.size)
        val indices = types.indices.toList()
        return if (requested != null) indices.filter { types[it] == requested }.singleOrNull()
            else indices.filter { defaults[it] }.singleOrNull() ?: indices.singleOrNull()
    }

    fun automatic(scores: List<Double>, capped: Boolean, hasNumber: Boolean): Boolean {
        val best = scores.firstOrNull() ?: return false
        return !capped && hasNumber && best >= 0.95 && best - (scores.getOrNull(1) ?: 0.0) >= 0.15
    }
}

internal object ContactNumbers {
    fun ordinary(raw: String): String? {
        if (raw.length !in 1..64 || !ordinaryCharacters.matches(raw)) return null
        val number = raw.filterNot { it in " ()-." }
        return number.takeIf { ordinaryNumber.matches(it) }
    }
}
