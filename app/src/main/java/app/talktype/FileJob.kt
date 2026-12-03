package app.talktype

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

enum class FileStage { DECODING, TRANSCRIBING, CLEANING, DONE, FAILED }

/** [text] é o texto até agora (e o final, quando [stage] é DONE). [note] é um aviso (ex.: pedaços sem limpeza). */
data class FileJobState(
    val name: String,
    val stage: FileStage,
    val progress: Float = 0f,
    val text: String = "",
    val error: String? = null,
    val note: String? = null,
)

/**
 * Transcreve um arquivo de áudio ou vídeo (o que o usuário compartilha com o app): decodifica para
 * PCM num arquivo temporário, passa por partes pelo motor escolhido (local ou nuvem) e, se o usuário
 * quiser, limpa o texto com a IA em blocos. Roda no processo do app, então continua com a tela fechada.
 */
object FileJob {
    private const val TAG = "GodSpeak"
    private const val LOCAL_WINDOW_S = 60
    private const val CLOUD_WINDOW_S = 300
    private const val CLEAN_BLOCK_CHARS = 1800

    val state = MutableStateFlow<FileJobState?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var job: Job? = null

    val running get() = job?.isActive == true

    /** false se já existe uma transcrição de arquivo em andamento. */
    fun start(ctx: Context, uri: Uri, name: String, clean: Boolean): Boolean {
        if (running) return false
        val app = ctx.applicationContext
        state.value = FileJobState(name, FileStage.DECODING)
        job = scope.launch { execute(app, uri, name, clean) }
        return true
    }

    fun cancel() {
        job?.cancel()
        job = null
        state.value = null
    }

    /** Fecha o resultado na tela. */
    fun dismiss() {
        if (!running) state.value = null
    }

