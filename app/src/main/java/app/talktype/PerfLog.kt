package app.talktype

import android.content.Context
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Printer
import android.view.accessibility.AccessibilityEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro de desempenho para diagnóstico. Desligado por padrão (e sem custo quando desligado).
 * Ligado, guarda na memória as últimas linhas: quadros lentos, travadas da thread principal,
 * toques, rolagem, eventos de acessibilidade e quantas vezes cada parte da tela é redesenhada.
 */
object PerfLog {
    var enabled by mutableStateOf(false)
        private set
    var lineCount by mutableIntStateOf(0)
        private set

    private const val MAX_LINES = 4000
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    // Agregados que saem num resumo a cada 2 s.
    private val counters = HashMap<String, Int>()
    private var frames = 0
    private var slowFrames = 0
    private var worstFrameMs = 0f
    private var lastFlush = SystemClock.elapsedRealtime()
    private var pendingTop: String? = null

    fun setEnabled(ctx: Context?, on: Boolean) {
        if (on == enabled) return
        Prefs.perfLog = on
        if (!on) {
            log("fim", "registro desligado")
            enabled = false
            Looper.getMainLooper().setMessageLogging(null)
            return
        }
        enabled = true
        if (on) {
            synchronized(this) { counters.clear(); frames = 0; slowFrames = 0; worstFrameMs = 0f; lastFlush = SystemClock.elapsedRealtime() }
            installLooperWatch()
            log("início", "registro ligado")
            if (ctx != null) header(ctx)
        }
    }

    /** Chamado ao abrir o app: religa a vigia da thread principal se o registro ficou ligado. */
    fun restore() {
        if (Prefs.perfLog && !enabled) {
            enabled = true
            installLooperWatch()
        }
    }

    private fun header(ctx: Context) {
        val am = ctx.getSystemService(android.app.ActivityManager::class.java)
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        @Suppress("DEPRECATION")
        val rate = runCatching { ctx.getSystemService(android.view.WindowManager::class.java).defaultDisplay.refreshRate }.getOrNull()
        if (rate != null && rate > 20f) budgetMs = 1000f / rate
        val enabledServices = android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        log("aparelho", "${Build.MANUFACTURER} ${Build.MODEL} Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) tela=${rate}Hz RAM=${mi.totalMem / 1_000_000}MB livre=${mi.availMem / 1_000_000}MB baixaMemoria=${mi.lowMemory}")
        log("aparelho", "serviços de acessibilidade ativos: ${enabledServices.ifEmpty { "nenhum" }}")
        log("aparelho", "motor=${Prefs.engine} modelo=${Prefs.localModel} limpeza=${Prefs.cleanup}")
    }

    fun log(tag: String, msg: String) {
        if (!enabled) return
        synchronized(this) {
            lines.addLast("${fmt.format(Date())} [$tag] $msg")
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
    }

    fun dump(): String = synchronized(this) { lines.joinToString("\n") }

    fun clear() {
        synchronized(this) { lines.clear() }
        lineCount = 0
    }

    // ---- Thread principal: mensagens que demoram ----

    private var msgStart = 0L
    private var msgWhat = ""
    private val hexTag = Regex("(\\{[0-9a-f]+\\}|@[0-9a-f]+)")
    /** Por tipo de mensagem da thread principal: [quantidade, microssegundos totais]. */
    private val msgStats = HashMap<String, LongArray>()
    private val watch = Printer { line ->
        if (line.startsWith(">>>>>")) {
            msgStart = SystemClock.elapsedRealtimeNanos()
            msgWhat = line.removePrefix(">>>>> Dispatching to ")
        } else if (line.startsWith("<<<<<")) {
            val tookUs = (SystemClock.elapsedRealtimeNanos() - msgStart) / 1000
            val key = msgWhat.replace(hexTag, "").trim()
            synchronized(this) {
                val s = msgStats.getOrPut(key) { LongArray(2) }
                s[0]++
                s[1] += tookUs
            }
            if (tookUs >= 8000) log("thread principal", "${tookUs / 1000}ms parada em: $key")
        }
    }

    private fun installLooperWatch() = Looper.getMainLooper().setMessageLogging(watch)

    // ---- Quadros ----

    /** Orçamento de um quadro na taxa de atualização da tela (ms). */
    @Volatile private var budgetMs = 8.3f
    private var overBudget = 0

    fun frame(tag: String, totalMs: Float, input: Float, anim: Float, layout: Float, draw: Float, sync: Float, gpuCmd: Float, swap: Float, unknown: Float) {
        if (!enabled) return
        synchronized(this) {
            frames++
            if (totalMs > worstFrameMs) worstFrameMs = totalMs
            if (totalMs >= 14f) slowFrames++
            if (totalMs > budgetMs * 1.2f) overBudget++
        }
        if (totalMs >= 14f) {
            log(
                "quadro lento $tag",
                "total=%.1fms entrada=%.1f animação=%.1f medir/layout=%.1f desenho=%.1f sync=%.1f comandosGPU=%.1f troca=%.1f espera=%.1f".format(
                    Locale.US, totalMs, input, anim, layout, draw, sync, gpuCmd, swap, unknown,
                ),
            )
        }
        maybeFlush()
    }

    // ---- Redesenhos (recomposição) ----

    fun recomposed(name: String) {
        if (!enabled) return
        synchronized(this) { counters.merge("redesenho:$name", 1, Int::plus) }
    }

    // ---- Acessibilidade ----

    fun accessibilityEvent(event: AccessibilityEvent?, tookMs: Long) {
        if (!enabled || event == null) return
        val key = "evento:${event.packageName}:${AccessibilityEvent.eventTypeToString(event.eventType)}"
        synchronized(this) { counters.merge(key, 1, Int::plus) }
        if (tookMs >= 8) log("acessibilidade", "evento ${AccessibilityEvent.eventTypeToString(event.eventType)} de ${event.packageName} levou ${tookMs}ms")
        maybeFlush()
    }

    fun slow(what: String, tookMs: Long, minMs: Long = 4) {
        if (tookMs >= minMs) log("lento", "$what levou ${tookMs}ms")
    }

    private fun maybeFlush() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFlush < 2000) return
        val text: String
        synchronized(this) {
            if (now - lastFlush < 2000) return
            lastFlush = now
            if (frames == 0 && counters.isEmpty()) return
            val rt = Runtime.getRuntime()
            val heap = (rt.totalMemory() - rt.freeMemory()) / 1_000_000
            val top = msgStats.entries.sortedByDescending { it.value[1] }.take(6)
                .joinToString(" | ") { "${it.key} ${it.value[0]}x ${it.value[1] / 1000}ms" }
            msgStats.clear()
            if (top.isNotEmpty()) pendingTop = top
            text = "quadros=$frames acimaDoOrçamento(${"%.1f".format(Locale.US, budgetMs)}ms)=$overBudget lentos(14ms+)=$slowFrames pior=%.1fms heap=${heap}MB ".format(Locale.US, worstFrameMs) +
                counters.entries.sortedByDescending { it.value }.joinToString(" ") { "${it.key}=${it.value}" }
            frames = 0; slowFrames = 0; worstFrameMs = 0f; overBudget = 0; counters.clear()
        }
        log("resumo 2s", text)
        pendingTop?.let { log("thread principal 2s", it) }
        pendingTop = null
        lineCount = synchronized(this) { lines.size }
    }

    fun refreshCount() {
        lineCount = synchronized(this) { lines.size }
    }
}
