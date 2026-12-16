package app.talktype

import java.text.Normalizer

/**
 * Hesitações que não são palavras de verdade. "tipo", "né" e "então" ficam de fora de propósito:
 * existem na língua ("esse tipo de coisa"). Quem quiser tira-las também pode acrescentar na lista.
 */
const val DEFAULT_FILLERS = "hum, hmm, humm, ahn, ãh, ãhn, éh, ehn, uh, uhm, umm"

/** Tira hesitações do texto, arrumando as vírgulas e a maiúscula de quem vem depois. Sem IA, sem internet. */
object Fillers {
    fun parse(csv: String): List<String> =
        csv.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private const val PUNCT = ".,;:!?…)"
    private const val ENDERS = ".!?…"

    fun remove(text: String, words: List<String>): String {
        if (words.isEmpty() || text.isBlank()) return text
        val alt = words.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        val pattern = Regex("(?<![\\p{L}\\p{N}])(?:$alt)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        var out = text
        var guard = 0
        while (guard++ < 200) {
            val m = pattern.find(out) ?: break
            var start = m.range.first
            var end = m.range.last + 1
            val prefix = out.substring(0, start).trimEnd()
            val atSentenceStart = prefix.isEmpty() || prefix.last() in ENDERS
            // Pontuação que acompanha a hesitação: "hum, " ou "hum... ".
            var i = end
            while (i < out.length && out[i] == ' ') i++
            when {
                i < out.length && (out[i] == ',' || out[i] == ';') -> {
                    i++
                    while (i < out.length && out[i] == ' ') i++
                    end = i
                }
                out.startsWith("...", i) || (i < out.length && out[i] == '…') -> {
                    i += if (out[i] == '…') 1 else 3
                    while (i < out.length && out[i] == ' ') i++
                    end = i
                }
                atSentenceStart && i < out.length && out[i] in ENDERS -> {
                    // A frase era só a hesitação ("Hum. Eu acho..."): leva o ponto junto.
                    while (i < out.length && out[i] in ENDERS) i++
                    while (i < out.length && out[i] == ' ') i++
                    end = i
                }
                else -> end = i
            }
            // Se o que sobra é pontuação ou o fim do texto, não deixa espaço pendurado antes dela.
            if (end >= out.length || out[end] in PUNCT) {
                while (start > 0 && out[start - 1] == ' ') start--
                // "acho, hum." -> "acho." (a vírgula não tem mais motivo)
                if (start > 0 && (out[start - 1] == ',' || out[start - 1] == ';') && (end >= out.length || out[end] in ENDERS)) start--
            }
            out = out.removeRange(start, end)
            // Quem vem depois de um fim de frase (ou do começo do texto) começa com maiúscula.
            if (atSentenceStart && start < out.length && out[start].isLowerCase()) {
                out = out.replaceRange(start, start + 1, out[start].uppercase())
            }
        }
        return out.trim()
    }
}

/**
 * Troca palavras do texto que são parecidas com as da lista "palavras incomuns" pela grafia da
 * lista (por exemplo, "cloud code" por "Claude Code"). A comparação é pela escrita, não pelo som:
 * minúsculas, sem acento e com letras que soam igual juntas (c/k/qu, ph/f, y/i...).
 */
object Vocab {
    fun parse(s: String): List<String> =
        s.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private val ratios = floatArrayOf(0.16f, 0.26f, 0.34f)
    private val wordRe = Regex("[\\p{L}\\p{N}]+(?:['’-][\\p{L}\\p{N}]+)*")

    /** [level]: 0 conservador, 1 equilibrado, 2 agressivo. */
    fun apply(text: String, terms: List<String>, level: Int): String {
        if (terms.isEmpty() || text.isBlank()) return text
        var out = text
        for (term in terms) {
            val n = term.split(Regex("\\s+")).size.coerceIn(1, 4)
            val tNorm = fold(term)
            if (tNorm.isEmpty()) continue
            val allowed = (tNorm.length * ratios[level.coerceIn(0, 2)]).toInt()
            val tokens = wordRe.findAll(out).map { it.range.first to it.range.last + 1 }.toList()
            val edits = ArrayList<Triple<Int, Int, String>>()
            var i = 0
            while (i + n <= tokens.size) {
                // As palavras da janela têm de estar separadas só por espaço (nada de vírgula no meio).
                var contiguous = true
                for (k in i until i + n - 1) {
                    if (out.substring(tokens[k].second, tokens[k + 1].first).isNotBlank()) contiguous = false
                }
                if (!contiguous) { i++; continue }
                val from = tokens[i].first
                val to = tokens[i + n - 1].second
                val window = out.substring(from, to)
                if (window != term && matches(fold(window), tNorm, allowed)) {
                    edits.add(Triple(from, to, term))
                    i += n
                } else {
                    i++
                }
            }
            for ((from, to, rep) in edits.asReversed()) out = out.replaceRange(from, to, rep)
        }
        return out
    }

