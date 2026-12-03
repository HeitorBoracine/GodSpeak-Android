package app.talktype

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Um ditado guardado. [id] é a hora em que foi feito (ms). [audio] é o nome do .m4a em
 * [History.audioDir], ou null se não há áudio. [saved] protege contra o limite e o prazo do histórico.
 * [source] diz de onde veio quando não foi ditado (nome do arquivo transcrito).
 */
data class HistoryEntry(
    val id: Long,
    val text: String,
    val saved: Boolean = false,
    val audio: String? = null,
    val source: String? = null,
)

/** Os ditados mais recentes, guardados no celular para nada se perder se a inserção falhar. */
object History {
    private const val TAG = "GodSpeak"
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private lateinit var file: File
    lateinit var audioDir: File
        private set
    val items = MutableStateFlow<List<HistoryEntry>>(emptyList())

    fun init(ctx: Context) {
        if (::file.isInitialized) return
        val base = ctx.applicationContext.filesDir
        file = File(base, "history.json")
        audioDir = File(base, "history-audio").apply { mkdirs() }
        items.value = runCatching { parse(file.readText()) }.getOrDefault(emptyList())
        enforce()
        // Áudios que sobraram sem entrada (por exemplo, o app fechou no meio da gravação do arquivo).
        val used = items.value.mapNotNull { it.audio }.toSet()
        audioDir.listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
    }

    /** Lê o formato novo (objetos) e o antigo (só textos). */
    private fun parse(raw: String): List<HistoryEntry> {
        val arr = JSONArray(raw)
        val now = System.currentTimeMillis()
        return List(arr.length()) { i ->
            val o = arr.opt(i)
            if (o is JSONObject) {
                HistoryEntry(
                    id = o.optLong("id", now - i * 1000L),
                    text = o.optString("text"),
                    saved = o.optBoolean("saved"),
                    audio = o.optString("audio").takeIf { it.isNotEmpty() },
                    source = o.optString("source").takeIf { it.isNotEmpty() },
                )
            } else {
                HistoryEntry(id = now - i * 1000L, text = arr.getString(i))
            }
        }
    }

    fun audioFile(e: HistoryEntry): File? = e.audio?.let { File(audioDir, it) }?.takeIf { it.exists() }

    private fun fileNameFor(id: Long) = "ditado-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(id)) + ".m4a"

    /** Guarda o ditado. Com [pcm] e a opção ligada, grava também o áudio (em segundo plano). */
    fun add(text: String, pcm: ShortArray? = null, source: String? = null) {
        var id = System.currentTimeMillis()
        val entry: HistoryEntry
        synchronized(this) {
            while (items.value.any { it.id == id }) id++
            entry = HistoryEntry(id, text, source = source)
            items.value = listOf(entry) + items.value
            enforce()
            save()
        }
        if (pcm == null || pcm.isEmpty() || Prefs.audioKeepDays == 0) return
        val name = fileNameFor(id)
        Thread {
            val out = File(audioDir, name)
            val ok = runCatching { AudioCodec.encodeM4a(pcm, out) }
                .onFailure { Log.w(TAG, "histórico: não consegui gravar o áudio: ${it.message}") }.isSuccess
            synchronized(this) {
                if (ok && items.value.any { it.id == id }) {
                    items.value = items.value.map { if (it.id == id) it.copy(audio = name) else it }
                    save()
                } else {
                    out.delete()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @Synchronized
    fun delete(id: Long) {
        items.value.firstOrNull { it.id == id }?.let { audioFile(it)?.delete() }
        items.value = items.value.filter { it.id != id }
        save()
    }

    /** Apaga tudo o que não está salvo (os salvos ficam). */
    @Synchronized
    fun clear() {
        items.value.filter { !it.saved }.forEach { audioFile(it)?.delete() }
        items.value = items.value.filter { it.saved }
        save()
    }

    @Synchronized
    fun toggleSaved(id: Long) {
        items.value = items.value.map { if (it.id == id) it.copy(saved = !it.saved) else it }
        save()
    }

    @Synchronized
    fun replaceText(id: Long, text: String) {
        items.value = items.value.map { if (it.id == id) it.copy(text = text) else it }
        save()
    }

    /**
     * Aplica o limite de itens e o prazo dos áudios. Os salvos não contam no limite e nunca são
     * apagados por ele; os mais antigos não salvos são descartados quando passa do limite.
     */
    @Synchronized
    fun enforce() {
        if (!::file.isInitialized) return
        val limit = Prefs.historyLimit.coerceAtLeast(1)
        val days = Prefs.audioKeepDays
        val cutoff = if (days > 0) System.currentTimeMillis() - days * DAY_MS else Long.MIN_VALUE
        var unsaved = 0
        val kept = ArrayList<HistoryEntry>()
        for (e in items.value) {
            if (!e.saved && ++unsaved > limit) {
                audioFile(e)?.delete()
                continue
            }
            val expired = !e.saved && e.audio != null && (days == 0 || (days > 0 && e.id < cutoff))
            if (expired) {
                audioFile(e)?.delete()
                kept.add(e.copy(audio = null))
            } else {
                kept.add(e)
            }
        }
        if (kept != items.value) {
            items.value = kept
            save()
        }
    }

    private fun save() {
        runCatching {
            val arr = JSONArray()
            for (e in items.value) {
                arr.put(
                    JSONObject().put("id", e.id).put("text", e.text).put("saved", e.saved)
                        .put("audio", e.audio ?: "").put("source", e.source ?: ""),
                )
            }
            file.writeText(arr.toString())
        }
    }
}
