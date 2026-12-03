package app.talktype

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowInsetsAnimation
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private const val MAX_RECORDING_SECONDS = 600
private const val NOTIFICATION_ID = 1
private const val TAG = "GodSpeak"
private const val CHANNEL_ID = "recording"


/**
 * Quanto o dedo precisa ficar no botão para começar a gravar como "segurar". Mais curto que isso confunde o
 * começo de um arrasto com segurar; 300 ms é o valor original, que nunca atrapalhou o arrasto.
 * Se for só um toque um pouco mais lento, soltar antes de [QUICK_TAP_MS] vale como toque: a gravação continua.
 */
private const val HOLD_TO_TALK_DELAY_MS = 300L
private const val QUICK_TAP_MS = 350L
/** Nesse tempo depois de tocar, mexer o dedo cancela a gravação do "segurar" e vira arrasto do botão. */
private const val HOLD_TO_DRAG_MS = 1500L
/** Ao soltar o dedo (segurar para ditar), espera isso antes de trocar para o giro de "transcrevendo". */
private const val RELEASE_VISUAL_DELAY_MS = 200L
/** Tempo mínimo entre mostrar a animação de transcrição e fechar o microfone, para o primeiro quadro desenhar. */
private const val FIRST_FRAME_MS = 40L
/** Depois que o usuário para de editar por este tempo, comparamos o texto com o que foi inserido. */
private const val LEARN_QUIET_MS = 4_000L
/** Quanto tempo depois do último evento de edição ainda vale aprender com o campo. */
private const val LEARN_WINDOW_MS = 3 * 60_000L
/** Segurar o balão por este tempo enquanto grava ou transcreve cancela tudo. */
private const val HOLD_TO_CANCEL_MS = 600L
/** Distância do centro da engrenagem (linha de baixo dos alvos) até a borda inferior da tela. */
private const val TARGETS_BOTTOM_DP = 120
/** Distância horizontal do centro da tela até o centro da lixeira (e da nuvem, do outro lado). */
private const val TARGETS_SIDE_DP = 76
/** Quanto a engrenagem fica abaixo da lixeira e do alvo de trocar o motor (o "triângulo" dos três alvos). */
private const val SETTINGS_DROP_DP = 98
/** How long the bubble must rest on the trash (lid open) before the timer buttons appear. */
private const val ORBIT_DELAY_MS = 260L

/**
 * Draws the floating mic bubble over other apps and types the dictated text into the focused field.
 * It is an accessibility service because that is the only way to insert text into another app
 * without replacing the user's keyboard.
 */