    private fun matches(w: String, t: String, allowed: Int): Boolean {
        if (w == t) return true
        if (allowed <= 0 || t.length < 5 || w.length < 4) return false
        if (w[0] != t[0]) return false
        if (kotlin.math.abs(w.length - t.length) > allowed) return false
        return distance(w, t, allowed) <= allowed
    }

    /** Escrita reduzida para comparar: sem acento, sem pontuação e com letras de som parecido unificadas. */
    internal fun fold(s: String): String {
        var x = s.lowercase().replace('ç', 's')
        x = Normalizer.normalize(x, Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        x = x.filter { it.isLetterOrDigit() }
        x = x.replace("ph", "f").replace("th", "t").replace("ck", "k").replace("qu", "k").replace("q", "k")
            .replace("sh", "x").replace("ch", "x")
        // c antes de e/i/y soa como s; nos outros casos soa como k.
        val sb = StringBuilder()
        for ((idx, c) in x.withIndex()) {
            sb.append(
                when (c) {
                    'c' -> if (idx + 1 < x.length && x[idx + 1] in "eiy") 's' else 'k'
                    'y' -> 'i'
                    'w' -> 'u'
                    'z' -> 's'
                    'h' -> ' '
                    else -> c
                },
            )
        }
        val noH = sb.toString().replace(" ", "")
        // Letras repetidas contam como uma só ("ss", "ll").
        val collapsed = StringBuilder()
        for (c in noH) if (collapsed.isEmpty() || collapsed.last() != c) collapsed.append(c)
        return collapsed.toString()
    }

    /** Distância de edição (inserir, apagar, trocar), parando cedo quando já passou do limite. */
    private fun distance(a: String, b: String, limit: Int): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                rowMin = minOf(rowMin, cur[j])
            }
            if (rowMin > limit) return limit + 1
            prev = cur
        }
        return prev[b.length]
    }
}

/**
 * Ajusta o texto ditado ao contexto já presente na caixa de texto (antes e depois do cursor):
 * maiúscula/minúscula inicial, ponto final sobrando no meio de uma frase e espaços para nunca
 * colar o ditado grudado no texto existente.
 */
object ContextAdjust {
    data class Result(val text: String, val full: String, val cursorOffset: Int = full.length)

    private val ABBREVIATIONS = setOf("etc", "sr", "sra", "dr", "dra", "prof", "profa", "ex", "obs", "tel", "av", "eng")

    /** Extrai do vocabulário e das correções os termos que começam com maiúscula (nomes próprios, marcas). */
    fun protectedTerms(vocabulary: String, replacements: String): Set<String> {
        val out = HashSet<String>()
        fun addFirstWord(phrase: String) {
            val w = phrase.trim().takeWhile { it.isLetterOrDigit() || it == '\'' || it == '’' }
            if (w.isNotEmpty() && w[0].isUpperCase()) out.add(w)
        }
        for (term in Vocab.parse(vocabulary)) addFirstWord(term)
        for (line in replacements.lines()) {
            val parts = line.split("->", "=>", "=", limit = 2)
            if (parts.size == 2) addFirstWord(parts[1])
        }
        return out
    }

    /** Verdadeiro quando o cursor está no começo do campo, de uma linha ou logo após fim de frase. */
    fun needsSentenceStart(before: String): Boolean {
        val trimmed = before.trimEnd(' ', '\t', '\u00A0')
        if (trimmed.isEmpty()) return true
        val last = trimmed.last()
        if (last == '\n' || last == '\r') return true
        if (last in ".!?…") return true
        val lineStart = trimmed.lastIndexOf('\n') + 1
        val line = trimmed.substring(lineStart).trim()
        if (line.length == 1 && line[0] in "-–—•*") return true
        return false
    }

