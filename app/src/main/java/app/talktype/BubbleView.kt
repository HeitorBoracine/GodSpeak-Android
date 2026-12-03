package app.talktype

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import kotlin.math.min
import kotlin.math.sin

/** The floating mic button: dark when idle, red with live sound bars while recording, spinner while transcribing. */
class BubbleView(context: Context) : View(context) {
    enum class State { IDLE, RECORDING, PROCESSING }

    var state = State.IDLE
        set(value) {
            val old = field
            field = value
            // As barras do som só são zeradas ao entrar ou sair da gravação: indo para o giro elas somem aos poucos.
            if (value != State.PROCESSING) {
                level = 0f
                history.fill(0f)
                shown.fill(0f)
            }
            cleaning = false
            // Gravar -> transcrever e voltar ao normal trocam de cor e de desenho com uma transição suave;
            // começar a gravar é imediato.
            transition?.cancel()
            if (old != value && old != State.IDLE) {
                from = old
                transition = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = if (old == State.RECORDING && value == State.PROCESSING) 240 else 180
                    addUpdateListener { mix = it.animatedValue as Float; invalidate() }
                    mix = 0f
                    start()
                }
            } else {
                mix = 1f
            }
            contentDescription = when (value) {
                State.IDLE -> tr("Iniciar ditado", "Start dictation")
                State.RECORDING -> tr("Parar ditado", "Stop dictation")
                State.PROCESSING -> tr("Transcrevendo, toque para cancelar", "Transcribing, tap to cancel")
            }
            invalidate()
        }

    /** Estado anterior e quanto da troca para o atual já aconteceu (0..1); 1 = sem transição em andamento. */
    private var from = State.IDLE
    private var mix = 1f
    private var transition: ValueAnimator? = null

    /**
     * Só vale em [State.PROCESSING]: a transcrição terminou e a limpeza com IA está rodando na nuvem.
     * Um anel azul (como a bolinha da nuvem) nasce em volta do giro e tocar no balão pula a limpeza
     * em vez de cancelar tudo.
     */
    var cleaning = false
        set(value) {
            if (field == value) return
            field = value
            cleanAnim?.cancel()
            if (value) style = Prefs.cleanupIndicator
            if (state == State.PROCESSING) {
                contentDescription = if (value) tr("Limpando com IA, toque para pular", "Cleaning up with AI, tap to skip") else tr("Transcrevendo, toque para cancelar", "Transcribing, tap to cancel")
                // Entra e sai com suavidade; fora do processamento o anel some na hora.
                cleanAnim = ValueAnimator.ofFloat(cleanProgress, if (value) 1f else 0f).apply {
                    // A troca de cor precisa de mais tempo para parecer fluida do que o anel nascendo.
                    duration = if (value) (if (style == "color") 700 else 450) else 250
                    // O ponto "pula" um pouco além do tamanho final antes de assentar.
                    interpolator = if (value && style == "dot") OvershootInterpolator(2.2f) else DecelerateInterpolator()
                    addUpdateListener { cleanProgress = it.animatedValue as Float; invalidate() }
                    start()
                }
            } else {
                cleanProgress = 0f
            }
            invalidate()
        }

    /** 0..1: quanto da indicação azul da limpeza já apareceu (anel, troca de cor ou ponto, conforme [style]). */
    private var cleanProgress = 0f
    /** Estilo escolhido nas configurações, lido quando a limpeza começa: "ring", "color" ou "dot". */
    private var style = "ring"
    private var cleanAnim: ValueAnimator? = null

    /** Shows a small blue dot so the user can tell the cloud engine is selected. */
    var cloud = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** Microphone loudness, 0..1. Only drawn while recording. */
    var level = 0f
        set(value) {
            // Rise fast, fall slowly so the halo doesn't flicker.
            field = if (value > field) value else field * 0.8f + value * 0.2f
            // Scrolling history: the newest reading enters on the right. sqrt makes quiet speech visible.
            for (i in 0 until BARS - 1) history[i] = history[i + 1]
            history[BARS - 1] = kotlin.math.sqrt(field).coerceIn(0f, 1f)
            invalidate()
        }

    private val history = FloatArray(BARS)
    /** Bar heights as drawn: they ease toward [history] so the animation is smooth between audio buffers. */
    private val shown = FloatArray(BARS)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4C9AFF.toInt() }
    private val badgeRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4C9AFF.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4C9AFF.toInt()
        style = Paint.Style.STROKE
    }
    private val micSource: Path = PathParser.createPathFromPathData(
        "M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3z " +
            "M17,11c0,2.76 -2.24,5 -5,5s-5,-2.24 -5,-5H5c0,3.53 2.61,6.43 6,6.92V21h2v-3.08c3.39,-0.49 6,-3.39 6,-6.92h-2z",
    )
    private val mic = Path()
    private val matrix = Matrix()
    private val oval = RectF()

    init {
        state = State.IDLE
    }

    /** Sound bars that rise and fall with the microphone loudness; flat little dots mean silence. */
    private fun drawBars(canvas: Canvas, cx: Float, cy: Float, core: Float) {
        val barW = core * 0.15f
        val gap = core * 0.13f
        val total = BARS * barW + (BARS - 1) * gap
        val minH = barW
        val maxH = core * 1.0f
        arc.strokeWidth = barW
        var animating = false
        for (i in 0 until BARS) {
            shown[i] += (history[i] - shown[i]) * 0.4f
            if (kotlin.math.abs(history[i] - shown[i]) > 0.004f) animating = true
            val h = minH + (maxH - minH) * shown[i]
            val x = cx - total / 2f + barW / 2f + i * (barW + gap)
            canvas.drawLine(x, cy - (h - barW) / 2f, x, cy + (h - barW) / 2f, arc)
        }
        if (animating) postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val outer = min(width, height) / 2f
        val core = outer * 0.74f

        fun bg(s: State) = if (s == State.RECORDING) 0xFFE5484D.toInt() else 0xF0202124.toInt()
        fill.color = if (mix < 1f) ColorUtils.blendARGB(bg(from), bg(state), mix) else bg(state)
        fill.setShadowLayer(outer * 0.12f, 0f, outer * 0.04f, 0x55000000)
        canvas.drawCircle(cx, cy, core, fill)

        if (mix < 1f) {
            // Durante a troca, o desenho do estado anterior some enquanto o do atual aparece.
            drawContent(canvas, from, 1f - mix, cx, cy, core)
            drawContent(canvas, state, mix, cx, cy, core)
        } else {
            drawContent(canvas, state, 1f, cx, cy, core)
        }

        if (cloud) {
            val bx = cx + core * 0.68f
            val by = cy - core * 0.68f
            canvas.drawCircle(bx, by, core * 0.26f, badgeRim)
            canvas.drawCircle(bx, by, core * 0.19f, badge)
        }
    }

    /** O desenho de dentro do botão para o estado [s] (barras, giro ou microfone), com opacidade [alpha] de 0 a 1. */
    private fun drawContent(canvas: Canvas, s: State, alpha: Float, cx: Float, cy: Float, core: Float) {
        if (alpha <= 0f) return
        val layer = if (alpha < 1f) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (255 * alpha).toInt()) else -1
        if (s == State.PROCESSING) {
            val r = core * 0.5f
            arc.strokeWidth = core * 0.12f
            oval.set(cx - r, cy - r, cx + r, cy + r)
            val angle = (SystemClock.uptimeMillis() % 900) / 900f * 360f
            if (style == "color" && cleanProgress > 0f) arc.color = ColorUtils.blendARGB(0xFFFFFFFF.toInt(), badge.color, cleanProgress.coerceIn(0f, 1f))
            canvas.drawArc(oval, angle, 270f, false, arc)
            arc.color = 0xFFFFFFFF.toInt()
            val p = cleanProgress
            val breathe = 0.78f + 0.22f * sin(SystemClock.uptimeMillis() / 420.0).toFloat()
            if (style == "ring" && p > 0f) {
                // Anel azul que nasce do giro, se expande até perto da borda e "respira" de leve.
                ring.strokeWidth = core * 0.07f
                ring.alpha = (255 * p * breathe).toInt()
                canvas.drawCircle(cx, cy, core * (0.5f + 0.31f * p), ring)
            } else if (style == "dot" && p > 0f) {
                // Ponto azul no centro do giro: surge crescendo (com um "pulinho") e pulsa de leve.
                dot.alpha = (255 * p.coerceIn(0f, 1f)).toInt()
                canvas.drawCircle(cx, cy, core * 0.2f * p * (0.92f + 0.08f * breathe), dot)
            }
            postInvalidateOnAnimation()
        } else if (s == State.RECORDING) {
            drawBars(canvas, cx, cy, core)
        } else {
            // The mic glyph is drawn on a 24x24 grid.
            val scale = core * 1.1f / 24f
            matrix.setScale(scale, scale)
            matrix.postTranslate(cx - 12f * scale, cy - 12f * scale)
            micSource.transform(matrix, mic)
            canvas.drawPath(mic, icon)
        }
        if (layer >= 0) canvas.restoreToCount(layer)
    }
}

