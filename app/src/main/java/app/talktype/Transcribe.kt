package app.talktype

import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineCanaryModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/** On-device speech recognition. Keeps one model loaded at a time. */
object LocalTranscriber {
    private var loadedId: String? = null
    private var recognizer: OfflineRecognizer? = null

    /** Loads [m] if it is not already in memory. Slow the first time (reads hundreds of MB). */
    @Synchronized
    fun ensureLoaded(m: LocalModel): OfflineRecognizer {
        val lang = languageFor(m)
        val key = "${m.id}:$lang"
        recognizer?.let { if (loadedId == key) return it }
        unload()
        // As threads do modelo herdam esta prioridade: um pouco abaixo da interface, para a animação do botão
        // não engasgar quando o modelo usa todos os núcleos (só pesa se a interface e ele disputarem o mesmo núcleo).
        return withInferencePriority { load(m, lang, key) }
    }

    private fun load(m: LocalModel, lang: String, key: String): OfflineRecognizer {
        val model = OfflineModelConfig().apply {
            tokens = ModelStore.file(m, "tokens.txt")
            numThreads = 4
            provider = "cpu"
            debug = false
        }
        when (m.kind) {
            ModelKind.WHISPER -> {
                model.whisper = OfflineWhisperModelConfig().apply {
                    encoder = ModelStore.file(m, "encoder.onnx")
                    decoder = ModelStore.file(m, "decoder.onnx")
                    language = lang
                    task = "transcribe"
                }
                model.modelType = "whisper"
            }
            ModelKind.PARAKEET -> {
                model.transducer = OfflineTransducerModelConfig().apply {
                    encoder = ModelStore.file(m, "encoder.onnx")
                    decoder = ModelStore.file(m, "decoder.onnx")
                    joiner = ModelStore.file(m, "joiner.onnx")
                }
                model.modelType = "nemo_transducer"
            }
            ModelKind.CANARY -> {
                model.canary = OfflineCanaryModelConfig().apply {
                    encoder = ModelStore.file(m, "encoder.onnx")
                    decoder = ModelStore.file(m, "decoder.onnx")
                    srcLang = lang
                    tgtLang = lang
                    usePnc = true
                }
            }
            ModelKind.MOONSHINE -> {
                model.moonshine = OfflineMoonshineModelConfig().apply {
                    preprocessor = ModelStore.file(m, "preprocessor.onnx")
                    encoder = ModelStore.file(m, "encoder.onnx")
                    uncachedDecoder = ModelStore.file(m, "uncached_decoder.onnx")
                    cachedDecoder = ModelStore.file(m, "cached_decoder.onnx")
                }
            }
            ModelKind.SENSEVOICE -> {
                model.senseVoice = OfflineSenseVoiceModelConfig().apply {
                    this.model = ModelStore.file(m, "model.onnx")
                    language = lang
                    useInverseTextNormalization = true
                }
            }
        }
        val config = OfflineRecognizerConfig().apply {
            featConfig = FeatureConfig().apply {
                sampleRate = SAMPLE_RATE
                featureDim = 80
            }
            modelConfig = model
            decodingMethod = "greedy_search"
        }
        return OfflineRecognizer(null, config).also {
            recognizer = it
            loadedId = key
        }
    }

    /**
     * Idioma que o modelo vai usar. Modelos só de inglês têm idioma fixo; nos multilíngues vale o
     * "Código do idioma" das configurações (vazio = o modelo detecta sozinho, quando suporta).
     */
    private fun languageFor(m: LocalModel): String {
        val chosen = Prefs.language.trim().lowercase()
        return when (m.kind) {
            ModelKind.WHISPER -> m.language.ifEmpty { chosen }
            ModelKind.SENSEVOICE -> if (chosen in setOf("zh", "en", "ja", "ko", "yue")) chosen else "auto"
            ModelKind.CANARY -> if (chosen in setOf("en", "es", "de", "fr")) chosen else "en"
            else -> m.language
        }
    }

    @Synchronized
    fun transcribe(m: LocalModel, samples: FloatArray): String {
        val rec = ensureLoaded(m)
        return withInferencePriority {
            Pcm.split(samples).joinToString(" ") { piece ->
                val stream = rec.createStream()
                try {
                    stream.acceptWaveform(piece, SAMPLE_RATE)
                    rec.decode(stream)
                    rec.getResult(stream).text.trim()
                } finally {
                    stream.release()
                }
            }
        }
    }

