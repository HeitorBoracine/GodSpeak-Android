package app.talktype

import java.io.IOException

/** Erro da API com o status HTTP. [model] é o modelo que estava sendo usado, quando se sabe. */
class ApiException(val code: Int, message: String, var model: String? = null) : IOException(message)

/** Todos os modelos tentados bateram o limite ou estão fora do ar. */
class AllModelsFailedException(val tried: Int) : IOException(
    tr(
        "os $tried modelos tentados bateram o limite ou estão indisponíveis. Tente de novo em alguns minutos",
        "all $tried models tried hit their limit or are unavailable. Try again in a few minutes",
    ),
)

/**
 * Modelo reserva da limpeza com IA: quando o modelo escolhido bate o limite do provedor (429), some
 * do ar (404) ou fica sobrecarregado (5xx), tenta o próximo da lista em vez de entregar o texto sem
 * limpar. Cada modelo tem a sua própria cota, então revezar entre eles multiplica o que dá para usar
 * por dia. Só vale com a opção ligada ([Prefs.cleanupFallback]).
 */
object CleanupFallback {
    /** Quantos modelos, no máximo, são tentados por limpeza (o escolhido e os reservas). */
    private const val MAX_ATTEMPTS = 4

    /**
     * Reservas da Groq, do que costuma limpar melhor para o que limpa pior. É onde cada modelo tem a
     * cota diária separada. São os modelos de chat da conta gratuita hoje.
     */
    private val GROQ_MODELS = listOf("openai/gpt-oss-120b", "qwen/qwen3.8-27b", "openai/gpt-oss-20b")

    /** Modelo -> até quando fica de fora (relógio em ms), para não gastar requisição no que se sabe esgotado. */
    private val cooldowns = HashMap<String, Long>()

    private fun reserves(): List<String> = if ("groq.com" in Prefs.cleanupBaseUrl.lowercase()) GROQ_MODELS else emptyList()

    /** Quais modelos tentar, em ordem. Sem reserva ligada (ou sem lista para o provedor), é só o escolhido. */
    @Synchronized
    fun candidates(selected: String, now: Long = System.currentTimeMillis()): List<String> {
        val list = ArrayList<String>()
        list.add(selected)
        if (Prefs.cleanupFallback) {
            for (m in reserves()) {
                if (list.size >= MAX_ATTEMPTS) break
                if (list.none { it.equals(m, ignoreCase = true) }) list.add(m)
            }
        }
        if (list.size == 1) return list
        // Pula os que se sabe esgotados, mas nunca fica sem nenhum para tentar.
        val ready = list.filter { (cooldowns[it.lowercase()] ?: 0L) <= now }
        return ready.ifEmpty { list }
    }

    /** Limite (429), modelo que não existe para a conta (404) ou provedor sobrecarregado (5xx). */
    fun shouldTryNext(code: Int) = code == 404 || code == 429 || code in 500..504

    /** Anota que o modelo não deve ser tentado por um tempo. */
    @Synchronized
    fun noteFailure(model: String, e: ApiException, now: Long = System.currentTimeMillis()) {
        val secs = when (e.code) {
            429 -> (waitSeconds(e.message.orEmpty()) ?: 60L).coerceIn(5L, 3600L)
            404 -> 3600L
            else -> 30L
        }
        cooldowns[model.lowercase()] = now + secs * 1000
    }

    /** "Please try again in 14m24s." vira o texto `14m24s`. */
    fun waitText(message: String): String? =
        Regex("try again in ([0-9hms.]+?)\\.?(?:\\s|$)").find(message)?.groupValues?.get(1)?.trimEnd('.')?.takeIf { it.isNotEmpty() }

    /** Converte `1h2m3.5s`, `14m24s`, `30s` ou `250ms` em segundos. */
    fun waitSeconds(message: String): Long? {
        val text = waitText(message) ?: return null
        var total = 0.0
        for (m in Regex("([0-9.]+)(ms|h|m|s)").findAll(text)) {
            val v = m.groupValues[1].toDoubleOrNull() ?: return null
            total += when (m.groupValues[2]) {
                "h" -> v * 3600
                "m" -> v * 60
                "ms" -> v / 1000
                else -> v
            }
        }
        return if (total > 0) Math.ceil(total).toLong() else null
    }

    /** O erro do provedor em português ou inglês, no lugar do texto cru (que vem em inglês e longo). */
    fun explain(e: Throwable): String {
        if (e !is ApiException) return e.message ?: e.javaClass.simpleName
        val model = e.model ?: Prefs.cleanupModel.trim()
        val msg = e.message.orEmpty()
        val lower = msg.lowercase()
        return when (e.code) {
            429 -> {
                val wait = waitText(msg)
                val day = "per day" in lower || "(rpd)" in lower || "(tpd)" in lower
                val minute = "per minute" in lower || "(rpm)" in lower || "(tpm)" in lower
                when {
                    day && wait != null -> tr("o limite diário do modelo $model acabou; libera de novo em cerca de $wait", "the daily limit for model $model has been reached; it frees up again in about $wait")
                    day -> tr("o limite diário do modelo $model acabou; tente de novo mais tarde", "the daily limit for model $model has been reached; try again later")
                    minute && wait != null -> tr("o modelo $model recebeu pedidos demais em pouco tempo; tente de novo em $wait", "model $model got too many requests in a short time; try again in $wait")
                    minute -> tr("o modelo $model recebeu pedidos demais em pouco tempo; tente de novo em instantes", "model $model got too many requests in a short time; try again shortly")
                    wait != null -> tr("o limite de uso do modelo $model foi atingido; tente de novo em $wait", "the usage limit for model $model has been reached; try again in $wait")
                    else -> tr("o limite de uso do modelo $model foi atingido; tente de novo mais tarde", "the usage limit for model $model has been reached; try again later")
                }
            }
            401, 403 -> tr("a chave de API foi recusada; confira se ela está correta", "the API key was rejected; check that it is correct")
            404 -> tr("o modelo $model não existe ou a sua conta não tem acesso a ele", "model $model does not exist or your account has no access to it")
            in 500..504 -> tr("o provedor está sobrecarregado ou fora do ar para o modelo $model; tente de novo em instantes", "the provider is overloaded or down for model $model; try again shortly")
            else -> msg
        }
    }
}