/** A lixeira que aparece ao arrastar o balão: solte o balão em cima dela para ocultá-lo. */
class TrashView(context: Context) : View(context) {
    /** True while the bubble is over the trash can: the lid opens. */
    var active = false
        set(value) {
            if (field == value) return
            field = value
            lidAnim?.cancel()
            lidAnim = ValueAnimator.ofFloat(lid, if (value) 1f else 0f).apply {
                duration = 140
                addUpdateListener { lid = it.animatedValue as Float; invalidate() }
                start()
            }
            invalidate()
        }

    private var lid = 0f // 0 = closed, 1 = open
    private var lidAnim: ValueAnimator? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    // Material "delete" icon split in two so the lid can be rotated (24x24 grid).
    private val bodySource: Path = PathParser.createPathFromPathData("M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12z")
    private val lidSource: Path = PathParser.createPathFromPathData("M19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z")
    private val body = Path()
    private val lidPath = Path()
    private val matrix = Matrix()

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        // The window is bigger than the circle (SPACE) so the grown circle is never clipped by it.
        val half = min(width, height) / 2f / SPACE
        val r = half * (if (active) 0.95f else 0.78f)
        fill.color = if (active) 0xF0E5484D.toInt() else 0xD9202124.toInt()
        canvas.drawCircle(cx, cy, r, fill)
        val scale = r / 24f * (if (active) 1.15f else 1f)
        matrix.setScale(scale, scale)
        matrix.postTranslate(cx - 12f * scale, cy - 12f * scale)
        bodySource.transform(matrix, body)
        canvas.drawPath(body, icon)
        // Lid: hinged at its left end, tilts up and out when open.
        lidSource.transform(matrix, lidPath)
        val m2 = Matrix()
        m2.postRotate(-28f * lid, cx + (5f - 12f) * scale, cy + (6f - 12f) * scale)
        m2.postTranslate(0f, -1.2f * scale * lid)
        lidPath.transform(m2)
        canvas.drawPath(lidPath, icon)
    }

    companion object {
        /** Window size divided by the circle's own diameter at rest. */
        const val SPACE = 1.5f
    }
}

