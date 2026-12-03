package app.talktype

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext

enum class ModelKind { WHISPER, PARAKEET, CANARY, MOONSHINE, SENSEVOICE }

data class ModelFile(val remote: String, val local: String)

data class LocalModel(
    val id: String,
    val name: String,
    val blurb: String,
    val sizeMb: Int,
    val kind: ModelKind,
    val repo: String,
    val files: List<ModelFile>,
    /** Whisper language code; empty = auto-detect. */
    val language: String = "",
    /** Códigos dos idiomas que o modelo entende ("*" = todos os 99 do Whisper). */
    val langs: Set<String> = emptySet(),
    /** Taxa de erro (%) por idioma no FLEURS: WER, ou CER em japonês e chinês. Menor é melhor. */
    val errors: Map<String, Float> = emptyMap(),
    /** Velocidade em vezes o tempo real numa CPU de notebook (Ryzen 4750U). Só serve para comparar modelos. */
    val speed: Float = 0f,
    /** Estimativa (nossa, aproximada) da RAM usada com o modelo carregado. */
    val ramMb: Int = 0,
) {
    fun supports(lang: String) = "*" in langs || lang in langs

    /** Model name in the app language (the catalog stores the Portuguese one). */
    val title get() = if (AppLang.isPt) name else name.replace("(multilíngue)", "(multilingual)")

    /** Short description in the app language. */
    val description get() = if (AppLang.isPt) blurb else BLURBS_EN[id] ?: blurb

    /** Quantos idiomas o modelo entende (99 = todos os do Whisper). */
    fun langCount() = if ("*" in langs) 99 else langs.size
}

/** Idiomas oferecidos no filtro da lista de modelos. */
val FILTER_LANGUAGES
    get() = listOf(
        "pt" to tr("Português", "Portuguese"), "en" to tr("Inglês", "English"), "es" to tr("Espanhol", "Spanish"),
        "fr" to tr("Francês", "French"), "de" to tr("Alemão", "German"), "ja" to tr("Japonês", "Japanese"),
        "zh" to tr("Chinês", "Chinese"),
    )

private val BLURBS_EN = mapOf(
    "parakeet-ultra" to "A refined Parakeet v3: fewer errors in Portuguese, same size and speed. The most recommended.",
    "parakeet-v3" to "Fast and accurate, adds punctuation.",
    "whisper-tiny" to "Tiny and very fast, but not very accurate.",
    "whisper-base" to "Small, good for short dictations.",
    "whisper-small" to "A good balance between accuracy and speed.",
    "whisper-medium" to "More accurate, but slower and heavier.",
    "whisper-turbo" to "Almost as accurate as Large, much faster.",
    "whisper-large-v3" to "The highest accuracy, but the slowest and heaviest.",
    "parakeet-v2" to "The best accuracy in English, adds punctuation, very fast.",
    "whisper-base-en" to "Small download, good for short dictations in English.",
    "whisper-small-en" to "More accurate than Base in English, but slower.",
    "moonshine-tiny-en" to "Ultra fast and light.",
    "moonshine-base-en" to "Very fast, better than Tiny.",
    "sensevoice" to "Very fast in Chinese, Japanese and Korean.",
    "canary-180m-flash" to "Very fast in English, Spanish, German and French.",
)

private fun LocalModel.stats(speed: Float, ramMb: Int, langs: String, vararg errors: Pair<String, Float>) =
    copy(langs = langs.split(" ").toSet(), speed = speed, ramMb = ramMb, errors = errors.toMap())

private fun whisper(id: String, name: String, blurb: String, sizeMb: Int, variant: String, language: String) =
    LocalModel(
        id, name, blurb, sizeMb, ModelKind.WHISPER, "csukuangfj/sherpa-onnx-whisper-$variant",
        listOf(
            ModelFile("$variant-encoder.int8.onnx", "encoder.onnx"),
            ModelFile("$variant-decoder.int8.onnx", "decoder.onnx"),
            ModelFile("$variant-tokens.txt", "tokens.txt"),
        ),
        language,
    )

private fun parakeet(id: String, name: String, blurb: String, sizeMb: Int, version: String) =
    LocalModel(
        id, name, blurb, sizeMb, ModelKind.PARAKEET, "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-$version-int8",
        listOf(
            ModelFile("encoder.int8.onnx", "encoder.onnx"),
            ModelFile("decoder.int8.onnx", "decoder.onnx"),
            ModelFile("joiner.int8.onnx", "joiner.onnx"),
            ModelFile("tokens.txt", "tokens.txt"),
        ),
    )

private fun canary(id: String, name: String, blurb: String, sizeMb: Int) =
    LocalModel(
        id, name, blurb, sizeMb, ModelKind.CANARY, "csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8",
        listOf(
            ModelFile("encoder.int8.onnx", "encoder.onnx"),
            ModelFile("decoder.int8.onnx", "decoder.onnx"),
            ModelFile("tokens.txt", "tokens.txt"),
        ),
    )