    fun prepare(
        text: String,
        before: String,
        after: String,
        aiUsedContext: Boolean = false,
        protectedTerms: Set<String> = emptySet(),
    ): Result {
        var body = text.trim()
        if (body.isEmpty()) return Result("", "")
        if (!aiUsedContext) {
            body = adjustCase(body, before, protectedTerms)
        } else if (atLineStart(before)) {
            // A IA às vezes se confunde com a vírgula da linha de cima ("Boa tarde,") e começa em
            // minúscula. Em começo de campo ou de linha a maiúscula é regra.
            body = capitalizeLineStart(body)
        }
        body = adjustTrailingPeriod(body, after)
        val lead = leadingSpacer(before, body)
        val trail = trailingSpacer(body, after)
        return Result(text = body, full = lead + body + trail, cursorOffset = lead.length + body.length)
    }

    /** O cursor está no começo do campo ou de uma linha (só espaços antes dele)? */
    private fun atLineStart(before: String): Boolean {
        val trimmed = before.trimEnd(' ', '\t', '\u00A0')
        return trimmed.isEmpty() || trimmed.last() == '\n' || trimmed.last() == '\r'
    }

    private fun capitalizeLineStart(text: String): String =
        if (text.isNotEmpty() && text[0].isLowerCase() && !looksTechnicalStart(text)) text[0].uppercase() + text.substring(1) else text

    private fun adjustCase(text: String, before: String, protectedTerms: Set<String>): String {
        if (text.isEmpty()) return text
        return if (needsSentenceStart(before)) {
            if (text[0].isLowerCase() && !looksTechnicalStart(text)) {
                text[0].uppercase() + text.substring(1)
            } else {
                text
            }
        } else {
            if (text[0].isUpperCase() && !shouldKeepCapital(text, protectedTerms)) {
                text[0].lowercase() + text.substring(1)
            } else {
                text
            }
        }
    }

    private fun looksTechnicalStart(text: String): Boolean {
        val token = text.takeWhile { !it.isWhitespace() }
        if (token.isEmpty()) return false
        if (token.startsWith("-") || token.startsWith("/") || token.startsWith("\\")) return true
        return "://" in token || '/' in token || '\\' in token || '@' in token || '_' in token ||
            (token.indexOf('.') in 1 until token.lastIndex)
    }

    private fun shouldKeepCapital(text: String, protectedTerms: Set<String>): Boolean {
        val word = text.takeWhile { it.isLetterOrDigit() || it == '\'' || it == '’' }
        if (word.isEmpty() || !word[0].isUpperCase()) return true
        if (word == "I" || word.startsWith("I'") || word.startsWith("I’")) return true
        val letters = word.filter { it.isLetter() }
        // Siglas ("API", "CPF", "OK") e marcas com maiúscula interna ("GodSpeak", "WhatsApp", "YouTube").
        if (letters.length >= 2 && letters.drop(1).any { it.isUpperCase() }) return true
        if (word in protectedTerms) return true
        return false
    }

    private fun adjustTrailingPeriod(text: String, after: String): String {
        if (!text.endsWith('.') || text.endsWith("..")) return text
        val afterTrim = after.trimStart(' ', '\t', '\u00A0')
        if (afterTrim.isEmpty()) return text
        val next = afterTrim[0]
        val withoutDot = text.dropLast(1)
        val lastWord = withoutDot.takeLastWhile { it.isLetter() }.lowercase()
        if (lastWord in ABBREVIATIONS) return text
        return if (next == '.' || next.isLowerCase() || next in ",;:)]}»”’") withoutDot else text
    }

    private fun leadingSpacer(before: String, text: String): String {
        if (before.isEmpty() || text.isEmpty()) return ""
        val prev = before.last()
        val first = text.first()
        if (prev.isWhitespace()) return ""
        if (prev in "([{«“‘/") return ""
        if (prev == '-' && before.length >= 2 && before[before.length - 2].isLetterOrDigit()) return ""
        if (first in ".,;:!?…)]}»”’") return ""
        return " "
    }

    private fun trailingSpacer(text: String, after: String): String {
        if (after.isEmpty() || text.isEmpty()) return ""
        val last = text.last()
        val next = after.first()
        if (next.isWhitespace()) return ""
        if (last.isWhitespace() || last in "([{«“‘/") return ""
        if (next in ".,;:!?…)]}»”’\"'") return ""
        return " "
    }
}