class DictationService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val recorder = AudioRecorder()
    private lateinit var wm: WindowManager
    private lateinit var lp: WindowManager.LayoutParams
    private var bubble: BubbleView? = null
    /** Bumped when a dictation is cancelled so its late result is ignored. */
    private var generation = 0
    /** Limpeza com IA em andamento do ditado atual; o toque no balão azul chama skip(). */
    private var cleanupHandle: CleanupHandle? = null

    // Learning from edits: the field we inserted into and what we put there.
    private var learnPkg: String? = null
    private var learnSnapshot = ""
    private var learnExpiresAt = 0L
    private val evaluateLearning = Runnable { runLearning() }
    private var refreshPending = false
    private var lastWindowCheckMs = 0L
    private var dragging = false
    private var lastVisibility = ""
    private var lastField: AccessibilityNodeInfo? = null
    private data class FieldContext(val before: String, val after: String)

    /** App dono do campo de texto no início do ditado (para a limpeza por app). */
    private var dictationPkg: String? = null
    /** Trecho ao redor do cursor capturado no início do ditado (para integração com o texto existente). */
    private var dictationCtx: FieldContext? = null
    private var lastEventPackage = ""
    private var trash: TrashView? = null
    private var engineTarget: EngineView? = null
    private var settingsTarget: SettingsView? = null
    private lateinit var settingsLp: WindowManager.LayoutParams
    private var orbit: OrbitView? = null
    private lateinit var orbitLp: WindowManager.LayoutParams
    private var orbitShown = false
    private var orbitPending = false
    private val showOrbit = Runnable {
        orbitPending = false
        orbitShown = true
        orbit?.let { it.visibility = View.VISIBLE; it.setShown(true) }
    }
    private val expireHide = Runnable { updateVisibility() }
    private lateinit var engineLp: WindowManager.LayoutParams
    private lateinit var trashLp: WindowManager.LayoutParams
    /** Balão ocultado pela lixeira: volta quando um campo de texto recebe foco de novo. */
    private var suppressed = false
    /** A animação de ocultar está rodando; a posição do balão não pode ser mexida. */
    private var animating = false
    /** Se o balão deve estar visível agora (alvo da animação de entrada e saída). */
    private var bubbleShown = false
    // Durante o arrasto a checagem de janelas (IPC pesado) é adiada: cada movimento do balão gera
    // eventos de acessibilidade e, se cada um disparasse a checagem, ela atrasaria o próprio toque.
    // Ao soltar, uma checagem é agendada para pôr tudo em dia.
    private val refresh = Runnable {
        refreshPending = false
        if (!dragging) timedUpdate("atualizar balão (refresh)")
    }
    private val settle = Runnable { if (!dragging) timedUpdate("atualizar balão (settle)") }

    private fun timedUpdate(what: String) {
        if (!PerfLog.enabled) {
            updateVisibility()
            return
        }
        val t0 = SystemClock.elapsedRealtime()
        updateVisibility()
        PerfLog.slow(what, SystemClock.elapsedRealtime() - t0)
    }
    private val unloadModel = Runnable { scope.launch(Dispatchers.Default) { LocalTranscriber.unload() } }

    /** Quando tirar o modelo de voz da memória depois de ditar, conforme as configurações (nunca, na hora ou em N minutos). */
    private fun scheduleUnload() {
        handler.removeCallbacks(unloadModel)
        val minutes = Prefs.unloadMinutes
        when {
            minutes < 0 -> {}
            minutes == 0 -> handler.post(unloadModel)
            else -> handler.postDelayed(unloadModel, minutes * 60_000L)
        }
    }

    override fun onServiceConnected() {
        Prefs.init(this)
        ModelStore.init(this)
        SilenceFilter.init(this)
        History.init(this)
        wm = getSystemService(WindowManager::class.java)
        addBubble()
        updateVisibility()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!PerfLog.enabled) {
            handleEvent(event)
            return
        }
        val t0 = SystemClock.elapsedRealtime()
        handleEvent(event)
        PerfLog.accessibilityEvent(event, SystemClock.elapsedRealtime() - t0)
    }

    private fun handleEvent(event: AccessibilityEvent?) {
        // O serviço roda no mesmo processo e na mesma thread principal da tela de configurações do
        // app. Consultar a própria janela (event.source, rootInActiveWindow) a partir daqui faz a
        // thread esperar por ela mesma até estourar o tempo limite, e é isso que deixava o app
        // lento e travado. Por isso eventos do próprio app não são consultados.
        val pkg = event?.packageName?.toString()
        if (pkg != null) lastEventPackage = pkg
        if (learnPkg != null && pkg == learnPkg &&
            (event?.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED || event?.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED)
        ) {
            // The user is typing in the field we dictated into: look at it once they pause.
            learnExpiresAt = SystemClock.elapsedRealtime() + LEARN_WINDOW_MS
            handler.removeCallbacks(evaluateLearning)
            handler.postDelayed(evaluateLearning, LEARN_QUIET_MS)
        }
        if (event?.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            if (suppressed && !animating) suppressed = false
            if (event.source?.isEditable == true) backHideUntil = 0L
        }
        if (event != null && pkg != packageName &&
            (event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED || event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED)
        ) {
            event.source?.takeIf { it.isEditable }?.let { lastField = it }
        }
        if (dragging) return
        // The keyboard window can show up in the window list a beat after the last event about it,
        // so look again once things have settled.
        handler.removeCallbacks(settle)
        // Detecção como no original: confere de novo 700 ms depois do último evento e junta rajadas
        // de eventos em uma checagem a cada 100 ms.
        handler.postDelayed(settle, 700L)
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            // Mudança nas janelas (ex.: teclado começando a descer): checa na hora, sem esperar
            // agrupamento nem ficar preso atrás de um evento anterior de 30 ms.
            val now = SystemClock.elapsedRealtime()
            handler.removeCallbacks(refresh)
            val minGap = if (bubbleShown) 8L else 16L
            if (now - lastWindowCheckMs >= minGap) {
                refreshPending = false
                lastWindowCheckMs = now
                timedUpdate("atualizar balão (janelas)")
            } else {
                refreshPending = true
                handler.postDelayed(refresh, minGap)
            }
            return
        }
        if (refreshPending) return
        refreshPending = true
        handler.postDelayed(refresh, 30L)
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        // Quando o teclado está aberto e o usuário usa Voltar (gesto, botão voltar ou seta ˅ na barra),
        // o KEYCODE_BACK chega no instante zero — ~100 ms antes de o Android avisar sobre as janelas.
        // Nunca consumimos o evento (sempre devolvemos false).
        if (event?.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            val view = bubble
            if (view != null && bubbleShown && !dragging && view.state == BubbleView.State.IDLE && !Prefs.bubbleAlways) {
                imeHiding = true
                backHideUntil = SystemClock.elapsedRealtime() + 360L
                PerfLog.log("balão", "tecla voltar: ocultando no 1º instante")
                Log.i(TAG, "balão: tecla voltar -> ocultando imediatamente")
                animateVisibility(view, false)
                handler.removeCallbacks(settle)
                handler.postDelayed(settle, 380L)
            }
        }
        return false
    }

    override fun onInterrupt() {}

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLang.refresh()
        placeBubble()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        finishPending = null
        if (recorder.isRecording) recorder.stop()
        endAudioSession()
        scope.cancel()
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        trash?.let { runCatching { wm.removeView(it) } }
        trash = null
        engineTarget?.let { runCatching { wm.removeView(it) } }
        engineTarget = null
        settingsTarget?.let { runCatching { wm.removeView(it) } }
        settingsTarget = null
        orbit?.let { runCatching { wm.removeView(it) } }
        orbit = null
        LocalTranscriber.unload()
        super.onDestroy()
    }

    // ---- Bubble ----

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val size = dp(60)
        lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        placeBubble()

        val view = BubbleView(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            view.setOnApplyWindowInsetsListener { v, insets ->
                val imeVis = insets.isVisible(WindowInsets.Type.ime())
                if (imeVis) imeInsetsEverTrue = true
                if (imeInsetsEverTrue && !imeVis && bubbleShown && !dragging) {
                    imeHiding = true
                    if (view.state == BubbleView.State.IDLE && !Prefs.bubbleAlways) {
                        PerfLog.log("balão", "insets: teclado fechando -> ocultando agora")
                        animateVisibility(view, false)
                    }
                }
                v.onApplyWindowInsets(insets)
            }
            view.setWindowInsetsAnimationCallback(object : WindowInsetsAnimation.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                override fun onStart(animation: WindowInsetsAnimation, bounds: WindowInsetsAnimation.Bounds): WindowInsetsAnimation.Bounds {
                    if ((animation.typeMask and WindowInsets.Type.ime()) != 0) {
                        val imeVis = view.rootWindowInsets?.isVisible(WindowInsets.Type.ime())
                        if (imeVis == true) imeInsetsEverTrue = true
                        if (imeVis == false && bubbleShown && !dragging && view.state == BubbleView.State.IDLE && !Prefs.bubbleAlways) {
                            imeHiding = true
                            PerfLog.log("balão", "animação IME: fechando -> ocultando agora")
                            animateVisibility(view, false)
                        }
                    }
                    return bounds
                }

                override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<WindowInsetsAnimation>): WindowInsets = insets
            })
        }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var longPressed = false
        var holding = false
        var downTime = 0L
        var overTrash = false
        var overEngine = false
        var overSettings = false
        val longPress = Runnable {
            if (Prefs.holdToTalk) {
                // Segurar para ditar: grava enquanto o dedo estiver no balão.
                if (view.state == BubbleView.State.IDLE) {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    startDictation()
                    if (view.state == BubbleView.State.RECORDING) {
                        longPressed = true
                        holding = true
                    }
                }
            } else {
                longPressed = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPress()
            }
        }
        val cancelHold = Runnable {
            if (view.state != BubbleView.State.IDLE) {
                longPressed = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                cancelDictation()
            }
        }
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    downTime = SystemClock.uptimeMillis()
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                    longPressed = false
                    holding = false
                    overTrash = false
                    overEngine = false
                    overSettings = false
                    if (view.state != BubbleView.State.IDLE) {
                        // Gravando ou transcrevendo: segurar cancela, tocar continua como antes.
                        handler.postDelayed(cancelHold, HOLD_TO_CANCEL_MS)
                    } else {
                        val delay = if (Prefs.holdToTalk) HOLD_TO_TALK_DELAY_MS else ViewConfiguration.getLongPressTimeout().toLong()
                        handler.postDelayed(longPress, delay)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    // Parou um instante antes de arrastar e a gravação começou? Se o dedo se mexe logo em seguida,
                    // era um arrasto: descarta a gravação sem avisar e deixa o botão seguir o dedo.
                    if (holding && SystemClock.uptimeMillis() - downTime < HOLD_TO_DRAG_MS &&
                        (abs(e.rawX - downX) > slop * 3 / 2 || abs(e.rawY - downY) > slop * 3 / 2)
                    ) {
                        holding = false
                        longPressed = false
                        discardForDrag()
                    }
                    if (!holding) {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    // Metade do limite padrão do Android: o balão começa a seguir o dedo quase de imediato.
                    if (!dragging && (abs(dx) > slop / 2 || abs(dy) > slop / 2)) {
                        dragging = true
                        dragScreen = realScreenSize()
                        handler.removeCallbacks(longPress)
                        handler.removeCallbacks(cancelHold)
                        showTargets()
                    }
                    if (dragging) {
                        lp.x = startX + dx.toInt()
                        lp.y = startY + dy.toInt()
                        clampToScreen()
                        wm.updateViewLayout(view, lp)
                        var changed = false
                        if (Prefs.trashHide) {
                            val over = isOverTrash()
                            if (over != overTrash) {
                                overTrash = over
                                trash?.active = over
                                changed = true
                            }
                            // Timer buttons appear once the lid has finished opening and stay while the bubble is near.
                            if (over && !orbitShown && !orbitPending) {
                                orbitPending = true
                                handler.postDelayed(showOrbit, ORBIT_DELAY_MS)
                            } else if (!over && orbitPending) {
                                orbitPending = false
                                handler.removeCallbacks(showOrbit)
                            }
                            if (orbitShown && !over && !isNearTrash()) hideOrbit()
                            if (orbitShown) {
                                val h = orbitChipAt()
                                if (h != orbit?.hover) {
                                    orbit?.hover = h
                                    if (h >= 0) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    changed = true
                                }
                            }
                        }
                        val overE = isOverEngine()
                        if (overE != overEngine) {
                            overEngine = overE
                            engineTarget?.active = overE
                            changed = true
                        }
                        // As zonas da lixeira e da nuvem têm prioridade sobre a da engrenagem onde se encostam.
                        val overS = !overTrash && !overEngine && isOverSettings()
                        if (overS != overSettings) {
                            overSettings = overS
                            settingsTarget?.active = overS
                            changed = true
                        }
                        // Over the engine/settings targets the timer buttons are irrelevant: put them away.
                        if ((overEngine || overSettings) && (orbitShown || orbitPending)) hideOrbit()
                        if (changed) {
                            if (overTrash || overEngine || overSettings) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            val sc = if (overTrash || overEngine || overSettings || orbit?.hover.let { it != null && it >= 0 }) 0.8f else 1f
                            view.animate().scaleX(sc).scaleY(sc).setDuration(100).start()
                        }
                    }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    handler.removeCallbacks(cancelHold)
                    dragScreen = null
                    if (holding) {
                        holding = false
                        if (e.actionMasked == MotionEvent.ACTION_UP && SystemClock.uptimeMillis() - downTime < QUICK_TAP_MS) {
                            // Foi só um toque um pouco mais demorado: vale como um toque e a gravação continua (toque de novo para terminar).
                        } else if (view.state == BubbleView.State.RECORDING) {
                            // Soltou o dedo: termina o ditado, com um instante antes do giro para dar para ver a animação.
                            finishDictation(RELEASE_VISUAL_DELAY_MS)
                        }
                    } else if (dragging) {
                        dragging = false
                        // Põe a visibilidade do balão em dia com o que aconteceu durante o arrasto.
                        handler.removeCallbacks(settle)
                        handler.postDelayed(settle, 150L)
                        val dropOnSettings = overSettings && e.actionMasked == MotionEvent.ACTION_UP
                        overSettings = false
                        // Soltar na engrenagem tem animação própria (ela "engole" o balão); nos outros casos ela só some.
                        if (!dropOnSettings) hideSettingsTarget()
                        val chip = if (orbitShown && e.actionMasked == MotionEvent.ACTION_UP) orbitChipAt() else -1
                        if (dropOnSettings) {
                            overTrash = false
                            overEngine = false
                            hideTrash()
                            hideEngineTarget()
                            hideOrbit()
                            openSettingsByDrop(view, startX, startY)
                        } else if (chip >= 0) {
                            overTrash = false
                            overEngine = false
                            hideEngineTarget()
                            val minutes = OrbitView.MINUTES[chip]
                            val to = orbitChipCenter(chip)
                            hideOrbit()
                            hideForMinutes(minutes)
                            hideWithTrash(view, startX, startY, to)
                        } else if (overTrash && e.actionMasked == MotionEvent.ACTION_UP) {
                            overTrash = false
                            hideEngineTarget()
                            hideOrbit()
                            hideWithTrash(view, startX, startY)
                        } else if (overEngine && e.actionMasked == MotionEvent.ACTION_UP) {
                            overEngine = false
                            hideTrash()
                            hideOrbit()
                            switchEngineByDrop(view, startX, startY)
                        } else {
                            overTrash = false
                            overEngine = false
                            hideTrash()
                            hideEngineTarget()
                            hideOrbit()
                            view.animate().scaleX(1f).scaleY(1f).setDuration(100).start()
                            if (landscape()) {
                                Prefs.bubbleLandX = lp.x
                                Prefs.bubbleLandY = lp.y
                            } else {
                                Prefs.bubbleX = lp.x
                                Prefs.bubbleY = lp.y
                            }
                            Log.i(TAG, "balão: posição salva ${lp.x},${lp.y} paisagem=${landscape()}")
                        }
                    } else if (!longPressed && e.actionMasked == MotionEvent.ACTION_UP) {
                        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                        onTap()
                    }
                }
            }
            true
        }
        addTrash()
        addEngineTarget()
        addSettingsTarget()
        addOrbit()
        wm.addView(view, lp)
        bubble = view
        view.visibility = View.GONE
        scheduleExpiry()
    }

    // ---- Lixeira ----

    private fun addTrash() {
        val size = (dp(76) * TrashView.SPACE).toInt()
        trashLp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val v = TrashView(this).apply { visibility = View.GONE }
        wm.addView(v, trashLp)
        trash = v
    }

    /**
     * Os três alvos formam um triângulo: lixeira e troca de motor lado a lado, a engrenagem
     * centralizada [SETTINGS_DROP_DP] abaixo deles. A engrenagem fica onde a lixeira ficava antes
     * (mesma distância da borda de baixo) e a linha de cima sobe para abrir espaço.
     */
    private fun settingsCenter(): Point {
        val screen = screenSize()
        return Point(screen.x / 2, screen.y - dp(TARGETS_BOTTOM_DP))
    }

    /** Center of the trash: second row from the bottom, on the right by default (left if swapped). */
    private fun trashCenter(): Point {
        val screen = screenSize()
        val side = if (Prefs.swapTargets) -dp(TARGETS_SIDE_DP) else dp(TARGETS_SIDE_DP)
        return Point(screen.x / 2 + side, screen.y - dp(TARGETS_BOTTOM_DP) - dp(SETTINGS_DROP_DP))
    }

    /** Center of the engine target: opposite side of the trash, or in the middle when the trash is off. */
    private fun engineCenter(): Point {
        val screen = screenSize()
        val side = if (!Prefs.trashHide) 0 else if (Prefs.swapTargets) dp(TARGETS_SIDE_DP) else -dp(TARGETS_SIDE_DP)
        return Point(screen.x / 2 + side, screen.y - dp(TARGETS_BOTTOM_DP) - dp(SETTINGS_DROP_DP))
    }

    private fun addSettingsTarget() {
        val size = (dp(76) * TrashView.SPACE).toInt()
        settingsLp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val v = SettingsView(this).apply { visibility = View.GONE }
        wm.addView(v, settingsLp)
        settingsTarget = v
    }

    private fun showSettingsTarget() {
        val v = settingsTarget ?: return
        val c = settingsCenter()
        moveIfNeeded(v, settingsLp, c.x - settingsLp.width / 2, c.y - settingsLp.height / 2)
        v.active = false
        v.animate().cancel()
        v.alpha = 0f
        v.scaleX = 0.6f
        v.scaleY = 0.6f
        v.visibility = View.VISIBLE
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start()
    }

    private fun hideSettingsTarget() {
        val v = settingsTarget ?: return
        v.animate().cancel()
        v.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(140).withEndAction { v.visibility = View.GONE }.start()
    }

    private fun isOverSettings(): Boolean {
        val c = settingsCenter()
        val dx = (lp.x + lp.width / 2 - c.x).toDouble()
        val dy = (lp.y + lp.height / 2 - c.y).toDouble()
        return Math.hypot(dx, dy) < dp(46)
    }

    /**
     * Solto na engrenagem: o balão é "sugado", volta para onde estava (já pronto para usar) e as
     * configurações do app abrem.
     */
    private fun openSettingsByDrop(view: BubbleView, restoreX: Int, restoreY: Int) {
        val c = settingsCenter()
        val fromX = lp.x
        val fromY = lp.y
        val toX = c.x - lp.width / 2
        val toY = c.y - lp.height / 2
        animating = true
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200
            addUpdateListener { a ->
                val t = a.animatedFraction
                lp.x = (fromX + (toX - fromX) * t).toInt()
                lp.y = (fromY + (toY - fromY) * t).toInt()
                view.scaleX = 0.8f * (1f - t)
                view.scaleY = 0.8f * (1f - t)
                view.alpha = 1f - t
                runCatching { wm.updateViewLayout(view, lp) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    lp.x = restoreX
                    lp.y = restoreY
                    view.scaleX = 0.4f
                    view.scaleY = 0.4f
                    view.alpha = 0f
                    runCatching { wm.updateViewLayout(view, lp) }
                    view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
                        .setInterpolator(OvershootInterpolator()).withEndAction { animating = false; updateVisibility() }.start()
                    openApp()
                }
            })
        }.start()
        settingsTarget?.let { t ->
            t.animate().cancel()
            t.animate().scaleX(1.2f).scaleY(1.2f).setDuration(120).withEndAction {
                t.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(160)
                    .withEndAction { t.visibility = View.GONE }.start()
            }.start()
        }
        Log.i(TAG, "balão: solto na engrenagem, abrindo as configurações")
    }

    private fun addOrbit() {
        orbitLp = WindowManager.LayoutParams(
            dp(OrbitView.WIDTH_DP), dp(OrbitView.HEIGHT_DP),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val v = OrbitView(this).apply { visibility = View.GONE }
        wm.addView(v, orbitLp)
        orbit = v
    }

    /** Places the (invisible until shown) orbit window so its origin sits on the trash center. */
    private fun positionOrbit() {
        val v = orbit ?: return
        val c = trashCenter()
        moveIfNeeded(v, orbitLp, c.x - orbitLp.width / 2, c.y - dp(OrbitView.ORIGIN_Y_DP.toInt()))
        v.hover = -1
    }

    /** Só chama o sistema (IPC) se a janela realmente mudou de lugar; no começo do arrasto isso poupa 4 chamadas. */
    private fun moveIfNeeded(v: View, params: WindowManager.LayoutParams, x: Int, y: Int) {
        if (params.x == x && params.y == y) return
        params.x = x
        params.y = y
        wm.updateViewLayout(v, params)
    }

    private fun hideOrbit() {
        orbitPending = false
        handler.removeCallbacks(showOrbit)
        if (!orbitShown) return
        orbitShown = false
        val v = orbit ?: return
        v.hover = -1
        v.setShown(false)
        handler.postDelayed({ if (!orbitShown) v.visibility = View.GONE }, 160)
    }

    private fun isNearTrash(): Boolean {
        val c = trashCenter()
        val dx = (lp.x + lp.width / 2 - c.x).toDouble()
        val dy = (lp.y + lp.height / 2 - c.y).toDouble()
        return Math.hypot(dx, dy) < dp(160)
    }

    /** Screen position of timer button [i]. */
    private fun orbitChipCenter(i: Int): Point {
        val c = trashCenter()
        val a = Math.toRadians(OrbitView.ANGLES[i])
        val r = dp(OrbitView.RADIUS_DP.toInt())
        return Point(c.x + (r * Math.cos(a)).toInt(), c.y - (r * Math.sin(a)).toInt())
    }

    /** Index of the timer button under the bubble, or -1. */
    private fun orbitChipAt(): Int {
        val bx = lp.x + lp.width / 2
        val by = lp.y + lp.height / 2
        for (i in OrbitView.MINUTES.indices) {
            val c = orbitChipCenter(i)
            if (Math.hypot((bx - c.x).toDouble(), (by - c.y).toDouble()) < dp(30)) return i
        }
        return -1
    }

    private fun hideForMinutes(minutes: Int) {
        Prefs.hiddenUntil = System.currentTimeMillis() + minutes * 60_000L
        scheduleExpiry()
        val label = if (minutes >= 60) "${minutes / 60} h" else "$minutes min"
        toast(tr("Botão flutuante oculto por $label", "Floating button hidden for $label"))
        Log.i(TAG, "balão: oculto por $label")
    }

    /** Makes the bubble come back by itself when the hide timer ends (if a text field is focused then). */
    private fun scheduleExpiry() {
        handler.removeCallbacks(expireHide)
        val left = Prefs.hiddenUntil - System.currentTimeMillis()
        if (left > 0) handler.postDelayed(expireHide, left + 50)
    }

    private fun addEngineTarget() {
        val size = (dp(76) * TrashView.SPACE).toInt()
        engineLp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val v = EngineView(this).apply { visibility = View.GONE }
        wm.addView(v, engineLp)
        engineTarget = v
    }

    /** Shows the drop targets while dragging: the trash (if enabled) and the engine switch. */
    private fun showTargets() {
        showSettingsTarget()
        if (Prefs.trashHide) {
            showTrash()
            positionOrbit()
        }
        val v = engineTarget ?: return
        val c = engineCenter()
        moveIfNeeded(v, engineLp, c.x - engineLp.width / 2, c.y - engineLp.height / 2)
        v.toCloud = Prefs.engine != ENGINE_CLOUD
        v.active = false
        v.animate().cancel()
        v.alpha = 0f
        v.scaleX = 0.6f
        v.scaleY = 0.6f
        v.visibility = View.VISIBLE
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start()
    }

    private fun hideEngineTarget() {
        val v = engineTarget ?: return
        v.animate().cancel()
        v.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(140).withEndAction { v.visibility = View.GONE }.start()
    }

    private fun isOverEngine(): Boolean {
        val c = engineCenter()
        val dx = (lp.x + lp.width / 2 - c.x).toDouble()
        val dy = (lp.y + lp.height / 2 - c.y).toDouble()
        return Math.hypot(dx, dy) < dp(46)
    }

    /**
     * Dropped on the engine target: the bubble is sucked in, the engine switches, and the bubble
     * reappears at the exact spot it was dragged from, already showing the new engine.
     */
    private fun switchEngineByDrop(view: BubbleView, restoreX: Int, restoreY: Int) {
        val c = engineCenter()
        val fromX = lp.x
        val fromY = lp.y
        val toX = c.x - lp.width / 2
        val toY = c.y - lp.height / 2
        animating = true
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200
            addUpdateListener { a ->
                val t = a.animatedFraction
                lp.x = (fromX + (toX - fromX) * t).toInt()
                lp.y = (fromY + (toY - fromY) * t).toInt()
                view.scaleX = 0.8f * (1f - t)
                view.scaleY = 0.8f * (1f - t)
                view.alpha = 1f - t
                runCatching { wm.updateViewLayout(view, lp) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    lp.x = restoreX
                    lp.y = restoreY
                    switchEngine()
                    view.cloud = Prefs.engine == ENGINE_CLOUD
                    view.scaleX = 0.4f
                    view.scaleY = 0.4f
                    view.alpha = 0f
                    runCatching { wm.updateViewLayout(view, lp) }
                    view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220)
                        .setInterpolator(OvershootInterpolator()).withEndAction { animating = false; updateVisibility() }.start()
                }
            })
        }.start()
        engineTarget?.let { t ->
            t.animate().cancel()
            t.animate().scaleX(1.2f).scaleY(1.2f).setDuration(120).withEndAction {
                t.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(160)
                    .withEndAction { t.visibility = View.GONE }.start()
            }.start()
        }
        Log.i(TAG, "balão: solto no alvo de troca de motor")
    }

    private fun showTrash() {
        val v = trash ?: return
        val c = trashCenter()
        moveIfNeeded(v, trashLp, c.x - trashLp.width / 2, c.y - trashLp.height / 2)
        v.active = false
        v.animate().cancel()
        v.alpha = 0f
        v.scaleX = 0.6f
        v.scaleY = 0.6f
        v.visibility = View.VISIBLE
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160).start()
    }

    private fun hideTrash() {
        val v = trash ?: return
        v.animate().cancel()
        v.animate().alpha(0f).scaleX(0.6f).scaleY(0.6f).setDuration(140).withEndAction { v.visibility = View.GONE }.start()
    }

    private fun isOverTrash(): Boolean {
        val c = trashCenter()
        val dx = (lp.x + lp.width / 2 - c.x).toDouble()
        val dy = (lp.y + lp.height / 2 - c.y).toDouble()
        return Math.hypot(dx, dy) < dp(64)
    }

    /**
     * O balão é "sugado" pela lixeira, encolhendo e sumindo. Depois volta para onde estava e fica
     * oculto até um campo de texto receber foco de novo.
     */
    private fun hideWithTrash(view: BubbleView, restoreX: Int, restoreY: Int, to: Point = trashCenter()) {
        val c = to
        val fromX = lp.x
        val fromY = lp.y
        val toX = c.x - lp.width / 2
        val toY = c.y - lp.height / 2
        animating = true
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            addUpdateListener { a ->
                val t = a.animatedFraction
                lp.x = (fromX + (toX - fromX) * t).toInt()
                lp.y = (fromY + (toY - fromY) * t).toInt()
                view.scaleX = 1f - t
                view.scaleY = 1f - t
                view.alpha = 1f - t
                runCatching { wm.updateViewLayout(view, lp) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    suppressed = true
                    animating = false
                    lp.x = restoreX
                    lp.y = restoreY
                    view.scaleX = 1f
                    view.scaleY = 1f
                    view.alpha = 1f
                    view.visibility = View.GONE
                    bubbleShown = false
                    runCatching { wm.updateViewLayout(view, lp) }
                    updateVisibility()
                }
            })
        }.start()
        // A lixeira dá uma "engolida" quando o balão chega e logo em seguida some também.
        trash?.let { t ->
            t.animate().cancel()
            t.animate().scaleX(1.2f).scaleY(1.2f).setDuration(140).withEndAction {
                t.animate().alpha(0f).scaleX(0.4f).scaleY(0.4f).setDuration(200)
                    .withEndAction { t.visibility = View.GONE }.start()
            }.start()
        }
        Log.i(TAG, "balão: ocultado pela lixeira até o próximo foco em um campo de texto")
    }

    /** Tamanho da tela fixado durante o arrasto: evita consultar o sistema a cada movimento do dedo. */
    private var dragScreen: Point? = null

    private fun screenSize(): Point = dragScreen ?: realScreenSize()

    /** The real screen size right now. The service's own resources can lag behind a rotation. */
    private fun realScreenSize(): Point =
        if (Build.VERSION.SDK_INT >= 30) {
            wm.maximumWindowMetrics.bounds.let { Point(it.width(), it.height()) }
        } else {
            resources.displayMetrics.let { Point(it.widthPixels, it.heightPixels) }
        }

    private fun landscape() = screenSize().let { it.x > it.y }

    private fun clampToScreen() {
        val screen = screenSize()
        lp.x = lp.x.coerceIn(0, max(0, screen.x - lp.width))
        lp.y = lp.y.coerceIn(0, max(0, screen.y - lp.height))
    }

    /**
     * Puts the bubble where the user last dragged it for this orientation. Always starts from the
     * saved spot, so squeezing it onto a smaller screen (landscape) never overwrites that spot.
     */
    private fun placeBubble() {
        if (dragging || animating) return
        val screen = screenSize()
        val savedX = if (landscape()) Prefs.bubbleLandX else Prefs.bubbleX
        val savedY = if (landscape()) Prefs.bubbleLandY else Prefs.bubbleY
        val oldX = lp.x
        val oldY = lp.y
        lp.x = if (savedX >= 0) savedX else screen.x - lp.width - dp(8)
        lp.y = if (savedY >= 0) savedY else (screen.y * 0.42f).toInt()
        clampToScreen()
        if (lp.x == oldX && lp.y == oldY) return
        Log.i(TAG, "balão: posicionado em ${lp.x},${lp.y} (antes $oldX,$oldY) salvo=$savedX,$savedY tela=${screen.x}x${screen.y}")
        bubble?.let { wm.updateViewLayout(it, lp) }
    }

    /** The bubble is shown while the keyboard is open, and always while a dictation is in flight. */
    private fun updateVisibility() {
        val view = bubble ?: return
        view.cloud = Prefs.engine == ENGINE_CLOUD
        placeBubble()
        val wins = runCatching { windows }.getOrElse { Log.w(TAG, "falha ao listar as janelas: $it"); emptyList() }
        val types = wins.map { it.type }
        val imeWin = wins.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val keyboard = imeWin != null
        // O teclado não some de uma vez: a janela dele desliza para baixo da tela por uns 250 ms. O Android avisa
        // da janela já em movimento bem antes de avisar que ela sumiu; é esse o sinal para o botão sumir logo,
        // em vez de esperar o teclado terminar de descer.
        if (imeWin != null) {
            val r = Rect()
            imeWin.getBoundsInScreen(r)
            val screenH = screenSize().y
            if (r.height() > 0) {
                if (imeRestTop < 0 || r.top <= imeRestTop) imeRestTop = r.top
                // Descendo para fora da tela: qualquer movimento para baixo além da base da tela já
                // dispara imeHiding no primeiro instante, em vez de esperar o teclado terminar de descer.
                val backPending = SystemClock.elapsedRealtime() < backHideUntil
                when {
                    imePrevTop >= 0 && r.top < imePrevTop -> {
                        imeHiding = false
                        backHideUntil = 0L
                    }
                    backPending -> imeHiding = true
                    r.bottom <= screenH -> imeHiding = false
                    imePrevTop >= 0 && r.top > imePrevTop -> imeHiding = true
                    imeRestTop >= 0 && r.top > imeRestTop -> imeHiding = true
                }
                imePrevTop = r.top
            }
            // No Android 11+, confere também se os insets do sistema já marcaram o teclado como oculto
            // (só vale depois de já termos visto o inset como true, evitando falso positivo em aparelhos que omitem o IME).
            if (!imeHiding && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val imeVis = runCatching { wm.currentWindowMetrics.windowInsets.isVisible(WindowInsets.Type.ime()) }.getOrNull()
                if (imeVis == true) imeInsetsEverTrue = true
                else if (imeVis == false && imeInsetsEverTrue) imeHiding = true
            }
        } else {
            imeRestTop = -1
            imePrevTop = -1
            imeHiding = false
            backHideUntil = 0L
        }
        val kbOpen = keyboard && !imeHiding
        if (suppressed && !kbOpen && !Prefs.bubbleAlways && !animating) suppressed = false
        val timerHidden = view.state == BubbleView.State.IDLE && System.currentTimeMillis() < Prefs.hiddenUntil
        val show = !suppressed && !timerHidden && (view.state != BubbleView.State.IDLE || Prefs.bubbleAlways || kbOpen)
        val summary = "visível=$show teclado=$kbOpen janelas=$types em=${lp.x},${lp.y}"
        if (summary != lastVisibility) {
            lastVisibility = summary
            Log.i(TAG, "balão: $summary app=$lastEventPackage")
            PerfLog.log("balão", "detectado: $summary app=$lastEventPackage")
        }
        if (show != bubbleShown) {
            PerfLog.log("balão", if (show) "mostrando agora" else "ocultando agora")
            animateVisibility(view, show)
        }
    }

    /** Menor valor do topo da janela do teclado desde que ela apareceu (= onde ela fica parada); -1 = sem teclado. */
    private var imeRestTop = -1
    private var imePrevTop = -1
    /** O teclado já começou a descer para fora da tela; continua verdadeiro até ele sumir ou subir de volta. */
    private var imeHiding = false
    /** Até quando (elapsedRealtime) mantemos o balão oculto logo após KEYCODE_BACK fechar o teclado. */
    private var backHideUntil = 0L
    /** Já vimos WindowInsets.Type.ime() == true neste aparelho (guarda contra OEMs que sempre devolvem false). */
    private var imeInsetsEverTrue = false

    /** O balão surge crescendo com um leve "pulo" e some de imediato já no primeiro quadro da saída. */
    private fun animateVisibility(view: BubbleView, show: Boolean) {
        if (show == bubbleShown) return
        bubbleShown = show
        view.animate().cancel()
        if (show) {
            view.alpha = 0f
            view.scaleX = 0.5f
            view.scaleY = 0.5f
            view.visibility = View.VISIBLE
            view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(190)
                .setInterpolator(OvershootInterpolator(1.4f)).start()
        } else {
            // Começa a encolher e sumir já no primeiro quadro, terminando antes de o teclado chegar embaixo.
            view.animate().alpha(0f).scaleX(0.42f).scaleY(0.42f).setDuration(65)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .withEndAction {
                    if (!bubbleShown) {
                        view.visibility = View.GONE
                        view.alpha = 1f
                        view.scaleX = 1f
                        view.scaleY = 1f
                    }
                }.start()
        }
    }

    private fun setState(s: BubbleView.State) {
        val was = bubble?.state
        bubble?.state = s
        // A visibilidade do botão só muda quando ele sai ou volta para "parado". Entre gravar e transcrever,
        // consultar as janelas do sistema (que é lento) só atrasaria o desenho da animação.
        if (was == BubbleView.State.IDLE || s == BubbleView.State.IDLE) updateVisibility()
    }

    // ---- Dictation ----

    private fun onTap() {
        when (bubble?.state) {
            BubbleView.State.IDLE -> startDictation()
            BubbleView.State.RECORDING -> finishDictation()
            // Na limpeza (spinner azul) o toque só pula a limpeza e entra o texto transcrito;
            // na transcrição o toque cancela tudo, como antes.
            BubbleView.State.PROCESSING -> if (bubble?.cleaning == true) cleanupHandle?.skip() else cancelDictation()
            null -> {}
        }
    }

    /** Segurar o balão gravando ou transcrevendo: descarta tudo, sem inserir nada nem guardar no histórico. */
    private fun cancelDictation() {
        when (bubble?.state) {
            BubbleView.State.RECORDING -> {
                clearPendingFinish()
                recorder.stop()
                endAudioSession()
                stopForegroundCompat()
                setState(BubbleView.State.IDLE)
                toast(tr("Gravação descartada", "Recording discarded"))
            }
            BubbleView.State.PROCESSING -> {
                generation++
                cleanupHandle?.skip()
                // Ainda na folga depois de soltar: o microfone continua aberto, então fecha também.
                clearPendingFinish()
                if (recorder.isRecording) {
                    recorder.stop()
                    endAudioSession()
                    stopForegroundCompat()
                }
                setState(BubbleView.State.IDLE)
                toast(tr("Cancelado", "Cancelled"))
            }
            else -> {}
        }
    }

    /**
     * A gravação do "segurar" começou mas o dedo se mexeu logo depois: era um arrasto. Descarta tudo em
     * silêncio (sem aviso, sem som de fim, sem histórico). O microfone é fechado fora da thread principal
     * para o botão não travar no começo do arrasto.
     */
    private fun discardForDrag() {
        if (bubble?.state != BubbleView.State.RECORDING) return
        clearPendingFinish()
        bubble?.state = BubbleView.State.IDLE
        generation++
        scope.launch(Dispatchers.Default) {
            if (recorder.isRecording) {
                recorder.stop()
                endAudioSession()
                stopForegroundCompat()
            }
        }
    }

    /** Long-press on the idle bubble switches between on-device and cloud (recording/processing use [cancelDictation]). */
    private fun onLongPress() {
        if (bubble?.state == BubbleView.State.IDLE) switchEngine()
    }

    private fun switchEngine() {
        val target = if (Prefs.engine == ENGINE_CLOUD) ENGINE_LOCAL else ENGINE_CLOUD
        if (target == ENGINE_CLOUD && Prefs.apiKey.isBlank()) {
            toast(tr("Adicione uma chave de API no GodSpeak para usar o motor na nuvem", "Add an API key in GodSpeak to use the cloud engine"))
            return
        }
        if (target == ENGINE_LOCAL && ModelStore.active() == null) {
            toast(tr("Baixe um modelo de voz no GodSpeak para usar no aparelho", "Download a speech model in GodSpeak to use the on-device engine"))
            return
        }
        Prefs.engine = target
        bubble?.cloud = target == ENGINE_CLOUD
        Toast.makeText(this, if (target == ENGINE_CLOUD) tr("Motor na nuvem", "Cloud engine") else tr("Motor no aparelho", "On-device engine"), Toast.LENGTH_SHORT).show()
    }

    private fun startDictation() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast(tr("O GodSpeak precisa de permissão para usar o microfone", "GodSpeak needs permission to use the microphone"))
            openApp()
            return
        }
        Pipeline.readinessProblem()?.let {
            toast(it)
            openApp()
            return
        }
        handler.removeCallbacks(unloadModel)
        handler.removeCallbacks(evaluateLearning)
        learnPkg = null
        // O botão fica vermelho já. Preparar o microfone leva uns instantes e trava a thread que desenha,
        // então isso só começa um quadro depois (se falhar, o botão volta ao normal).
        bubble?.state = BubbleView.State.RECORDING
        handler.removeCallbacks(beginRecording)
        handler.postDelayed(beginRecording, FIRST_FRAME_MS)
    }

    /** Abre o microfone. Roda um quadro depois de o botão ficar vermelho (veja [startDictation]). */
    private val beginRecording = Runnable {
        if (bubble?.state != BubbleView.State.RECORDING) return@Runnable
        updateVisibility()
        startForegroundCompat()
        MusicPause.hold(this)
        // Microfone escolhido nas configurações; se não estiver disponível, entra o do celular.
        val route = Mics.prepare(this)
        val started = recorder.start(
            MAX_RECORDING_SECONDS,
            // Só desenha o nível enquanto grava de verdade; depois disso, o giro não precisa dessas atualizações.
            onLevel = { level -> handler.post { if (bubble?.state == BubbleView.State.RECORDING) bubble?.level = level } },
            onLimit = { handler.post { if (bubble?.state == BubbleView.State.RECORDING) finishDictation() } },
            device = route.device,
        )
        if (!started) {
            endAudioSession()
            stopForegroundCompat()
            setState(BubbleView.State.IDLE)
            toast(tr("Não consegui iniciar o microfone. Outro app está usando?", "Could not start the microphone. Is another app using it?"))
            return@Runnable
        }
        if (recorder.fellBack) {
            // O microfone escolhido não abriu: o roteamento dele não serve mais.
            Mics.release(this)
            toast(tr("Não consegui abrir o microfone escolhido - usando o do celular", "Could not open the selected microphone - using the phone's"))
        } else {
            route.notice?.let { toast(it) }
        }
        SoundFx.play(true)
        val target = runCatching { findTarget() }.getOrNull()
        dictationPkg = target?.packageName?.toString() ?: lastField?.packageName?.toString()
        dictationCtx = target?.takeIf { !it.isPassword }?.let { readFieldContext(it) }
        Log.i(TAG, "ditado: campo em foco no app $dictationPkg")
        scope.launch(Dispatchers.Default) { runCatching { Pipeline.warmUp() } }
    }

    /** Fim da gravação adiado pela "folga ao soltar" (ainda gravando). */
    private var finishPending: Runnable? = null

    /** Mostra o giro de "transcrevendo" um pouco depois de soltar o dedo, para dar para ver a animação. */
    private val showProcessing = Runnable {
        if (finishPending != null && bubble?.state == BubbleView.State.RECORDING) bubble?.state = BubbleView.State.PROCESSING
    }

    private fun clearPendingFinish() {
        finishPending?.let { handler.removeCallbacks(it) }
        finishPending = null
        handler.removeCallbacks(showProcessing)
        handler.removeCallbacks(beginRecording)
    }

    /** Solta o que a gravação segura: o foco de áudio (a música volta) e o roteamento do microfone. */
    private fun endAudioSession() {
        MusicPause.release(this)
        Mics.release(this)
    }

    /**
     * Terminar o ditado. Continua gravando por [Prefs.tailMs] antes de parar de verdade, para não
     * cortar a última sílaba de quem solta o balão (ou toca) um instante antes de terminar de falar.
     */
    private fun finishDictation(visualDelayMs: Long = 0L) {
        if (finishPending != null || !recorder.isRecording) return
        // Toque para terminar: o giro de "transcrevendo" começa na hora. Soltar o dedo (segurar para ditar):
        // espera um instante, porque o dedo ainda está em cima do botão e esconderia a animação.
        if (visualDelayMs <= 0L) bubble?.state = BubbleView.State.PROCESSING else handler.postDelayed(showProcessing, visualDelayMs)
        val r = Runnable {
            finishPending = null
            handler.removeCallbacks(showProcessing)
            completeDictation()
        }
        finishPending = r
        handler.postDelayed(r, Prefs.tailMs.coerceIn(0, 2000).toLong().coerceAtLeast(visualDelayMs + FIRST_FRAME_MS))
    }

    private fun completeDictation() {
        if (!recorder.isRecording) return
        if (bubble?.state != BubbleView.State.PROCESSING) bubble?.state = BubbleView.State.PROCESSING
        val pkg = dictationPkg
        val savedCtx = dictationCtx
        val mine = ++generation
        val handle = CleanupHandle()
        cleanupHandle = handle
        scope.launch {
            try {
                // Fechar o microfone, devolver o foco de áudio e parar o serviço em primeiro plano levam alguns
                // ms cada um: fora da thread principal, para não travar o giro que está na tela.
                val pcm = withContext(Dispatchers.Default) {
                    val recorded = recorder.stop()
                    endAudioSession()
                    SoundFx.play(false)
                    stopForegroundCompat()
                    recorded
                }
                if (mine != generation) return@launch
                if (pcm.size < SAMPLE_RATE * 3 / 10) return@launch
                val out = withContext(Dispatchers.Default) {
                    val liveCtx = runCatching { findTarget()?.takeIf { !it.isPassword }?.let { readFieldContext(it) } }.getOrNull() ?: savedCtx
                    Pipeline.run(pcm, pkg, handle, liveCtx?.before, liveCtx?.after) {
                        // A transcrição acabou e a limpeza na nuvem começou: o giro passa a azul.
                        handler.post { if (mine == generation && bubble?.state == BubbleView.State.PROCESSING) bubble?.cleaning = true }
                    }
                }
                if (mine != generation) return@launch
                if (out.text.isBlank()) {
                    toast(tr("Não captei nada", "Didn't catch anything"))
                } else {
                    History.add(out.text, pcm)
                    if (Prefs.copyAlways) copyToClipboard(out.text)
                    withContext(Dispatchers.Default) { insert(out.text, out.aiUsedContext) }
                    out.note?.let { toast(it) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (mine == generation) toast(tr("Falha no ditado: ${e.message}", "Dictation failed: ${e.message}"))
            } finally {
                if (mine == generation) setState(BubbleView.State.IDLE)
                scheduleUnload()
            }
        }
    }

    // ---- Learning from edits ----

    private fun startLearning(pkg: String?, snapshot: String) {
        if (!Prefs.learnCorrections || pkg == null) return
        handler.post {
            learnPkg = pkg
            learnSnapshot = snapshot
            learnExpiresAt = SystemClock.elapsedRealtime() + LEARN_WINDOW_MS
            handler.removeCallbacks(evaluateLearning)
        }
    }

    private fun runLearning() {
        val pkg = learnPkg ?: return
        if (!Prefs.learnCorrections || SystemClock.elapsedRealtime() > learnExpiresAt) {
            learnPkg = null
            return
        }
        val node = runCatching { findTarget() }.getOrNull() ?: return
        if (node.packageName?.toString() != pkg || node.isPassword || node.showsPlaceholder()) return
        val current = node.text?.toString().orEmpty()
        val fixes = CorrectionLearner.learn(learnSnapshot, current)
        if (fixes.isEmpty()) return
        val added = CorrectionLearner.save(fixes)
        // Whatever the user keeps editing from here on is compared against the new text.
        learnSnapshot = current
        if (added.isEmpty()) return
        PerfLog.log("aprender", "novas correções: ${added.joinToString { "${it.heard} -> ${it.meant}" }}")
        val shown = added.take(2).joinToString("; ") { "${it.heard} → ${it.meant}" }
        toast(
            if (added.size == 1) tr("Aprendi: $shown", "Learned: $shown")
            else tr("Aprendi ${added.size} correções: $shown${if (added.size > 2) "…" else ""}", "Learned ${added.size} corrections: $shown${if (added.size > 2) "…" else ""}"),
        )
    }

    // ---- Text insertion ----

    private fun insert(text: String, aiUsedContext: Boolean = false) {
        val node = findTarget()
        if (node == null) {
            Log.w(TAG, "inserir: nenhum campo editável encontrado")
            copyToClipboard(text)
            toast(tr("Nenhum campo de texto em foco - texto copiado para a área de transferência", "No text field in focus - text copied to the clipboard"))
            return
        }
        Log.i(TAG, "inserir: alvo ${node.className} em ${node.packageName} editável=${node.isEditable}")
        if (!Prefs.pasteInsert && !node.isPassword && insertAtCursor(node, text, aiUsedContext)) return
        val toPaste = if (!node.isPassword) {
            val ctx = readFieldContext(node)
            val terms = ContextAdjust.protectedTerms(Prefs.vocabulary, Prefs.replacements)
            ContextAdjust.prepare(text, ctx.before, ctx.after, aiUsedContext, terms).full
        } else {
            text
        }
        copyToClipboard(toPaste)
        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        Log.i(TAG, "inserir: colar=$pasted")
        if (!pasted) toast(tr("Não consegui digitar aqui - texto copiado, mantenha pressionado para colar", "Could not type here - text copied, long-press to paste"))
    }

    private fun AccessibilityNodeInfo.acceptsText() =
        isEditable || actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }

    /**
     * The text field the user is typing in. Tapping the bubble makes our own overlay the "active"
     * window, so the plain lookup can come back empty; fall back to searching every window, then to
     * the last field that reported focus.
     */
    private fun findTarget(): AccessibilityNodeInfo? {
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.acceptsText() }?.let { return it }
        val roots = runCatching { windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.mapNotNull { it.root } }
            .getOrDefault(emptyList())
        for (root in roots) {
            if (root.packageName == packageName && bubble?.state != BubbleView.State.IDLE && roots.size > 1) continue
            root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.acceptsText() }?.let { return it }
        }
        for (root in roots) findFocusedEditable(root, 0)?.let { return it }
        return lastField?.takeIf { it.refresh() && it.acceptsText() }
    }

    private fun findFocusedEditable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (node.isFocused && node.acceptsText()) return node
        if (depth > 60) return null
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findFocusedEditable(child, depth + 1)?.let { return it }
        }
        return null
    }

    /**
     * Se o campo está vazio e só mostra o placeholder. Além da marca oficial (isShowingHintText),
     * que muitos apps não preenchem, vale o caso em que o texto é idêntico à dica do campo e o
     * cursor está no início, ou seja, nada foi digitado.
     */
    private fun AccessibilityNodeInfo.showsPlaceholder(): Boolean {
        if (isShowingHintText) return true
        val shown = text?.toString().orEmpty().trim()
        if (shown.isEmpty()) return false
        val hint = hintText?.toString().orEmpty().trim()
        val noCursorInside = textSelectionStart <= 0 && textSelectionEnd <= 0
        if (hint.isNotEmpty() && shown == hint) return noCursorInside
        // Some apps (WhatsApp) expose neither the hint nor the flag: the placeholder arrives as plain
        // text with the cursor at the start or unknown. Only well-known placeholders qualify.
        return noCursorInside && shown.lowercase().trimEnd('.', '…') in KNOWN_PLACEHOLDERS
    }

    /** Lê o texto antes e depois do cursor (ignorando o placeholder quando o campo está vazio). */
    private fun readFieldContext(node: AccessibilityNodeInfo): FieldContext {
        val placeholder = node.showsPlaceholder()
        val existing = if (placeholder) "" else node.text?.toString().orEmpty()
        var start = node.textSelectionStart
        var end = node.textSelectionEnd
        if (start < 0 || end < 0 || start > existing.length || end > existing.length) {
            start = existing.length
            end = existing.length
        }
        return FieldContext(existing.substring(0, min(start, end)), existing.substring(max(start, end)))
    }

    /** Rewrites the field's text with [text] spliced in at the cursor (replacing any selection). */
    private fun insertAtCursor(node: AccessibilityNodeInfo, text: String, aiUsedContext: Boolean = false): Boolean {
        // Campo vazio: alguns apps (ex.: WhatsApp) devolvem o placeholder ("Mensagem") como se fosse
        // o texto digitado. Ele nunca pode entrar no que foi ditado.
        val placeholder = node.showsPlaceholder()
        if (PerfLog.enabled) {
            PerfLog.log("inserir", "campo: texto=\"${node.text}\" dica=\"${node.hintText}\" marcaDica=${node.isShowingHintText} " +
                "seleção=${node.textSelectionStart}..${node.textSelectionEnd} placeholder=$placeholder pkg=${node.packageName}")
        }
        if (placeholder) Log.i(TAG, "inserir: placeholder ignorado (\"${node.text}\")")
        val ctx = readFieldContext(node)
        val terms = ContextAdjust.protectedTerms(Prefs.vocabulary, Prefs.replacements)
        val adjusted = ContextAdjust.prepare(text, ctx.before, ctx.after, aiUsedContext, terms)
        val inserted = adjusted.full
        val combined = ctx.before + inserted + ctx.after
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok && !node.isPassword) startLearning(node.packageName?.toString(), combined)
        Log.i(TAG, "inserir: setText=$ok seleção=${node.textSelectionStart}..${node.textSelectionEnd} existente=${ctx.before.length + ctx.after.length} caracteres")
        if (!ok) return false
        val cursor = ctx.before.length + adjusted.cursorOffset
        node.refresh()
        node.performAction(
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
            },
        )
        return true
    }

    private fun copyToClipboard(text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Ditado", text))
    }

    // ---- Plumbing ----

    /**
     * Android only lets a background app use the mic from a "microphone" foreground service, so the
     * service promotes itself for the duration of a recording.
     */
    private fun startForegroundCompat() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, tr("Gravação", "Recording"), NotificationManager.IMPORTANCE_LOW))
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(tr("O GodSpeak está ouvindo", "GodSpeak is listening"))
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 30) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun stopForegroundCompat() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun openApp() {
        runCatching { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun toast(msg: String) {
        // Pode ser chamado de outra thread (a inserção de texto roda fora da principal).
        handler.post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
    }
}

/** Placeholders apps show in empty message fields but report as if they were typed text. */
private val KNOWN_PLACEHOLDERS = setOf(
    "mensagem", "message", "digite uma mensagem", "digite a mensagem", "escreva uma mensagem", "escreva uma mensagem...",
    "type a message", "write a message", "enviar mensagem", "send a message", "mensagem de texto", "text message",
    "imessage", "rcs message", "chat message", "responder", "reply", "digite aqui", "type here", "escreva aqui",
)