private fun moonshine(id: String, name: String, blurb: String, sizeMb: Int, size: String) =
    LocalModel(
        id, name, blurb, sizeMb, ModelKind.MOONSHINE, "csukuangfj/sherpa-onnx-moonshine-$size-en-int8",
        listOf(
            ModelFile("preprocess.onnx", "preprocessor.onnx"),
            ModelFile("encode.int8.onnx", "encoder.onnx"),
            ModelFile("uncached_decode.int8.onnx", "uncached_decoder.onnx"),
            ModelFile("cached_decode.int8.onnx", "cached_decoder.onnx"),
            ModelFile("tokens.txt", "tokens.txt"),
        ),
        "en",
    )

private fun senseVoice(id: String, name: String, blurb: String, sizeMb: Int) =
    LocalModel(
        id, name, blurb, sizeMb, ModelKind.SENSEVOICE, "csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09",
        listOf(
            ModelFile("model.int8.onnx", "model.onnx"),
            ModelFile("tokens.txt", "tokens.txt"),
        ),
    )

/** Downloads and tracks the on-device speech models (stored in app-private storage). */
object ModelStore {
    val catalog = listOf(
        // Entendem português
        // Refinamento do v3 (mesma arquitetura, mesmos arquivos, mesmo tamanho): erra menos em português.
        // Só temos os erros de pt e en (o Handy não mostra os outros), então fora desses dois idiomas
        // ele não entra na escolha do recomendado.
        parakeet("parakeet-ultra", "Parakeet Ultra", "Versão refinada do Parakeet v3: erra menos em português, com o mesmo tamanho e a mesma velocidade. O mais recomendado.", 671, "ultra")
            .stats(13.3f, 1100, "bg hr cs da nl en et fi fr de el hu it lv lt mt pl pt ro sk sl es sv ru uk",
                "pt" to 4.16f, "en" to 4.26f),
        parakeet("parakeet-v3", "Parakeet v3", "Rápido e preciso, já coloca pontuação.", 671, "v3")
            .stats(13.7f, 1100, "bg hr cs da nl en et fi fr de el hu it lv lt mt pl pt ro sk sl es sv ru uk",
                "pt" to 4.96f, "en" to 4.83f, "es" to 3.65f, "fr" to 5.30f, "de" to 5.24f),
        whisper("whisper-tiny", "Whisper Tiny (multilíngue)", "Minúsculo e muito rápido, porém pouco preciso.", 104, "tiny", "")
            .stats(39.8f, 250, "*", "pt" to 24.07f, "en" to 13.84f, "es" to 18.95f, "fr" to 44.19f, "de" to 31.56f, "ja" to 39.38f, "zh" to 41.91f),
        whisper("whisper-base", "Whisper Base (multilíngue)", "Pequeno, bom para ditados curtos.", 161, "base", "")
            .stats(19.3f, 350, "*", "pt" to 13.91f, "en" to 9.88f, "es" to 11.15f, "fr" to 27.91f, "de" to 19.69f, "ja" to 25.28f, "zh" to 36.21f),
        whisper("whisper-small", "Whisper Small (multilíngue)", "Bom equilíbrio entre precisão e velocidade.", 375, "small", "")
            .stats(5.9f, 700, "*", "pt" to 7.65f, "en" to 6.51f, "es" to 5.92f, "fr" to 13.30f, "de" to 9.86f, "ja" to 12.81f, "zh" to 23.06f),
        whisper("whisper-medium", "Whisper Medium (multilíngue)", "Mais preciso, porém mais lento e pesado.", 946, "medium", "")
            .stats(1.9f, 1800, "*", "pt" to 5.07f, "en" to 4.64f, "es" to 3.80f, "fr" to 8.07f, "de" to 6.23f, "ja" to 7.35f, "zh" to 13.13f),
        whisper("whisper-turbo", "Whisper Turbo (multilíngue)", "Quase tão preciso quanto o Large, bem mais rápido.", 1037, "turbo", "")
            .stats(1.4f, 2200, "*", "pt" to 4.17f, "en" to 4.38f, "es" to 3.12f, "fr" to 5.51f, "de" to 4.54f, "ja" to 4.82f, "zh" to 8.50f),
        whisper("whisper-large-v3", "Whisper Large v3 (multilíngue)", "A maior precisão, porém o mais lento e o mais pesado.", 1776, "large-v3", "")
            .stats(1.0f, 3800, "*", "pt" to 3.88f, "en" to 4.03f, "es" to 2.70f, "fr" to 5.39f, "de" to 4.13f, "ja" to 4.81f, "zh" to 7.98f),
        // Só inglês
        parakeet("parakeet-v2", "Parakeet v2", "A melhor precisão em inglês, coloca pontuação, muito rápido.", 661, "v2")
            .stats(14.3f, 1100, "en", "en" to 4.11f),
        whisper("whisper-base-en", "Whisper Base", "Download pequeno, bom para ditados curtos em inglês.", 161, "base.en", "en")
            .stats(20.6f, 350, "en", "en" to 7.60f),
        whisper("whisper-small-en", "Whisper Small", "Mais preciso que o Base em inglês, porém mais lento.", 375, "small.en", "en")
            .stats(6.3f, 700, "en", "en" to 6.14f),
        moonshine("moonshine-tiny-en", "Moonshine Tiny", "Ultrarrápido e leve.", 124, "tiny")
            .stats(41.3f, 300, "en", "en" to 14.13f),
        moonshine("moonshine-base-en", "Moonshine Base", "Muito rápido, melhor que o Tiny.", 287, "base")
            .stats(23.5f, 600, "en", "en" to 12.25f),
        // Outros idiomas
        senseVoice("sensevoice", "SenseVoice", "Muito rápido em chinês, japonês e coreano.", 237)
            .stats(19.7f, 500, "zh en ja ko yue", "en" to 7.14f, "ja" to 7.63f, "zh" to 10.12f),
        canary("canary-180m-flash", "Canary 180M Flash", "Muito rápido em inglês, espanhol, alemão e francês.", 207)
            .stats(21.7f, 450, "en es de fr", "en" to 5.98f, "es" to 6.54f, "fr" to 8.53f, "de" to 7.33f),
    )

