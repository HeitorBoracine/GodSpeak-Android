package app.talktype

/**
 * Números por extenso em português -> dígitos: "vinte e cinco" -> "25", "cento e vinte" -> "120",
 * "dois mil e quinhentos" -> "2500", "três vírgula cinco" -> "3,5", "dez por cento" -> "10%".
 * Um "um"/"uma" sozinho fica como texto (é artigo). Mesma lógica do GodSpeak Windows.
 */
object NumbersPt {
    private sealed class W {
        data class Unit(val n: Long) : W()
        data class Teen(val n: Long) : W()
        data class Tens(val n: Long) : W()
        data class Hundreds(val n: Long) : W()
        object Thousand : W()
        object Million : W()
    }

    private val WORDS: Map<String, W> = buildMap {
        fun put(n: W, vararg ws: String) = ws.forEach { put(it, n) }
        put(W.Unit(0), "zero"); put(W.Unit(1), "um", "uma"); put(W.Unit(2), "dois", "duas")
        put(W.Unit(3), "três", "tres"); put(W.Unit(4), "quatro"); put(W.Unit(5), "cinco")
        put(W.Unit(6), "seis"); put(W.Unit(7), "sete"); put(W.Unit(8), "oito"); put(W.Unit(9), "nove")
        put(W.Teen(10), "dez"); put(W.Teen(11), "onze"); put(W.Teen(12), "doze"); put(W.Teen(13), "treze")
        put(W.Teen(14), "catorze", "quatorze"); put(W.Teen(15), "quinze")
        put(W.Teen(16), "dezesseis", "dezasseis"); put(W.Teen(17), "dezessete", "dezassete")
        put(W.Teen(18), "dezoito"); put(W.Teen(19), "dezenove", "dezanove")
        put(W.Tens(20), "vinte"); put(W.Tens(30), "trinta"); put(W.Tens(40), "quarenta")
        put(W.Tens(50), "cinquenta"); put(W.Tens(60), "sessenta"); put(W.Tens(70), "setenta")
        put(W.Tens(80), "oitenta"); put(W.Tens(90), "noventa")
        put(W.Hundreds(100), "cem", "cento"); put(W.Hundreds(200), "duzentos", "duzentas")
        put(W.Hundreds(300), "trezentos", "trezentas"); put(W.Hundreds(400), "quatrocentos", "quatrocentas")
        put(W.Hundreds(500), "quinhentos", "quinhentas"); put(W.Hundreds(600), "seiscentos", "seiscentas")
        put(W.Hundreds(700), "setecentos", "setecentas"); put(W.Hundreds(800), "oitocentos", "oitocentas")
        put(W.Hundreds(900), "novecentos", "novecentas")
        put(W.Thousand, "mil"); put(W.Million, "milhão", "milhao", "milhões", "milhoes")
    }

    private data class Tok(val text: String, val word: Boolean, val space: Boolean)

    private fun tokenize(text: String): List<Tok> {
        val out = ArrayList<Tok>()
        val sb = StringBuilder()
        var kind = 0 // 1 palavra, 2 espaço
        fun flush() { if (sb.isNotEmpty()) { out.add(Tok(sb.toString(), kind == 1, kind == 2)); sb.setLength(0) } }
        for (ch in text) {
            val k = if (ch.isLetter()) 1 else if (ch.isWhitespace()) 2 else 0
            if (k == 0) { flush(); out.add(Tok(ch.toString(), false, false)); kind = 0 }
            else { if (k != kind) flush(); kind = k; sb.append(ch) }
        }
        flush()
        return out
    }

    private fun wordAt(t: List<Tok>, i: Int): W? = t.getOrNull(i)?.takeIf { it.word }?.let { WORDS[it.text.lowercase()] }

    private fun valueOf(words: List<W>): Long? {
        var total = 0L
        var current = 0L
        var hasTens = false
        var hasUnit = false
        var hasHundreds = false
        for (w in words) {
            when (w) {
                is W.Unit -> { if (hasUnit || (hasTens && current % 10 != 0L)) return null; current += w.n; hasUnit = true }
                is W.Teen -> { if (hasTens || hasUnit) return null; current += w.n; hasTens = true }
                is W.Tens -> { if (hasTens || hasUnit) return null; current += w.n; hasTens = true }
                is W.Hundreds -> { if (hasHundreds || hasTens || hasUnit) return null; current += w.n; hasHundreds = true }
                W.Thousand, W.Million -> {
                    val mult = if (w == W.Thousand) 1_000L else 1_000_000L
                    if (current == 0L) current = 1
                    total += current * mult
                    current = 0; hasTens = false; hasUnit = false; hasHundreds = false
                }
            }
        }
        return total + current
    }

    private fun isE(t: Tok?) = t != null && t.word && t.text.lowercase() == "e"

    /** Palavras de número que começam em [start] e o índice do token seguinte ao último. */
    private fun read(t: List<Tok>, start: Int): Pair<List<W>, Int> {
        var words = emptyList<W>()
        var end = start
        var k = start
        while (true) {
            val w = wordAt(t, k) ?: break
            val trial = words + w
            if (valueOf(trial) == null) break
            words = trial
            end = k + 1
            var m = k + 1
            if (t.getOrNull(m)?.space == true) m++ else break
            if (isE(t.getOrNull(m))) {
                if (t.getOrNull(m + 1)?.space == true && wordAt(t, m + 2) != null) m += 2 else break
            }
            if (wordAt(t, m) != null) k = m else break
        }
        return words to end
    }

    fun toDigits(text: String): String {
        val t = tokenize(text)
        val out = StringBuilder()
        var i = 0
        while (i < t.size) {
            if (wordAt(t, i) == null) { out.append(t[i].text); i++; continue }
            val (words, end) = read(t, i)
            val article = words.size == 1 && words[0] == W.Unit(1)
            if (words.isEmpty() || article) { out.append(t[i].text); i++; continue }
            val digits = StringBuilder((valueOf(words) ?: 0).toString())
            var next = end
            // Parte decimal: "três vírgula cinco".
            if (t.getOrNull(next)?.space == true) {
                val sep = t.getOrNull(next + 1)?.takeIf { it.word }?.text?.lowercase()
                if (sep == "vírgula" || sep == "virgula") {
                    var k = next + 2
                    val frac = StringBuilder()
                    var last = next
                    while (k < t.size) {
                        if (t[k].space) { k++; continue }
                        val u = wordAt(t, k) as? W.Unit ?: break
                        frac.append(u.n); last = k + 1; k++
                    }
                    if (frac.isNotEmpty()) { digits.append(',').append(frac); next = last }
                }
            }
            // "dez por cento" -> 10%
            if (t.getOrNull(next)?.space == true &&
                t.getOrNull(next + 1)?.text?.lowercase() == "por" &&
                t.getOrNull(next + 2)?.space == true &&
                t.getOrNull(next + 3)?.text?.lowercase() == "cento"
            ) { digits.append('%'); next += 4 }
            out.append(digits)
            i = next
        }
        return out.toString()
    }
}
