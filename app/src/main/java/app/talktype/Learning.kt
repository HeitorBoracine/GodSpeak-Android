package app.talktype

import kotlin.math.max

/**
 * Learns from the user's edits: after a dictation is inserted, comparing the text the user ended up
 * with against what was inserted shows which words the recognizer got wrong. Only small, name-like
 * fixes are kept (a "hike vision" -> "Hikvision" kind of edit), never rewrites.
 */
object CorrectionLearner {
    data class Fix(val heard: String, val meant: String)

    private const val MAX_TOKENS = 400
    private const val MAX_WORDS_PER_SIDE = 3
    private const val MAX_CHANGED_WORDS = 12
    private const val MAX_HUNKS = 3
    private const val MIN_LETTERS = 4

    private fun core(token: String) = token.trim { !it.isLetterOrDigit() }

    private fun tokens(text: String) = text.split(Regex("\\s+")).map { core(it) }.filter { it.isNotEmpty() }

    private fun norm(s: String) = s.filter { it.isLetterOrDigit() }.lowercase()

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    /** Fixes the user made between [before] (what we inserted) and [after] (what the field holds now). */
    fun learn(before: String, after: String): List<Fix> {
        val a = tokens(before)
        val b = tokens(after)
        if (a.isEmpty() || b.isEmpty() || a.size > MAX_TOKENS || b.size > MAX_TOKENS) return emptyList()
        // The field was cleared or replaced (message sent, new text typed): nothing to learn.
        if (b.size * 2 < a.size) return emptyList()
        if (a == b) return emptyList()

        // Longest common subsequence over words, then group what is left over into hunks.
        val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.size - 1 downTo 0) {
            for (j in b.size - 1 downTo 0) {
                lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else max(lcs[i + 1][j], lcs[i][j + 1])
            }
        }
        val hunks = mutableListOf<Pair<IntRange, IntRange>>()
        var i = 0
        var j = 0
        var oi = -1
        var oj = -1
        fun close() {
            if (oi >= 0) hunks += (oi until i) to (oj until j)
            oi = -1
            oj = -1
        }
        while (i < a.size || j < b.size) {
            if (i < a.size && j < b.size && a[i] == b[j]) {
                close()
                i++
                j++
            } else {
                if (oi < 0) {
                    oi = i
                    oj = j
                }
                if (j < b.size && (i >= a.size || lcs[i][j + 1] >= lcs[i + 1][j])) j++ else i++
            }
        }
        close()

        if (hunks.size > MAX_HUNKS) return emptyList()
        if (hunks.sumOf { it.first.count() + it.second.count() } > MAX_CHANGED_WORDS) return emptyList()

        val fixes = mutableListOf<Fix>()
        for ((old, new) in hunks) {
            val oldWords = a.slice(old)
            val newWords = b.slice(new)
            if (oldWords.isEmpty() || newWords.isEmpty()) continue
            if (oldWords.size > MAX_WORDS_PER_SIDE || newWords.size > MAX_WORDS_PER_SIDE) continue
            val heard = oldWords.joinToString(" ")
            val meant = newWords.joinToString(" ")
            val nh = norm(heard)
            val nm = norm(meant)
            if (nh.length < MIN_LETTERS || nm.length < MIN_LETTERS) continue
            // Names and terms carry a capital letter or a digit; plain-word rewrites are not learned.
            if (meant.none { it.isUpperCase() || it.isDigit() }) continue
            val sentenceStart = new.first == 0
            if (nh == nm && sentenceStart) continue
            val limit = max(1, (max(nh.length, nm.length) * 0.45).toInt())
            if (nh != nm && distance(nh, nm) > limit) continue
            // A pure capitalization change of a plain word ("casa" -> "Casa") is too ambiguous to learn.
            if (heard.equals(meant, ignoreCase = true)) continue
            fixes += Fix(heard.lowercase(), meant)
        }
        return fixes.distinct()
    }

    /** Stores [fixes] in the dictionary (corrections + uncommon words); returns the ones that were new. */
    fun save(fixes: List<Fix>): List<Fix> {
        val added = mutableListOf<Fix>()
        val rules = Prefs.replacements.lines().filter { it.isNotBlank() }.toMutableList()
        val known = rules.mapNotNull { it.split("->", "=>", "=", limit = 2).takeIf { p -> p.size == 2 }?.get(0)?.trim()?.lowercase() }.toMutableSet()
        val words = Prefs.vocabulary.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        for (f in fixes) {
            if (f.heard in known) continue
            rules += "${f.heard} -> ${f.meant}"
            known += f.heard
            added += f
            if (words.none { it.equals(f.meant, ignoreCase = true) }) words += f.meant
        }
        if (added.isNotEmpty()) {
            Prefs.replacements = rules.joinToString("\n")
            Prefs.vocabulary = words.joinToString(", ")
        }
        return added
    }
}