    private suspend fun execute(app: Context, uri: Uri, name: String, clean: Boolean) {
        val me = currentCoroutineContext()[Job]
        val wake = app.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "godspeak:file").apply { setReferenceCounted(false); acquire(3 * 60 * 60 * 1000L) }
        val tmp = File(app.cacheDir, "filejob.pcm")
        try {
            val cloud = Prefs.engine == ENGINE_CLOUD
            val model = if (cloud) null else ModelStore.active()
            Pipeline.readinessProblem()?.let { throw IOException(it) }
            val cleaning = clean && Prefs.cleanupApiKey.isNotBlank()
            val tail = if (cleaning) 0.9f else 1f

            // 1. Decodificar (rápido): vira PCM 16 kHz mono num arquivo temporário.
            withContext(Dispatchers.IO) {
                AudioCodec.decodeToFile(app, uri, tmp, cancelled = { me?.isActive == false }) { p ->
                    state.value = FileJobState(name, FileStage.DECODING, p * 0.1f)
                }
            }
            val pcm = PcmFile(tmp)
            if (pcm.size < SAMPLE_RATE / 4) throw IOException(tr("o áudio é curto demais ou está vazio", "the audio is too short or empty"))

            // 2. Transcrever por partes, cortando nos momentos mais calmos.
            val window = (if (cloud) CLOUD_WINDOW_S else LOCAL_WINDOW_S) * SAMPLE_RATE
            val text = StringBuilder()
            var pos = 0L
            while (pos < pcm.size) {
                me?.ensureActive()
                val remaining = pcm.size - pos
                var chunk = pcm.read(pos, minOf(window.toLong(), remaining).toInt())
                if (remaining > window) chunk = chunk.copyOf(quietCut(chunk))
                val voice = if (Prefs.vad) SilenceFilter.trim(chunk) ?: chunk else chunk
                if (voice.isNotEmpty()) {
                    val part = retrying { Pipeline.recognize(voice, Prefs.engine, model) }
                    if (part.isNotBlank()) {
                        if (text.isNotEmpty()) text.append(if (text.last() in ".!?…") "\n\n" else " ")
                        text.append(part)
                    }
                }
                pos += chunk.size
                state.value = FileJobState(name, FileStage.TRANSCRIBING, 0.1f + (tail - 0.1f) * pos / pcm.size, text.toString())
            }
            var result = text.toString().trim()
            if (result.isEmpty()) throw IOException(tr("não encontrei fala no arquivo", "no speech found in the file"))

            // 3. Limpeza com IA, em blocos (um texto de uma hora não cabe numa resposta só).
            var note: String? = null
            if (cleaning) {
                val blocks = FileText.blocks(result, CLEAN_BLOCK_CHARS)
                val out = ArrayList<String>()
                var failed = 0
                for ((i, block) in blocks.withIndex()) {
                    me?.ensureActive()
                    state.value = FileJobState(name, FileStage.CLEANING, 0.9f + 0.1f * i / blocks.size, result)
                    val cleaned = try {
                        retrying { CloudClient.cleanup(block) }.ifBlank { block }
                    } catch (e: IOException) {
                        Log.w(TAG, "arquivo: limpeza falhou num bloco: ${e.message}")
                        failed++
                        block
                    }
                    out.add(cleaned.split(Regex("\n\\s*\n")).joinToString("\n\n") { Pipeline.polish(it) })
                }
                result = out.joinToString("\n\n")
                if (failed > 0) note = tr("A limpeza com IA falhou em $failed de ${blocks.size} blocos; esses ficaram sem limpar.", "AI cleanup failed on $failed of ${blocks.size} blocks; those were left uncleaned.")
            }
            History.add(result, source = name)
            state.value = FileJobState(name, FileStage.DONE, 1f, result, note = note)
        } catch (e: CancellationException) {
            throw e
        } catch (e: CancelledException) {
            state.value = null
        } catch (e: Exception) {
            Log.w(TAG, "arquivo: falhou: ${e.message}")
            state.value = FileJobState(name, FileStage.FAILED, error = e.message ?: e.javaClass.simpleName)
        } finally {
            tmp.delete()
            runCatching { if (wake.isHeld) wake.release() }
            val minutes = Prefs.unloadMinutes
            if (Prefs.engine == ENGINE_LOCAL && minutes >= 0) {
                Handler(Looper.getMainLooper()).postDelayed({ LocalTranscriber.unload() }, minutes * 60_000L)
            }
        }
    }

    /** Cortes em momentos de pouca energia (entre palavras), nos últimos segundos da janela. */
    private fun quietCut(chunk: ShortArray, searchSeconds: Int = 8): Int {
        val frame = SAMPLE_RATE / 10
        val from = (chunk.size - searchSeconds * SAMPLE_RATE).coerceAtLeast(0)
        var best = chunk.size - frame
        var bestEnergy = Long.MAX_VALUE
        var i = from
        while (i + frame <= chunk.size) {
            var e = 0L
            for (j in i until i + frame) e += chunk[j].toLong() * chunk[j]
            if (e < bestEnergy) {
                bestEnergy = e
                best = i
            }
            i += frame
        }
        return (best + frame / 2).coerceIn(1, chunk.size)
    }

    /** Limite de pedidos por minuto das contas gratuitas: espera e tenta de novo, até 3 vezes. */
    private suspend fun <T> retrying(block: () -> T): T {
        var tries = 0
        while (true) {
            try {
                return withContext(Dispatchers.Default) { block() }
            } catch (e: IOException) {
                val m = e.message.orEmpty().lowercase()
                if (tries++ < 3 && ("rate" in m || "429" in m || "limit" in m)) delay(20_000) else throw e
            }
        }
    }
}

/** Divisão de textos longos em blocos para mandar à limpeza. */
object FileText {
    /** Agrupa parágrafos em blocos de até cerca de [max] caracteres; parágrafos enormes são cortados em frases. */
    fun blocks(text: String, max: Int): List<String> {
        val pieces = ArrayList<String>()
        for (p in text.split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }) {
            if (p.length <= max * 3 / 2) {
                pieces.add(p)
            } else {
                var cur = StringBuilder()
                for (s in p.split(Regex("(?<=[.!?…])\\s+"))) {
                    if (cur.isNotEmpty() && cur.length + s.length > max) {
                        pieces.add(cur.toString())
                        cur = StringBuilder()
                    }
                    if (cur.isNotEmpty()) cur.append(' ')
                    cur.append(s)
                }
                if (cur.isNotEmpty()) pieces.add(cur.toString())
            }
        }
        val out = ArrayList<String>()
        var cur = StringBuilder()
        for (p in pieces) {
            if (cur.isNotEmpty() && cur.length + p.length > max) {
                out.add(cur.toString())
                cur = StringBuilder()
            }
            if (cur.isNotEmpty()) cur.append("\n\n")
            cur.append(p)
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }
}
