package app.talktype

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Tira da gravação os trechos sem fala antes de transcrever (VAD, detector de voz Silero do
 * sherpa-onnx). O modelo é pequeno (uns 0,6 MB) e baixado na primeira vez; sem ele, ou se algo
 * falhar, a gravação segue inteira como antes.
 */
object SilenceFilter {
    private const val URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
    private const val MIN_MODEL_BYTES = 100_000L
    private const val WINDOW = 512
    private const val TAG = "GodSpeak"

    private lateinit var file: File
    private val http = OkHttpClient()

    fun init(ctx: Context) {
        if (::file.isInitialized) return
        val dir = File(ctx.applicationContext.filesDir, "vad").apply { mkdirs() }
        file = File(dir, "silero_vad.onnx")
    }

    val ready get() = ::file.isInitialized && file.length() > MIN_MODEL_BYTES

    /** Baixa o modelo se ainda não existe. Bloqueia, então chame fora da thread principal. */
    @Synchronized
    fun ensureModel(): Boolean {
        if (!::file.isInitialized) return false
        if (ready) return true
        return runCatching {
            val part = File(file.path + ".part")
            http.newCall(Request.Builder().url(URL).build()).execute().use { r ->
                if (!r.isSuccessful) error("HTTP ${r.code}")
                r.body!!.byteStream().use { input -> part.outputStream().use { input.copyTo(it) } }
            }
            part.renameTo(file) && ready
        }.onFailure { Log.w(TAG, "VAD: não consegui baixar o modelo: ${it.message}") }.getOrDefault(false)
    }

    /**
     * Devolve só o que tem fala, com folga antes e depois de cada trecho para não cortar o começo
     * ou o fim das palavras. Pausas curtas ficam como estão (ajudam na pontuação); pausas longas
     * viram um silêncio curto. Resultado vazio = não há fala. null = o filtro não está disponível.
     */
    fun trim(pcm: ShortArray): ShortArray? {
        if (!ready) return null
        return try {
            val config = VadModelConfig().apply {
                sileroVadModelConfig = SileroVadModelConfig().apply {
                    model = file.absolutePath
                    threshold = 0.4f
                    minSilenceDuration = 0.3f
                    minSpeechDuration = 0.1f
                    windowSize = WINDOW
                    maxSpeechDuration = 30f
                }
                sampleRate = SAMPLE_RATE
                numThreads = 1
                provider = "cpu"
                debug = false
            }
            val vad = Vad(null, config)
            val spans = ArrayList<IntArray>()
            try {
                fun drain() {
                    while (!vad.empty()) {
                        val s = vad.front()
                        spans.add(intArrayOf(s.start, s.start + s.samples.size))
                        vad.pop()
                    }
                }
                val buf = FloatArray(WINDOW)
                var pos = 0
                while (pos + WINDOW <= pcm.size) {
                    for (i in 0 until WINDOW) buf[i] = pcm[pos + i] / 32768f
                    vad.acceptWaveform(buf)
                    drain()
                    pos += WINDOW
                }
                vad.flush()
                drain()
            } finally {
                vad.release()
            }
            val out = assemble(pcm, spans)
            Log.i(TAG, "VAD: ${pcm.size / SAMPLE_RATE.toFloat()}s -> ${out.size / SAMPLE_RATE.toFloat()}s em ${spans.size} trechos")
            out
        } catch (e: Throwable) {
            Log.w(TAG, "VAD falhou, usando a gravação inteira: ${e.message}")
            null
        }
    }

    private fun assemble(pcm: ShortArray, spans: List<IntArray>): ShortArray {
        if (spans.isEmpty()) return ShortArray(0)
        val before = SAMPLE_RATE * 25 / 100
        val after = SAMPLE_RATE * 35 / 100
        val bridge = SAMPLE_RATE * 6 / 10
        val padded = spans.sortedBy { it[0] }.map { intArrayOf(maxOf(0, it[0] - before), minOf(pcm.size, it[1] + after)) }
        val merged = ArrayList<IntArray>()
        for (s in padded) {
            val last = merged.lastOrNull()
            if (last != null && s[0] - last[1] <= bridge) last[1] = maxOf(last[1], s[1]) else merged.add(s)
        }
        val gap = SAMPLE_RATE / 4
        val out = ShortArray(merged.sumOf { it[1] - it[0] } + gap * (merged.size - 1))
        var o = 0
        for ((i, s) in merged.withIndex()) {
            if (i > 0) o += gap // já é zero
            pcm.copyInto(out, o, s[0], s[1])
            o += s[1] - s[0]
        }
        return out
    }
}