    /** id -> fraction downloaded (0..1) for in-flight downloads. */
    val progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val installed = MutableStateFlow<Set<String>>(emptySet())
    val lastError = MutableStateFlow<String?>(null)

    private lateinit var root: File
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()
    private val http = OkHttpClient()

    fun init(ctx: Context) {
        if (::root.isInitialized) return
        root = File(ctx.applicationContext.filesDir, "models")
        root.mkdirs()
        refresh()
    }

    fun byId(id: String) = catalog.firstOrNull { it.id == id }
    fun dir(m: LocalModel) = File(root, m.id)
    fun file(m: LocalModel, local: String): String = File(dir(m), local).absolutePath
    fun isInstalled(m: LocalModel) = File(dir(m), ".complete").exists()

    /** The model dictation should use: the selected one if installed, else any installed one. */
    fun active(): LocalModel? =
        byId(Prefs.localModel)?.takeIf { isInstalled(it) } ?: catalog.firstOrNull { isInstalled(it) }

    private fun refresh() {
        installed.value = catalog.filter { isInstalled(it) }.map { it.id }.toSet()
    }

    @Synchronized
    fun download(m: LocalModel) {
        if (jobs[m.id]?.isActive == true || isInstalled(m)) return
        lastError.value = null
        progress.update { it + (m.id to 0f) }
        jobs[m.id] = scope.launch {
            try {
                val total = m.sizeMb * 1_000_000L
                var done = 0L
                var lastShown = -1f
                dir(m).mkdirs()
                for (f in m.files) {
                    val url = "https://huggingface.co/${m.repo}/resolve/main/${f.remote}"
                    fetch(url, File(dir(m), f.local)) { n ->
                        done += n
                        // Atualiza a tela só a cada 0,5%: um update por bloco de 256 KB deixava a interface lenta.
                        val p = (done.toFloat() / total).coerceIn(0f, 0.99f)
                        if (p - lastShown >= 0.005f) {
                            lastShown = p
                            progress.update { it + (m.id to p) }
                        }
                    }
                }
                File(dir(m), ".complete").createNewFile()
                if (Prefs.localModel.isEmpty()) Prefs.localModel = m.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError.value = tr("Falha ao baixar ${m.title}: ${e.message}. Toque em Baixar para continuar.", "Download of ${m.title} failed: ${e.message}. Tap Download to continue.")
            } finally {
                progress.update { it - m.id }
                refresh()
            }
        }
    }

    @Synchronized
    fun cancel(m: LocalModel) {
        jobs.remove(m.id)?.cancel()
    }

    fun delete(m: LocalModel) {
        cancel(m)
        LocalTranscriber.unload()
        dir(m).deleteRecursively()
        refresh()
    }

    /** Downloads [url] to [dest], resuming a partial file if one exists. */
    private suspend fun fetch(url: String, dest: File, onBytes: (Long) -> Unit) {
        if (dest.exists()) {
            onBytes(dest.length())
            return
        }
        val part = File(dest.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        val req = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val append = r.code == 206
            if (!append) have = 0
            onBytes(have)
            FileOutputStream(part, append).use { out ->
                val src = r.body!!.byteStream()
                val buf = ByteArray(256 * 1024)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    onBytes(n.toLong())
                }
            }
        }
        if (!part.renameTo(dest)) throw IOException(tr("não foi possível salvar ${dest.name}", "could not save ${dest.name}"))
    }
}