/** Drop target shown while dragging the bubble: dropping on it switches the engine (device/cloud). */
class EngineView(context: Context) : View(context) {
    /** True while the bubble is over this target. */
    var active = false
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** The engine the drop would switch TO: true = cloud icon, false = phone icon. */
    var toCloud = true
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val cloudSource: Path = PathParser.createPathFromPathData(
        "M19.35,10.04C18.67,6.59 15.64,4 12,4 9.11,4 6.6,5.64 5.35,8.04 2.34,8.36 0,10.91 0,14c0,3.31 2.69,6 6,6h13c2.76,0 5,-2.24 5,-5 0,-2.64 -2.05,-4.78 -4.65,-4.96z",
    )
    private val phoneSource: Path = PathParser.createPathFromPathData(
        "M17,1.01L7,1c-1.1,0 -2,0.9 -2,2v18c0,1.1 0.9,2 2,2h10c1.1,0 2,-0.9 2,-2V3c0,-1.1 -0.9,-1.99 -2,-1.99zM17,19H7V5h10v14z",
    )
    private val path = Path()
    private val matrix = Matrix()

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val half = min(width, height) / 2f / TrashView.SPACE
        val r = half * (if (active) 0.95f else 0.78f)
        fill.color = if (active) 0xF03B82F6.toInt() else 0xD9202124.toInt()
        canvas.drawCircle(cx, cy, r, fill)
        val scale = r / 24f * (if (active) 1.15f else 1f)
        matrix.setScale(scale, scale)
        matrix.postTranslate(cx - 12f * scale, cy - 12f * scale)
        (if (toCloud) cloudSource else phoneSource).transform(matrix, path)
        canvas.drawPath(path, icon)
    }
}

/** Alvo da engrenagem: soltar o balão nele abre as configurações do app. A engrenagem gira ao receber o balão. */
class SettingsView(context: Context) : View(context) {
    /** True while the bubble is over this target. */
    var active = false
        set(value) {
            if (field == value) return
            field = value
            spin?.cancel()
            spin = ValueAnimator.ofFloat(turn, if (value) 1f else 0f).apply {
                duration = 320
                interpolator = DecelerateInterpolator()
                addUpdateListener { turn = it.animatedValue as Float; invalidate() }
                start()
            }
            invalidate()
        }