    /** Roda [block] com prioridade um pouco menor que a da interface e devolve a prioridade original da thread. */
    private inline fun <T> withInferencePriority(block: () -> T): T {
        val before = android.os.Process.getThreadPriority(android.os.Process.myTid())
        android.os.Process.setThreadPriority(INFERENCE_PRIORITY)
        try {
            return block()
        } finally {
            android.os.Process.setThreadPriority(before)
        }
    }

    @Synchronized
    fun unload() {
        recognizer?.release()
        recognizer = null
        loadedId = null
    }
}

/** Speech-to-text and text cleanup through an OpenAI-compatible HTTP API. */
object CloudClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .build()

    private fun url(base: String, path: String) = base.trim().trimEnd('/') + path

    /**
     * A limpeza é só um "retoque": se a nuvem não responde rápido, vale mais ficar com o texto
     * transcrito do que esperar. Tempo total (conexão + resposta) = base + um pouco por tamanho do
     * texto, com teto. Sem nova tentativa: estourou, a limpeza é pulada.
     */
    private fun cleanupTimeoutMs(text: String) = (CLEANUP_BASE_TIMEOUT_MS + text.length / 300 * 1_000L).coerceAtMost(CLEANUP_MAX_TIMEOUT_MS)

    private fun send(req: Request.Builder, key: String, client: OkHttpClient = http, onCall: ((Call) -> Unit)? = null): JSONObject {
        val call = client.newCall(req.header("Authorization", "Bearer ${key.trim()}").build())
        onCall?.invoke(call)
        call.execute().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(body).getJSONObject("error").getString("message") }.getOrNull()
                throw ApiException(r.code, msg ?: "HTTP ${r.code}")
            }
            return JSONObject(body)
        }
    }

    /**
     * Pergunta à API quais modelos ela oferece (GET /models, padrão da OpenAI que Groq, Gemini e
     * outros seguem). Devolve só os nomes, em ordem alfabética.
     */
    fun listModels(base: String, key: String): List<String> {
        if (key.isBlank()) throw IOException(tr("falta a chave de API", "API key is missing"))
        val req = Request.Builder().url(url(base, "/models")).get()
        val json = send(req, key)
        val data = json.optJSONArray("data") ?: throw IOException(tr("a API não devolveu uma lista de modelos", "the API did not return a model list"))
        val ids = HashSet<String>()
        for (i in 0 until data.length()) {
            val id = data.optJSONObject(i)?.optString("id").orEmpty()
            // O Gemini devolve "models/gemini-..."; o nome para usar é o que vem depois da barra.
            ids.add(id.removePrefix("models/"))
        }
        return ids.filter { it.isNotBlank() }.sorted()
    }

    fun transcribe(wav: ByteArray): String {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", Prefs.sttModel.trim())
            .addFormDataPart("response_format", "json")
        Prefs.language.trim().takeIf { it.isNotEmpty() }?.let { form.addFormDataPart("language", it) }
        // Whisper treats the prompt as preceding text, which nudges it toward these spellings.
        Prefs.vocabulary.trim().takeIf { it.isNotEmpty() }?.let { form.addFormDataPart("prompt", it) }
        return send(Request.Builder().url(url(Prefs.apiBase, "/audio/transcriptions")).post(form.build()), Prefs.apiKey).optString("text").trim()
    }

    /** Teste da transcrição: manda 1 s de silêncio do mesmo jeito que o ditado manda. Só confere se a conta e o modelo respondem. */
    fun testTranscribe(): String {
        if (Prefs.apiKey.isBlank()) throw IOException(tr("falta a chave de API", "API key is missing"))
        val text = transcribe(Pcm.toWav(ShortArray(SAMPLE_RATE)))
        return if (text.isEmpty()) tr("A API respondeu (silêncio não gera texto).", "The API responded (silence produces no text).") else tr("A API respondeu.", "The API responded.")
    }

    /** Teste da limpeza: limpa uma frase de exemplo com a conta e o modelo configurados para a limpeza. */
    fun testCleanup(): String {
        if (Prefs.cleanupApiKey.isBlank()) throw IOException(tr("falta a chave de API da limpeza", "cleanup API key is missing"))
        val (out, model) = try {
            cleanupWith("é tipo assim eu queria saber se voce vai hoje na festa né")
        } catch (e: IOException) {
            // O texto cru do provedor vem em inglês e longo; a tela mostra a explicação.
            throw IOException(CleanupFallback.explain(e), e)
        }
        val selected = Prefs.cleanupModel.trim()
        val via = if (model.equals(selected, ignoreCase = true)) "" else tr(
            " (o modelo $selected está no limite; usei $model, o modelo reserva automático)",
            " (model $selected is at its limit; used $model, the automatic reserve model)",
        )
        return tr("Resposta: \"$out\"$via", "Reply: \"$out\"$via")
    }

    /** [handle] deixa o usuário pular a limpeza no meio (a chamada é cancelada na hora). */
    fun cleanup(
        text: String,
        handle: CleanupHandle? = null,
        contextBefore: String? = null,
        contextAfter: String? = null,
    ): String = cleanupWith(text, handle, contextBefore, contextAfter).first

    /**
     * A limpeza com modelo reserva: tenta o modelo escolhido e, se ele bater o limite ou estiver fora do
     * ar (e a opção estiver ligada), os próximos da lista. Devolve o texto e o modelo que respondeu.
     */
    fun cleanupWith(
        text: String,
        handle: CleanupHandle? = null,
        contextBefore: String? = null,
        contextAfter: String? = null,
    ): Pair<String, String> {
        val candidates = CleanupFallback.candidates(Prefs.cleanupModel.trim())
        var first: ApiException? = null
        for ((i, model) in candidates.withIndex()) {
            try {
                val out = cleanupOnce(text, handle, contextBefore, contextAfter, model)
                if (i > 0) Log.i(TAG, "limpeza funcionou com o modelo reserva $model (escolhido: ${Prefs.cleanupModel})")
                return out to model
            } catch (e: ApiException) {
                e.model = model
                if (!CleanupFallback.shouldTryNext(e.code)) throw e
                Log.w(TAG, "limpeza com o modelo $model falhou (HTTP ${e.code}); ${if (i + 1 < candidates.size) "tentando o próximo" else "sem mais modelos"}")
                CleanupFallback.noteFailure(model, e)
                if (first == null) first = e
            }
        }
        throw if (candidates.size > 1) AllModelsFailedException(candidates.size) else first!!
    }

    private fun cleanupOnce(
        text: String,
        handle: CleanupHandle?,
        contextBefore: String?,
        contextAfter: String?,
        model: String,
    ): String {
        var system = Prefs.cleanupPrompt.ifBlank { DEFAULT_CLEANUP_PROMPT }
        val before = contextBefore?.takeIf { it.isNotBlank() }?.takeLast(120)
        val after = contextAfter?.takeIf { it.isNotBlank() }?.take(60)
        if ((before != null || after != null) && "<context_before>" !in system) {
            system += "\n\nContexto do cursor: <context_before> e <context_after> mostram apenas um trecho do texto já presente na caixa antes/depois do cursor. " +
                "Nunca repita esse contexto na resposta. Se <context_before> terminar no meio de uma frase (após vírgula, dois-pontos, parêntese aberto ou palavra sem ponto final), " +
                "comece o texto em minúscula (exceto nomes próprios, marcas, siglas ou o pronome 'I' em inglês). Se <context_after> continuar a mesma frase, não feche com ponto final desnecessário."
        }
        Prefs.vocabulary.trim().takeIf { it.isNotEmpty() }?.let {
            system += "\n\nUse estas grafias para nomes e termos quando for isso que o falante quis dizer: $it"
        }
        val userMsg = buildString {
            if (before != null) append("<context_before>").append(before).append("</context_before>\n")
            append("<transcript>\n").append(text).append("\n</transcript>")
            if (after != null) append("\n<context_after>").append(after).append("</context_after>")
        }
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", userMsg)),
            )
        // gpt-oss models "think" before answering; cleanup doesn't need it and it costs latency.
        if ("gpt-oss" in model) payload.put("reasoning_effort", "low")
        val body = payload.toString().toRequestBody("application/json".toMediaType())
        val client = http.newBuilder()
            .connectTimeout(CLEANUP_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(cleanupTimeoutMs(text), TimeUnit.MILLISECONDS)
            .build()
        val out = send(Request.Builder().url(url(Prefs.cleanupBaseUrl, "/chat/completions")).post(body), Prefs.cleanupApiKey, client, handle?.let { it::attach })
            .getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        return out
            .replace(Regex("<context_before>.*?</context_before>", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("<context_after>.*?</context_after>", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("</?(?:transcript|context_before|context_after)>"), "")
            .trim()
    }
}

private const val TAG = "GodSpeak"

/** "Nice" das threads do modelo local: 0 é a da interface; abaixo de 10 elas continuam no grupo normal de CPU. */
private const val INFERENCE_PRIORITY = 6

private const val CLEANUP_CONNECT_TIMEOUT_MS = 4_000L
private const val CLEANUP_BASE_TIMEOUT_MS = 8_000L
private const val CLEANUP_MAX_TIMEOUT_MS = 20_000L

/** Liga o botão "pular limpeza" do balão à chamada de rede da limpeza que está em andamento. */
class CleanupHandle {
    @Volatile var skipped = false
        private set
    @Volatile private var call: Call? = null

    fun attach(c: Call) {
        call = c
        if (skipped) c.cancel()
    }

    fun skip() {
        skipped = true
        call?.cancel()
    }
}

/** Recording -> text, using whichever engine is selected, plus optional AI cleanup. */
object Pipeline {
    data class Output(val text: String, val note: String? = null, val aiUsedContext: Boolean = false)

    private val cloudReady get() = Prefs.apiKey.isNotBlank()
    private val cleanupReady get() = Prefs.cleanupApiKey.isNotBlank()

    /** A user-facing reason dictation can't start, or null when everything is set up. */
    fun readinessProblem(): String? = when {
        Prefs.engine == ENGINE_CLOUD && !cloudReady -> tr("Adicione uma chave de API no GodSpeak para usar o motor na nuvem", "Add an API key in GodSpeak to use the cloud engine")
        Prefs.engine == ENGINE_LOCAL && ModelStore.active() == null -> tr("Baixe um modelo de voz no GodSpeak primeiro", "Download a speech model in GodSpeak first")
        else -> null
    }

    /** Starts loading the on-device model so it is ready by the time the user stops talking. */
    fun warmUp() {
        // O modelo do filtro de silêncio é minúsculo; se ainda não foi baixado, baixa já (sem travar o modelo de voz).
        if (Prefs.vad && !SilenceFilter.ready) Thread { SilenceFilter.ensureModel() }.apply { isDaemon = true }.start()
        if (Prefs.engine == ENGINE_LOCAL) ModelStore.active()?.let { LocalTranscriber.ensureLoaded(it) }
    }

    /**
     * Transcreve [voice] (já sem os silêncios) com o motor [engine] ("local" usa [model], ou o modelo
     * escolhido nas configurações) e aplica os ajustes de texto locais. Sem limpeza com IA.
     */
    fun recognize(voice: ShortArray, engine: String = Prefs.engine, model: LocalModel? = null): String {
        val raw = if (engine == ENGINE_CLOUD) {
            CloudClient.transcribe(Pcm.toWav(voice))
        } else {
            val m = model ?: ModelStore.active() ?: throw IOException(tr("nenhum modelo de voz baixado", "no speech model downloaded"))
            LocalTranscriber.transcribe(m, Pcm.toFloats(voice))
        }
        return finish(tidy(raw))
    }

    /** Ajustes locais de texto (hesitações, números, vocabulário, regras) para um texto que veio de outro lugar. */
    fun polish(text: String) = finish(text)

    /** [pkg] é o app dono do campo de texto em foco; a limpeza pode ser limitada por app. */
    fun run(
        pcm: ShortArray,
        pkg: String? = null,
        handle: CleanupHandle = CleanupHandle(),
        contextBefore: String? = null,
        contextAfter: String? = null,
        onCleanupStart: () -> Unit = {},
    ): Output {
        val started = SystemClock.elapsedRealtime()
        val audio = "%.1f".format(pcm.size / SAMPLE_RATE.toFloat())
        // Filtro de silêncio: só a parte com fala vai para o modelo. Sem fala nenhuma, nem transcreve.
        val voice = if (Prefs.vad) SilenceFilter.trim(pcm) ?: pcm else pcm
        if (voice.isEmpty()) {
            Log.i(TAG, "tempo: áudio=${audio}s sem fala (filtro de silêncio), nada a transcrever")
            return Output("")
        }
        val text = recognize(voice)
        val transcribed = SystemClock.elapsedRealtime()
        val cleanHere = Prefs.cleanup && Prefs.cleanupAllowedIn(pkg)
        if (text.isEmpty() || !cleanHere || !cleanupReady) {
            Log.i(TAG, "tempo: áudio=${audio}s motor=${Prefs.engine} transcrição=${transcribed - started}ms limpeza=${if (Prefs.cleanup && !cleanHere) "pulada em $pkg" else "desligada"}")
            if (PerfLog.enabled) {
                PerfLog.log("limpeza", "NÃO rodou: refinar=${Prefs.cleanup} permitidoNoApp=$cleanHere chave=${cleanupReady} app=$pkg")
            }
            return Output(text)
        }
        onCleanupStart()
        val hasCtx = !contextBefore.isNullOrBlank() || !contextAfter.isNullOrBlank()
        return try {
            // Se a IA devolver vazio, tenta mais uma vez; se vier vazio de novo, usa a transcrição original.
            var cleaned = CloudClient.cleanup(text, handle, contextBefore, contextAfter)
            if (cleaned.isBlank() && !handle.skipped) {
                Log.w(TAG, "a IA devolveu texto vazio na limpeza, tentando de novo")
                cleaned = CloudClient.cleanup(text, handle, contextBefore, contextAfter)
                if (cleaned.isBlank()) Log.w(TAG, "a IA devolveu vazio de novo, usando a transcrição original")
            }
            if (cleaned.isBlank()) cleaned = text
            if (PerfLog.enabled) {
                PerfLog.log("limpeza", "modelo=${Prefs.cleanupModel} app=$pkg ctx=$hasCtx mudou=${cleaned != text} entrada=\"$text\" saida=\"$cleaned\"")
            }
            Log.i(TAG, "tempo: áudio=${audio}s motor=${Prefs.engine} transcrição=${transcribed - started}ms limpeza=${SystemClock.elapsedRealtime() - transcribed}ms")
            Output(finish(cleaned), aiUsedContext = hasCtx)
        } catch (e: Exception) {
            Log.w(TAG, "falha na limpeza com o modelo ${Prefs.cleanupModel}: ${e.message} (pulada pelo usuário=${handle.skipped})")
            when {
                // O usuário tocou no balão: ele sabe o que fez, entra o texto transcrito sem aviso.
                handle.skipped -> Output(text)
                e is InterruptedIOException -> Output(text, tr("A limpeza com IA demorou demais, usei o texto sem limpar", "AI cleanup took too long, used the uncleaned text"))
                else -> {
                    val why = CleanupFallback.explain(e)
                    Output(text, tr("Falha na limpeza com IA: $why. Usei o texto sem limpar", "AI cleanup failed: $why. Used the uncleaned text"))
                }
            }
        }
    }

    /** Local formatting applied to every transcript: digits for numbers, then the user's corrections. */
    private fun finish(text: String): String {
        var t = text
        if (Prefs.fillerOn) t = Fillers.remove(t, Fillers.parse(Prefs.fillerWords))
        if (Prefs.digits) t = Numbers.toDigits(t)
        if (Prefs.fuzzyOn) t = Vocab.apply(t, Vocab.parse(Prefs.vocabulary), Prefs.fuzzyLevel)
        return applyReplacements(t)
    }

    /**
     * Applies the user's "heard -> meant" rules: whole words or phrases, ignoring case. Runs on
     * every engine, so it also fixes words the on-device models have no way to learn.
     */
    fun applyReplacements(text: String, rules: String = Prefs.replacements): String {
        var out = text
        for (line in rules.lines()) {
            val parts = line.split("->", "=>", "=", limit = 2)
            if (parts.size != 2) continue
            val heard = parts[0].trim()
            val meant = parts[1].trim()
            if (heard.isEmpty()) continue
            val pattern = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(heard) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            out = pattern.replace(out, Regex.escapeReplacement(meant))
        }
        return out
    }

    /** Drops non-speech markers such as "[BLANK_AUDIO]" or "(music)" that Whisper emits on silence. */
    private fun tidy(s: String) =
        s.replace(Regex("\\[[^\\]]*]|\\([^)]*\\)"), " ").replace(Regex("\\s+"), " ").trim()
}