    /** 0..1: quanto a engrenagem já girou (até [TURN_DEGREES]). */
    private var turn = 0f
    private var spin: ValueAnimator? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    // Material "settings" icon (24x24 grid).
    private val gearSource: Path = PathParser.createPathFromPathData(
        "M19.14,12.94c0.04,-0.3 0.06,-0.61 0.06,-0.94c0,-0.32 -0.02,-0.64 -0.07,-0.94l2.03,-1.58c0.18,-0.14 0.23,-0.41 0.12,-0.61l-1.92,-3.32c-0.12,-0.22 -0.37,-0.29 -0.59,-0.22l-2.39,0.96c-0.5,-0.38 -1.03,-0.7 -1.62,-0.94L14.4,2.81c-0.04,-0.24 -0.24,-0.41 -0.48,-0.41h-3.84c-0.24,0 -0.43,0.17 -0.47,0.41L9.25,5.35C8.66,5.59 8.12,5.92 7.63,6.29L5.24,5.33c-0.22,-0.08 -0.47,0 -0.59,0.22L2.74,8.87C2.62,9.08 2.66,9.34 2.86,9.48l2.03,1.58C4.84,11.36 4.8,11.69 4.8,12s0.02,0.64 0.07,0.94l-2.03,1.58c-0.18,0.14 -0.23,0.41 -0.12,0.61l1.92,3.32c0.12,0.22 0.37,0.29 0.59,0.22l2.39,-0.96c0.5,0.38 1.03,0.7 1.62,0.94l0.36,2.54c0.05,0.24 0.24,0.41 0.48,0.41h3.84c0.24,0 0.44,-0.17 0.47,-0.41l0.36,-2.54c0.59,-0.24 1.13,-0.56 1.62,-0.94l2.39,0.96c0.22,0.08 0.47,0 0.59,-0.22l1.92,-3.32c0.12,-0.22 0.07,-0.47 -0.12,-0.61L19.14,12.94zM12,15.6c-1.98,0 -3.6,-1.62 -3.6,-3.6s1.62,-3.6 3.6,-3.6s3.6,1.62 3.6,3.6S13.98,15.6 12,15.6z",
    )
    private val path = Path()
    private val matrix = Matrix()

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val half = min(width, height) / 2f / TrashView.SPACE
        val r = half * (if (active) 0.95f else 0.78f)
        fill.color = if (active) 0xF08B5CF6.toInt() else 0xD9202124.toInt()
        canvas.drawCircle(cx, cy, r, fill)
        val scale = r / 24f * (if (active) 1.15f else 1f)
        matrix.setScale(scale, scale)
        matrix.postTranslate(cx - 12f * scale, cy - 12f * scale)
        gearSource.transform(matrix, path)
        canvas.save()
        canvas.rotate(TURN_DEGREES * turn, cx, cy)
        canvas.drawPath(path, icon)
        canvas.restore()
    }

    companion object {
        const val TURN_DEGREES = 90f
    }
}

/** Small timer buttons that appear on an arc above the trash while the bubble hovers over it. */
class OrbitView(context: Context) : View(context) {
    /** Index of the button the bubble is over (-1 = none). */
    var hover = -1
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    /** 0..1: buttons fly out from the trash while this grows. */
    private var appear = 0f
    private var anim: ValueAnimator? = null
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val num = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        textSize = 15f * d
    }
    private val unit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 9f * d
    }

    fun setShown(show: Boolean) {
        anim?.cancel()
        anim = ValueAnimator.ofFloat(appear, if (show) 1f else 0f).apply {
            duration = if (show) 240 else 140
            addUpdateListener { appear = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val ox = width / 2f
        val oy = ORIGIN_Y_DP * d // the trash center, inside this window
        for (i in MINUTES.indices) {
            val a = Math.toRadians(ANGLES[i])
            val dist = RADIUS_DP * d * appear
            val x = ox + (dist * Math.cos(a)).toFloat()
            val y = oy - (dist * Math.sin(a)).toFloat()
            val on = i == hover
            val r = CHIP_DP * d * (if (on) 1.2f else 1f) * (0.5f + 0.5f * appear)
            fill.color = if (on) 0xF0F59E0B.toInt() else 0xD9202124.toInt()
            fill.alpha = (fill.alpha * appear).toInt()
            canvas.drawCircle(x, y, r, fill)
            val m = MINUTES[i]
            val big = if (m >= 60) (m / 60).toString() else m.toString()
            num.alpha = (255 * appear).toInt()
            unit.alpha = (255 * appear).toInt()
            canvas.drawText(big, x, y + 3f * d, num)
            canvas.drawText(if (m >= 60) "h" else "min", x, y + 13f * d, unit)
        }
    }

    companion object {
        val MINUTES = intArrayOf(5, 15, 30, 45, 60)
        val ANGLES = doubleArrayOf(140.0, 115.0, 90.0, 65.0, 40.0)
        const val RADIUS_DP = 120f
        const val CHIP_DP = 22f
        /** Window geometry (dp): the trash center sits ORIGIN_Y_DP below the window's top. */
        const val WIDTH_DP = 300
        const val HEIGHT_DP = 160
        const val ORIGIN_Y_DP = 150f
    }
}

private const val BARS = 5
