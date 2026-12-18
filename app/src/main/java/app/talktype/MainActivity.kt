@file:OptIn(ExperimentalMaterial3Api::class)

package app.talktype

import android.Manifest
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.MotionEvent
import android.view.Window
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Bumped every time the app screen resumes, so fields that the service can change reload themselves. */
private val LocalResumeTick = androidx.compose.runtime.compositionLocalOf { 0 }

class MainActivity : ComponentActivity() {
    private var resumeTick by mutableStateOf(0)

    /** Um áudio ou vídeo compartilhado de outro app: fica esperando o usuário confirmar na tela. */
    private fun handleShare(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val uri = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (uri != null) pendingFile = PendingFile(uri, displayName(this, uri))
        i.action = null // não processa de novo quando a tela é recriada
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleShare(intent)
        enableEdgeToEdge()
        setContent {
            val ctx = LocalContext.current
            val dark = isSystemInDarkTheme()
            val colors = when {
                Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalResumeTick provides resumeTick) {
                MaterialTheme(colorScheme = colors) { App() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        AppLang.refresh()
        resumeTick++
        PerfLog.log("app", "tela aberta (onResume)")
    }

    override fun onPause() {
        PerfLog.log("app", "tela em segundo plano (onPause)")
        super.onPause()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (!PerfLog.enabled) return super.dispatchTouchEvent(ev)
        val t0 = SystemClock.elapsedRealtime()
        val handled = super.dispatchTouchEvent(ev)
        val took = SystemClock.elapsedRealtime() - t0
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                PerfLog.log("toque", "${MotionEvent.actionToString(ev.actionMasked)} x=${ev.x.toInt()} y=${ev.y.toInt()}")
        }
        if (took >= 8) PerfLog.log("toque lento", "${MotionEvent.actionToString(ev.actionMasked)} levou ${took}ms para ser tratado")
        return handled
    }
}

private val perfHandler by lazy { Handler(HandlerThread("godspeak-perf").also { it.start() }.looper) }

private fun frameListener(tag: String) = Window.OnFrameMetricsAvailableListener { _, fm, dropped ->
    fun ms(id: Int) = fm.getMetric(id) / 1_000_000f
    PerfLog.frame(
        tag,
        ms(FrameMetrics.TOTAL_DURATION), ms(FrameMetrics.INPUT_HANDLING_DURATION), ms(FrameMetrics.ANIMATION_DURATION),
        ms(FrameMetrics.LAYOUT_MEASURE_DURATION), ms(FrameMetrics.DRAW_DURATION), ms(FrameMetrics.SYNC_DURATION),
        ms(FrameMetrics.COMMAND_ISSUE_DURATION), ms(FrameMetrics.SWAP_BUFFERS_DURATION), ms(FrameMetrics.UNKNOWN_DELAY_DURATION),
    )
    if (dropped > 0) PerfLog.log("quadros perdidos", "$tag: $dropped quadro(s) descartado(s)")
}

private fun Context.findActivity(): ComponentActivity? {
    var c: Context = this
    while (c is android.content.ContextWrapper) {
        if (c is ComponentActivity) return c
        c = c.baseContext
    }
    return null
}

/** Onde cada seção está na tela (só preenchido com o registro ligado). */
private val sectionBounds = HashMap<String, Pair<Int, Int>>()

private fun visibleSections(screenH: Int): String =
    synchronized(sectionBounds) {
        sectionBounds.entries
            .filter { it.value.first + it.value.second > 0 && it.value.first < screenH }
            .sortedBy { it.value.first }
            .joinToString(", ") { "${it.key}(${it.value.first}..${it.value.first + it.value.second})" }
    }

private fun Context.micGranted() =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** Samsung freezes idle background apps, which stops the floating button from noticing the keyboard. */
private fun Context.staysAwake() =
    getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

private fun Context.bubbleEnabled(): Boolean {
    val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    val mine = ComponentName(this, DictationService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == mine }
}

@Composable
private fun App() {
    val ctx = LocalContext.current
    var mic by remember { mutableStateOf(ctx.micGranted()) }
    var bubble by remember { mutableStateOf(ctx.bubbleEnabled()) }
    var awake by remember { mutableStateOf(ctx.staysAwake()) }
    var engine by remember { mutableStateOf(Prefs.engine) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        engine = Prefs.engine // may have been switched from the floating button
        mic = ctx.micGranted()
        bubble = ctx.bubbleEnabled()
        awake = ctx.staysAwake()
    }
    // Lets the user pick where to save the diagnostic log as a .txt file.
    val saveLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val ok = runCatching {
                PerfLog.refreshCount()
                ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(PerfLog.dump().toByteArray(Charsets.UTF_8)) } != null
            }.getOrDefault(false)
            Toast.makeText(
                ctx,
                if (ok) tr("Registro salvo", "Log saved") else tr("Não consegui salvar o registro", "Could not save the log"),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mic = ctx.micGranted()
    }

    var apiKey by remember { mutableStateOf(Prefs.apiKey) }
    var cleanup by remember { mutableStateOf(Prefs.cleanup) }

    // Cada aba lembra até onde foi rolada.
    var tab by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    val scrolls = remember { List(5) { androidx.compose.foundation.ScrollState(0) } }
    val scroll = scrolls[tab]
    SideEffect { PerfLog.recomposed("App (tela inteira)") }
    val screenH = ctx.resources.displayMetrics.heightPixels
    DisposableEffect(PerfLog.enabled) {
        val window = ctx.findActivity()?.window
        var listener: Window.OnFrameMetricsAvailableListener? = null
        if (PerfLog.enabled && window != null) {
            listener = frameListener("tela")
            window.addOnFrameMetricsAvailableListener(listener, perfHandler)
        }
        onDispose { listener?.let { window?.removeOnFrameMetricsAvailableListener(it) } }
    }
    LaunchedEffect(PerfLog.enabled, tab) {
        if (!PerfLog.enabled) return@LaunchedEffect
        launch {
            snapshotFlow { scroll.isScrollInProgress }.collect {
                PerfLog.log("rolagem", (if (it) "começou" else "parou") + " em y=${scroll.value}/${scroll.maxValue}")
            }
        }
        var last = 0L
        snapshotFlow { scroll.value }.collect { v ->
            val now = SystemClock.elapsedRealtime()
            if (now - last >= 200) {
                last = now
                PerfLog.log("rolagem", "y=$v visíveis: ${visibleSections(screenH)}")
            }
        }
    }
    // Developer-mode style secret: 8 taps on the title show or hide the diagnostics block.
    var diagVisible by remember { mutableStateOf(Prefs.diagVisible) }
    var titleTaps by remember { mutableStateOf(0) }
    val tapToast = remember { arrayOfNulls<Toast>(1) }
    val titleCtx = LocalContext.current
    fun showTapToast(msg: String) {
        tapToast[0]?.cancel()
        tapToast[0] = Toast.makeText(titleCtx, msg, Toast.LENGTH_SHORT).also { it.show() }
    }
    val rootFocus = androidx.compose.ui.platform.LocalFocusManager.current
    val tabs = listOf(
        tr("Ditado", "Dictation"),
        tr("Texto", "Text"),
        tr("IA e nuvem", "AI & cloud"),
        tr("Botão", "Button"),
        tr("Histórico", "History"),
    )
    // Um arquivo chegou (compartilhado de outro app): vai direto para a aba onde ele é transcrito.
    val hasPendingFile = pendingFile != null
    LaunchedEffect(hasPendingFile) { if (hasPendingFile) tab = TAB_HISTORY }
    var langDialog by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "GodSpeak",
                        Modifier.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            titleTaps++
                            if (titleTaps >= 8) {
                                titleTaps = 0
                                diagVisible = !diagVisible
                                Prefs.diagVisible = diagVisible
                                if (!diagVisible) PerfLog.setEnabled(titleCtx, false)
                                showTapToast(if (diagVisible) tr("Opções de diagnóstico liberadas", "Diagnostic options unlocked") else tr("Opções de diagnóstico ocultas", "Diagnostic options hidden"))
                            } else if (titleTaps >= 2) {
                                val left = 8 - titleTaps
                                showTapToast(
                                    (if (diagVisible) tr("Faltam $left toques para ocultar o diagnóstico", "$left more taps to hide diagnostics")
                                    else tr("Faltam $left toques para liberar o diagnóstico", "$left more taps to unlock diagnostics")),
                                )
                            }
                        },
                    )
                },
                actions = {
                    androidx.compose.material3.IconButton(onClick = { langDialog = true }) {
                        androidx.compose.material3.Icon(
                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_settings),
                            contentDescription = tr("Configurações", "Settings"),
                        )
                    }
                },
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                androidx.compose.material3.NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    val colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.primary,
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    tabs.forEachIndexed { i, label ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i },
                            icon = { TabIcon(i) },
                            label = {
                                Text(
                                    label,
                                    maxLines = 1,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (tab == i) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            },
                            alwaysShowLabel = true,
                            colors = colors,
                        )
                    }
                }
            }
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .consumeWindowInsets(pad)
                .imePadding()
                .pointerInput(Unit) { detectTapGestures(onTap = { rootFocus.clearFocus() }) }
                .verticalScroll(scroll)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Se falta uma permissão, o aviso aparece no topo de qualquer aba (na aba Ditado já há a seção completa).
            if (tab != TAB_DICTATION && (!mic || !bubble || !awake)) {
                Section(tr("Falta configurar", "Setup needed")) {
                    SetupRows(mic, bubble, awake, onlyMissing = true) { askPermissions.launch(micPermissions()) }
                }
            }
            when (tab) {
                TAB_DICTATION -> DictationTab(mic, bubble, awake, { askPermissions.launch(micPermissions()) }, engine, { engine = it; Prefs.engine = it }, apiKey)
                TAB_TEXT -> TextTab()
                TAB_CLOUD -> CloudTab(apiKey, { apiKey = it; Prefs.apiKey = it }, cleanup, { cleanup = it; Prefs.cleanup = it })
                TAB_BUBBLE -> BubbleTab(diagVisible) { saveLog.launch("godspeak-registro.txt") }
                else -> {
                    FileSection()
                    HistorySection()
                }
            }
        }
    }
    if (langDialog) SettingsDialog { langDialog = false }
}

private const val TAB_DICTATION = 0
private const val TAB_TEXT = 1
private const val TAB_CLOUD = 2
private const val TAB_BUBBLE = 3
private const val TAB_HISTORY = 4

private fun micPermissions(): Array<String> {
    val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
    return wanted.toTypedArray()
}

private sealed interface UpdateState {
    object Idle : UpdateState
    object Checking : UpdateState
    object UpToDate : UpdateState
    data class Available(val release: Updater.Release) : UpdateState
    data class Downloading(val percent: Int) : UpdateState
    object NeedPermission : UpdateState
    object Installing : UpdateState
    data class Failed(val message: String) : UpdateState
}

/** Configurações do app (a engrenagem do topo): idioma, versão e atualização. Valem para o app inteiro, por isso ficam fora das abas. */
@Composable
private fun SettingsDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var appLang by remember { mutableStateOf(Prefs.appLanguage) }
    var update by remember { mutableStateOf<UpdateState>(UpdateState.Idle) }
    val current = remember { Updater.currentVersion(ctx) }

    fun check() {
        update = UpdateState.Checking
        scope.launch {
            update = try {
                val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Updater.latest() }
                if (r != null && Updater.isNewer(r.version, current)) UpdateState.Available(r) else UpdateState.UpToDate
            } catch (e: Exception) {
                UpdateState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun installNow(r: Updater.Release) {
        if (!Updater.canInstall(ctx)) {
            // O Android exige liberar, uma vez, "instalar apps desconhecidos" para o GodSpeak.
            update = UpdateState.NeedPermission
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        update = UpdateState.Downloading(0)
        scope.launch {
            update = try {
                val apk = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    Updater.download(ctx, r) { pct -> update = UpdateState.Downloading(pct) }
                }
                Updater.install(ctx, apk)
                UpdateState.Installing
            } catch (e: Exception) {
                UpdateState.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(tr("Configurações", "Settings")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr("Idioma do aplicativo", "App language"), style = MaterialTheme.typography.titleSmall)
                listOf(AppLang.AUTO to tr("Automático", "Automatic"), AppLang.PT to "Português (Brasil)", AppLang.EN to "English").forEach { (id, name) ->
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            if (appLang != id) {
                                appLang = id
                                Prefs.appLanguage = id
                                AppLang.refresh()
                                ctx.findActivity()?.recreate()
                            }
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = appLang == id, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(name)
                    }
                }
                Hint(tr("Automático segue o idioma do celular: português se for português, senão inglês.", "Automatic follows the phone language: Portuguese if the phone is in Portuguese, otherwise English."))

                Spacer(Modifier.height(10.dp))
                Text(tr("Versão", "Version"), style = MaterialTheme.typography.titleSmall)
                Text(tr("Versão atual: $current", "Current version: $current"))
                val st = update
                val busy = st is UpdateState.Checking || st is UpdateState.Downloading || st is UpdateState.Installing
                val label = when (st) {
                    is UpdateState.Available -> tr("Baixar e instalar a ${st.release.version}", "Download and install ${st.release.version}")
                    is UpdateState.Checking -> tr("Verificando…", "Checking…")
                    is UpdateState.Downloading -> tr("Baixando… ${st.percent}%", "Downloading… ${st.percent}%")
                    is UpdateState.Installing -> tr("Instalando…", "Installing…")
                    else -> tr("Verificar atualizações", "Check for updates")
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = { if (st is UpdateState.Available) installNow(st.release) else check() },
                ) { Text(label) }
                if (st is UpdateState.Downloading) {
                    androidx.compose.material3.LinearProgressIndicator(progress = { st.percent / 100f }, modifier = Modifier.fillMaxWidth())
                }
                when (st) {
                    is UpdateState.UpToDate -> Hint(tr("Você já está na versão mais recente.", "You are on the latest version."))
                    is UpdateState.Available -> Hint(tr("Há uma versão nova: ${st.release.version}.", "A new version is available: ${st.release.version}."))
                    is UpdateState.NeedPermission -> Hint(
                        tr("Libere \"Permitir desta fonte\" para o GodSpeak na tela que abriu, volte e toque de novo.", "Turn on \"Allow from this source\" for GodSpeak in the screen that opened, come back and tap again."),
                        warn = true,
                    )
                    is UpdateState.Installing -> Hint(tr("Confirme a instalação na janela do Android. O app reinicia ao terminar.", "Confirm the install in the Android window. The app restarts when it finishes."))
                    is UpdateState.Failed -> Hint(tr("Não deu certo: ${st.message}", "Did not work: ${st.message}"), warn = true)
                    else -> Unit
                }
            }
        },
        confirmButton = { CloseButton(tr("Fechar", "Close")) { onClose() } },
    )
}

/** Permissões do app. Com [onlyMissing], mostra só o que ainda falta (o aviso que aparece em todas as abas). */
@Composable
private fun SetupRows(mic: Boolean, bubble: Boolean, awake: Boolean, onlyMissing: Boolean, onAllowMic: () -> Unit) {
    val ctx = LocalContext.current
    if (!onlyMissing || !mic) StatusRow(tr("Microfone", "Microphone"), mic, tr("Permitir", "Allow")) { onAllowMic() }
    if (!onlyMissing || !bubble) {
        StatusRow(tr("Botão flutuante", "Floating button"), bubble, tr("Ativar", "Enable")) {
            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }
    if (!onlyMissing || !awake) {
        StatusRow(tr("Manter ativo em segundo plano", "Keep running in the background"), awake, tr("Permitir", "Allow")) {
            ctx.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")),
            )
        }
    }
    if (!awake) Hint(tr("Sem isso o celular pausa o GodSpeak depois de alguns segundos e o botão flutuante deixa de aparecer.", "Without this, the phone pauses GodSpeak after a few seconds and the floating button stops appearing."), warn = true)
    if (!bubble) {
        Hint(tr("Em Acessibilidade, abra Apps instalados, escolha \"Botão flutuante do GodSpeak\" e ative.", "In Accessibility, open Installed apps, pick \"GodSpeak floating button\" and turn it on."))
    }
}

private enum class SortKey {
    RECOMMENDED, ACCURACY, SPEED, SIZE;

    val label get() = when (this) {
        RECOMMENDED -> tr("Recomendado", "Recommended")
        ACCURACY -> tr("Mais preciso", "Most accurate")
        SPEED -> tr("Mais rápido", "Fastest")
        SIZE -> tr("Menor", "Smallest")
    }
}

private val ptBr get() = if (AppLang.isPt) Locale("pt", "BR") else Locale.US
private fun pct(v: Float) = "%.2f%%".format(ptBr, v)
private fun times(v: Float) = "%.1f×".format(ptBr, v)
private fun gb(mb: Long) = "%.1f GB".format(ptBr, mb / 1000f)
private fun langName(code: String) = FILTER_LANGUAGES.firstOrNull { it.first == code }?.second ?: code

private fun accuracyLabel(error: Float) = when {
    error <= 5f -> tr("Excelente", "Excellent")
    error <= 8f -> tr("Boa", "Good")
    error <= 15f -> tr("Regular", "Fair")
    else -> tr("Fraca", "Weak")
}

private fun speedLabel(x: Float) = when {
    x >= 15f -> tr("Muito rápido", "Very fast")
    x >= 5f -> tr("Rápido", "Fast")
    x >= 1.5f -> tr("Médio", "Medium")
    else -> tr("Lento", "Slow")
}

private fun sortValue(m: LocalModel, key: SortKey, lang: String): Float = when (key) {
    SortKey.RECOMMENDED -> m.errors[lang] ?: Float.MAX_VALUE // only used as a tie-break fallback; see [recommendedId]
    SortKey.ACCURACY -> m.errors[lang] ?: Float.MAX_VALUE
    SortKey.SPEED -> if (m.speed > 0f) -m.speed else Float.MAX_VALUE
    SortKey.SIZE -> m.sizeMb.toFloat()
}

/** O critério de desempate é automático: precisão desempata por velocidade e o resto desempata por precisão. */
private fun tieBreak(key: SortKey) = if (key == SortKey.ACCURACY || key == SortKey.RECOMMENDED) SortKey.SPEED else SortKey.ACCURACY

/**
 * The recommended model for [lang]: among the models that understand it and have a measured error,
 * the one with the highest accuracy score + speed score. A tie goes to the lower error, then the smaller download.
 */
private fun recommendedId(lang: String): String? =
    ModelStore.catalog
        .filter { it.supports(lang) && it.errors[lang] != null && it.speed > 0f }
        .sortedWith(
            compareByDescending<LocalModel> { (accuracyScore(it.errors[lang]) ?: 0f) + speedScore(it.speed) }
                .thenBy { it.errors[lang] ?: Float.MAX_VALUE }
                .thenBy { it.sizeMb },
        )
        .firstOrNull()?.id

@Composable
internal fun ChipRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** Nota de 0 a 1 para a precisão. Parte do erro (menor é melhor) e espalha as notas para dar para comparar. */
private fun accuracyScore(error: Float?): Float? =
    error?.let { (1f - kotlin.math.sqrt(it / 40f)).coerceIn(0f, 1f) }

/** Nota de 0 a 1 para a velocidade, em escala logarítmica. */
private fun speedScore(x: Float): Float =
    if (x <= 0f) 0f else ((kotlin.math.log10(x) + 0.3f) / 1.95f).coerceIn(0f, 1f)

/** RAM do celular lida do sistema: total físico e o que está livre agora (swap/RAM virtual não conta, é lento). */
private data class RamInfo(val totalMb: Long, val freeMb: Long)

/**
 * Aviso de RAM para um modelo, ou null quando cabe bem. Compara a RAM estimada do modelo com a RAM
 * total e com a RAM livre neste momento; se o sistema não informar, não avisa nada.
 */
private fun ramWarning(m: LocalModel, ram: RamInfo): String? {
    if (ram.totalMb <= 0 || m.ramMb <= 0) return null
    val need = gb(m.ramMb.toLong())
    return when {
        m.ramMb > ram.totalMb * 0.6 ->
            tr("Muito pesado para este celular: o modelo usa ~$need de RAM e o celular tem ${gb(ram.totalMb)} no total.", "Too heavy for this phone: the model uses ~$need of RAM and the phone has ${gb(ram.totalMb)} in total.")
        ram.freeMb > 0 && m.ramMb > ram.freeMb * 0.8 ->
            tr("Pesado agora: o modelo usa ~$need de RAM e só há ${gb(ram.freeMb)} livres. Feche outros apps antes de ditar.", "Heavy right now: the model uses ~$need of RAM and only ${gb(ram.freeMb)} is free. Close other apps before dictating.")
        else -> null
    }
}

/** Aviso de espaço em disco para baixar [m]; só vale para modelo ainda não instalado. Deixa 200 MB de folga. */
private fun storageWarning(m: LocalModel, freeMb: Long, installed: Boolean): String? {
    if (installed || freeMb <= 0 || m.sizeMb + 200 <= freeMb) return null
    return tr("Sem espaço para baixar: precisa de ${gb((m.sizeMb + 200).toLong())} e só há ${gb(freeMb)} livres.", "Not enough space to download: needs ${gb((m.sizeMb + 200).toLong())} and only ${gb(freeMb)} is free.")
}

/** "Precisão ●●●●○": cinco bolinhas, só texto, então é barato de desenhar. */
@Composable
private fun Dots(label: String, score: Float?) {
    val n = score?.let { (it * 5).roundToInt().coerceIn(0, 5) }
    val on = MaterialTheme.colorScheme.primary
    val off = MaterialTheme.colorScheme.outlineVariant
    Text(
        buildAnnotatedString {
            append("$label ")
            if (n == null) {
                append("—")
            } else {
                withStyle(SpanStyle(color = on)) { append("●".repeat(n)) }
                withStyle(SpanStyle(color = off)) { append("●".repeat(5 - n)) }
            }
        },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ModelRow(
    m: LocalModel,
    scoreLang: String,
    isInstalled: Boolean,
    downloading: Float?,
    isSelected: Boolean,
    recommended: Boolean,
    warnings: List<String>,
    onUse: () -> Unit,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onInfo: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onInfo).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f, fill = false))
                if (recommended) {
                    Text(
                        "★ " + tr("Recomendado", "Recommended"),
                        Modifier.padding(start = 8.dp)
                            .background(MaterialTheme.colorScheme.primaryContainer, androidx.compose.foundation.shape.RoundedCornerShape(50))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                    )
                }
                if (isSelected) {
                    Text(tr("  ✓ em uso", "  ✓ in use"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            val pt = if (m.supports("pt")) "✓" else "✗"
            val en = if (m.supports("en")) "✓" else "✗"
            Text(
                tr("${m.langCount()} idiomas · PT $pt · EN $en · ${m.sizeMb} MB", "${m.langCount()} languages · PT $pt · EN $en · ${m.sizeMb} MB"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Dots(tr("Precisão", "Accuracy"), accuracyScore(m.errors[scoreLang]))
                Dots(tr("Velocidade", "Speed"), speedScore(m.speed))
            }
            Text(
                tr("Detalhes ›", "Details ›"),
                Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            warnings.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
            if (downloading != null) {
                LinearProgressIndicator(progress = { downloading }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        Spacer(Modifier.width(8.dp))
        when {
            downloading != null -> OutlinedButton(onClick = onCancel, modifier = Modifier.height(36.dp), contentPadding = BUTTON_PAD) {
                Text(tr("${(downloading * 100).toInt()}% · Cancelar", "${(downloading * 100).toInt()}% · Cancel"), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            isInstalled && isSelected -> {}
            isInstalled -> FilledTonalButton(onClick = onUse) { Text(tr("Usar", "Use")) }
            else -> OutlinedButton(onClick = onDownload) { Text(tr("Baixar", "Download")) }
        }
    }
}

@Composable
private fun ModelList() {
    SideEffect { PerfLog.recomposed("Lista de modelos (resumo)") }
    val ctx = LocalContext.current
    val installed by ModelStore.installed.collectAsState()
    val progress by ModelStore.progress.collectAsState()
    val error by ModelStore.lastError.collectAsState()
    var selected by remember { mutableStateOf(Prefs.localModel) }
    // The first finished download selects itself.
    if (selected.isEmpty() && Prefs.localModel.isNotEmpty()) selected = Prefs.localModel

    val prefLang = Prefs.language.trim().lowercase().take(2)
    var filter by remember { mutableStateOf(if (FILTER_LANGUAGES.any { it.first == prefLang }) prefLang else "") }
    var sortBy by remember { mutableStateOf(SortKey.RECOMMENDED) }
    var infoModel by remember { mutableStateOf<LocalModel?>(null) }
    var showHelp by remember { mutableStateOf(false) }
    var showPicker by remember { mutableStateOf(false) }
    val ram = remember(showPicker) {
        val info = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        RamInfo(info.totalMem / 1_000_000L, info.availMem / 1_000_000L)
    }
    // Idioma usado para medir a precisão: o do filtro, ou o configurado no app.
    val scoreLang = filter.ifEmpty { prefLang.ifEmpty { "pt" } }
    // Recommendation language: the chosen filter, or in "All" the app/phone language (Portuguese or English).
    val recLang = filter.ifEmpty { if (AppLang.isPt) "pt" else "en" }
    val recId = remember(recLang) { recommendedId(recLang) }
    val freeMb = remember(showPicker, installed, progress.isEmpty()) { ctx.filesDir.usableSpace / 1_000_000L }
    val models = remember(filter, sortBy, scoreLang, recId) {
        ModelStore.catalog
            .filter { filter.isEmpty() || it.supports(filter) }
            .sortedWith(
                compareBy<LocalModel> { if (sortBy == SortKey.RECOMMENDED && it.id == recId) 0 else 1 }
                    .thenBy { sortValue(it, if (sortBy == SortKey.RECOMMENDED) SortKey.ACCURACY else sortBy, scoreLang) }
                    .thenBy { sortValue(it, tieBreak(if (sortBy == SortKey.RECOMMENDED) SortKey.ACCURACY else sortBy), scoreLang) },
            )
    }

    // Na tela principal fica só um resumo; a lista completa abre em tela própria (e só desenha o que está visível).
    val current = ModelStore.catalog.firstOrNull { it.id == selected && it.id in installed }
    if (current == null) {
        Hint(tr("Nenhum modelo baixado. Para português, comece pelo Parakeet v3 (rápido) ou pelo Whisper Medium/Turbo (mais preciso).", "No model downloaded. For Portuguese, start with Parakeet v3 (fast) or Whisper Medium/Turbo (more accurate)."), warn = true)
    } else {
        Column {
            Text(tr("Modelo em uso", "Model in use"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(current.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Dots(tr("Precisão", "Accuracy"), accuracyScore(current.errors[scoreLang]))
                Dots(tr("Velocidade", "Speed"), speedScore(current.speed))
            }
        }
    }
    error?.let { Hint(it, warn = true) }
    if (progress.isNotEmpty()) Hint(tr("Baixando um modelo. Mantenha o GodSpeak aberto até terminar.", "Downloading a model. Keep GodSpeak open until it finishes."))
    Button(onClick = { showPicker = true }, modifier = Modifier.fillMaxWidth()) {
        Text(if (current == null) tr("Escolher e baixar modelo", "Choose and download a model") else tr("Trocar ou baixar modelos", "Switch or download models"))
    }

    if (showPicker) {
        Dialog(onDismissRequest = { showPicker = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val dialogView = LocalView.current
            val listState = rememberLazyListState()
            DisposableEffect(PerfLog.enabled) {
                val w = (dialogView.parent as? DialogWindowProvider)?.window
                var l: Window.OnFrameMetricsAvailableListener? = null
                if (PerfLog.enabled && w != null) {
                    l = frameListener("lista de modelos")
                    w.addOnFrameMetricsAvailableListener(l, perfHandler)
                }
                PerfLog.log("lista de modelos", "aberta")
                onDispose {
                    l?.let { w?.removeOnFrameMetricsAvailableListener(it) }
                    PerfLog.log("lista de modelos", "fechada")
                }
            }
            LaunchedEffect(PerfLog.enabled) {
                if (!PerfLog.enabled) return@LaunchedEffect
                launch {
                    snapshotFlow { listState.isScrollInProgress }.collect {
                        PerfLog.log("lista de modelos", (if (it) "rolagem começou" else "rolagem parou") + " no item ${listState.firstVisibleItemIndex}")
                    }
                }
                var last = 0L
                snapshotFlow { listState.firstVisibleItemIndex }.collect { i ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - last >= 200) {
                        last = now
                        PerfLog.log("lista de modelos", "primeiro item visível=$i")
                    }
                }
            }
            Surface(Modifier.fillMaxSize()) {
                Scaffold(
                    topBar = {
                        ScreenHeader(tr("Modelos de voz", "Speech models"), tr("Voltar", "Back"), { showPicker = false }, tr("Ajuda", "Help"), { showHelp = true })
                    },
                ) { pad ->
                    LazyColumn(Modifier.padding(pad), state = listState) {
                        item {
                            Column(
                                Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(tr("Idioma", "Language"), style = MaterialTheme.typography.labelLarge)
                                ChipRow {
                                    FilterChip(selected = filter.isEmpty(), onClick = { filter = "" }, label = { Text(tr("Todos", "All")) })
                                    FILTER_LANGUAGES.forEach { (code, name) ->
                                        FilterChip(selected = filter == code, onClick = { filter = code }, label = { Text(name) })
                                    }
                                }
                                Text(tr("Ordenar", "Sort"), style = MaterialTheme.typography.labelLarge)
                                ChipRow {
                                    SortKey.values().forEach { k ->
                                        FilterChip(selected = sortBy == k, onClick = { sortBy = k }, label = { Text(k.label) })
                                    }
                                }
                                Hint(tr("Precisão medida em ${langName(scoreLang)}. Recomendado em ${langName(recLang)}. (Veja \"Ajuda\" no topo.)", "Accuracy measured in ${langName(scoreLang)}. Recommended in ${langName(recLang)}. (See \"Help\" at the top.)"))
                                if (models.size < ModelStore.catalog.size) {
                                    Hint(tr("${ModelStore.catalog.size - models.size} modelo(s) escondido(s) pelo filtro de idioma.", "${ModelStore.catalog.size - models.size} model(s) hidden by the language filter."))
                                }
                                error?.let { Hint(it, warn = true) }
                            }
                        }
                        items(models, key = { it.id }) { m ->
                            val isInstalled = m.id in installed
                            HorizontalDivider()
                            ModelRow(
                                m = m,
                                scoreLang = scoreLang,
                                isInstalled = isInstalled,
                                downloading = progress[m.id],
                                isSelected = selected == m.id && isInstalled,
                                recommended = m.id == recId,
                                warnings = listOfNotNull(
                                    ramWarning(m, ram),
                                    if (progress[m.id] == null) storageWarning(m, freeMb, isInstalled) else null,
                                ),
                                onUse = {
                                    selected = m.id
                                    Prefs.localModel = m.id
                                },
                                onDownload = { ModelStore.download(m) },
                                onCancel = { ModelStore.cancel(m) },
                                onInfo = { infoModel = m },
                            )
                        }
                    }
                }
            }
        }
    }

    infoModel?.let { m ->
        AlertDialog(
            onDismissRequest = { infoModel = null },
            confirmButton = { CloseButton(tr("Fechar", "Close")) { infoModel = null } },
            dismissButton = if (m.id in installed) {
                {
                    DangerButton(tr("Excluir modelo", "Delete model")) {
                        ModelStore.delete(m)
                        if (selected == m.id) {
                            selected = ""
                            Prefs.localModel = ""
                        }
                        infoModel = null
                    }
                }
            } else {
                null
            },
            title = { Text(m.title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(m.description)
                    Text(
                        tr("Idiomas: ", "Languages: ") + if ("*" in m.langs) {
                            tr("99 (todos os do Whisper), incluindo português e inglês.", "99 (all of Whisper's), including Portuguese and English.")
                        } else {
                            m.langs.sorted().joinToString(", ") { it.uppercase().replace('_', '-') } + "."
                        },
                    )
                    val err = m.errors[scoreLang]
                    Text(
                        when {
                            err != null -> tr("Precisão em ${langName(scoreLang)}: ${accuracyLabel(err)}, com ${pct(err)} de erro.", "Accuracy in ${langName(scoreLang)}: ${accuracyLabel(err)}, with ${pct(err)} error.")
                            m.supports(scoreLang) -> tr("Precisão em ${langName(scoreLang)}: sem medição.", "Accuracy in ${langName(scoreLang)}: not measured.")
                            else -> tr("Este modelo não entende ${langName(scoreLang)}.", "This model does not understand ${langName(scoreLang)}.")
                        },
                    )
                    if (m.errors.isNotEmpty()) {
                        Text(tr("Erro por idioma: ", "Error by language: ") + m.errors.entries.joinToString(" · ") { "${it.key} ${pct(it.value)}" })
                    }
                    Text(tr("Velocidade: ${speedLabel(m.speed)}, cerca de ${times(m.speed)} o tempo real num processador de notebook. No celular será menor.", "Speed: ${speedLabel(m.speed)}, about ${times(m.speed)} real time on a laptop processor. On the phone it will be lower."))
                    Text(tr("Download: ${m.sizeMb} MB. RAM estimada: ${gb(m.ramMb.toLong())}.", "Download: ${m.sizeMb} MB. Estimated RAM: ${gb(m.ramMb.toLong())}."))
                    ramWarning(m, ram)?.let { Hint(it, warn = true) }
                    storageWarning(m, freeMb, m.id in installed)?.let { Hint(it, warn = true) }
                }
            },
        )
    }
    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            confirmButton = { CloseButton(tr("Fechar", "Close")) { showHelp = false } },
            title = { Text(tr("Como ler esta lista", "How to read this list")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(tr("As bolinhas vão de 1 a 5 e servem para comparar os modelos entre si: quanto mais bolinhas azuis, melhor.", "The dots go from 1 to 5 and are for comparing models with each other: the more blue dots, the better."))
                    Text(tr("Precisão: vem da taxa de erro de palavras no teste FLEURS, no idioma escolhido. Menos erro = mais bolinhas. Japonês e chinês usam erro de caracteres.", "Accuracy: comes from the word error rate on the FLEURS test, in the chosen language. Less error = more dots. Japanese and Chinese use character error."))
                    Text(tr("Velocidade: quantas vezes mais rápido que o tempo real, medido num processador de notebook. No celular será menor, então use só para comparar.", "Speed: how many times faster than real time, measured on a laptop processor. On the phone it will be lower, so use it only to compare."))
                    Text(tr("Ordenar: \"Recomendado\" (o padrão) põe o modelo recomendado no topo e os outros por precisão. O recomendado é o de maior soma de precisão e velocidade no idioma escolhido; em \"Todos\", vale o idioma do app (português ou inglês). \"Mais preciso\" desempata pela velocidade; \"Mais rápido\" e \"Menor\" desempatam pela precisão.", "Sort: \"Recommended\" (the default) puts the recommended model on top and the rest by accuracy. The recommended one has the highest accuracy + speed total in the chosen language; under \"All\", the app language (Portuguese or English) is used. \"Most accurate\" breaks ties by speed; \"Fastest\" and \"Smallest\" break ties by accuracy."))
                    Text(tr("PT ✓ / ✗ e EN ✓ / ✗ dizem se o modelo entende português e inglês. A RAM é uma estimativa comparada com a RAM total do seu celular.", "PT ✓ / ✗ and EN ✓ / ✗ say whether the model understands Portuguese and English. RAM is an estimate compared with your phone's total RAM."))
                    Text(tr("Detalhes: toque em qualquer linha da lista (onde aparece \"Detalhes ›\") para ver os idiomas, a precisão, a velocidade, a RAM e, se já estiver baixado, excluir o modelo.", "Details: tap any row in the list (where \"Details ›\" appears) to see the languages, accuracy, speed, RAM and, if it is already downloaded, delete the model."))
                    Text(tr("Fonte dos números: models.handy.computer.", "Source of the numbers: models.handy.computer."))
                }
            },
        )
    }
}

/** Espaço reservado para o valor ao lado dos ajustes: cabe "1000 ms" sem mudar de largura entre 0 e 1000. */
private val VALUE_LABEL_WIDTH = 76.dp

/** Título com explicação, valor atual à direita e uma barra de ajuste (mesmo visual dos atrasos do botão flutuante). */
@Composable
private fun SliderSetting(
    title: String,
    help: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LabelWithHelp(title, help, Modifier.weight(1f))
        // Largura fixa e alinhado à direita: o texto ao lado não anda quando o número ganha ou perde dígitos.
        Text(
            valueLabel,
            modifier = Modifier.padding(start = 12.dp).width(VALUE_LABEL_WIDTH),
            textAlign = TextAlign.End,
            maxLines = 1,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    Slider(value = value, onValueChange = onChange, valueRange = range)
}

/**
 * Escolha do microfone. "Automático" é o do celular. Os externos (fone Bluetooth, USB, com fio)
 * aparecem enquanto estão conectados; se o escolhido sumir na hora de gravar, o app usa o do
 * celular sozinho (veja [Mics.prepare]).
 */
@Composable
private fun MicrophoneChooser() {
    val ctx = LocalContext.current
    val am = remember { ctx.getSystemService(AudioManager::class.java) }
    var devices by remember { mutableStateOf(Mics.list(ctx)) }
    var choice by remember { mutableStateOf(Prefs.micChoice) }
    val tick = LocalResumeTick.current
    LaunchedEffect(tick) { devices = Mics.list(ctx) }
    // Atualiza a lista na hora em que um fone conecta ou desconecta.
    DisposableEffect(Unit) {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { devices = Mics.list(ctx) }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { devices = Mics.list(ctx) }
        }
        am.registerAudioDeviceCallback(callback, null)
        onDispose { am.unregisterAudioDeviceCallback(callback) }
    }
    val askBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        devices = Mics.list(ctx)
        if (!granted) {
            Toast.makeText(ctx, tr("Sem a permissão de Bluetooth o app usa o microfone do celular", "Without the Bluetooth permission the app uses the phone's microphone"), Toast.LENGTH_LONG).show()
        }
    }
    val selected = Mics.find(ctx, choice)
    LabelWithHelp(
        tr("Microfone", "Microphone"),
        tr(
            "Escolha de qual microfone o GodSpeak ouve você. \"Automático\" usa o microfone do celular. Fones Bluetooth, com fio ou aparelhos USB aparecem aqui enquanto estiverem conectados.\n\nSe o microfone escolhido não estiver conectado na hora de gravar, o app usa o do celular sozinho, para você nunca ficar sem som. Quando ele reconectar, volta a ser usado.\n\nMicrofone Bluetooth leva cerca de 1 segundo para abrir, então as primeiras palavras podem se perder. A qualidade do som do fone também cai enquanto grava (é assim com o Bluetooth). Para usar um fone Bluetooth, o Android pede a permissão de Bluetooth na primeira vez.",
            "Choose which microphone GodSpeak listens to. \"Automatic\" uses the phone's microphone. Bluetooth headsets, wired headsets and USB devices show up here while connected.\n\nIf the chosen microphone is not connected when recording, the app uses the phone's by itself, so you are never left without sound. When it reconnects, it is used again.\n\nA Bluetooth microphone takes about 1 second to open, so the first words may be lost. The headset sound quality also drops while recording (that is how Bluetooth works). To use a Bluetooth headset, Android asks for the Bluetooth permission the first time.",
        ),
        style = MaterialTheme.typography.titleSmall,
    )
    ChipRow {
        FilterChip(
            selected = choice.isEmpty(),
            onClick = {
                choice = ""
                Prefs.micChoice = ""
            },
            label = { Text(tr("Automático (celular)", "Automatic (phone)")) },
        )
        devices.forEach { d ->
            FilterChip(
                selected = selected != null && Mics.keyOf(d) == Mics.keyOf(selected),
                onClick = {
                    choice = Mics.keyOf(d)
                    Prefs.micChoice = choice
                    if (Mics.isBluetooth(d) && Build.VERSION.SDK_INT >= 31 &&
                        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
                    ) {
                        askBluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                },
                label = { Text(Mics.label(d)) },
            )
        }
        if (choice.isNotEmpty() && selected == null) {
            FilterChip(
                selected = true,
                onClick = {},
                label = { Text(tr("${Mics.nameOfKey(choice)} (desconectado)", "${Mics.nameOfKey(choice)} (disconnected)")) },
            )
        }
    }
    if (choice.isNotEmpty() && selected == null) {
        Hint(tr("O microfone escolhido não está conectado agora: por enquanto o app usa o do celular. Ele volta a ser usado assim que reconectar.", "The selected microphone is not connected right now: the app uses the phone's for now. It is used again as soon as it reconnects."), warn = true)
    }
}

@Composable
internal fun Section(title: String, help: String? = null, content: @Composable () -> Unit) {
    SideEffect { PerfLog.recomposed("Seção $title") }
    Column(
        Modifier.then(
            if (PerfLog.enabled) {
                Modifier.onGloballyPositioned {
                    synchronized(sectionBounds) { sectionBounds[title] = it.positionInRoot().y.roundToInt() to it.size.height }
                }
            } else {
                Modifier
            },
        ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f, fill = false))
            if (help != null) HelpButton(title, help)
        }
        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
        }
    }
}

@Composable
internal fun Hint(text: String, warn: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun StatusRow(label: String, ok: Boolean, action: String, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                if (ok) tr("Pronto", "Ready") else tr("Precisa configurar", "Needs setup"),
                style = MaterialTheme.typography.bodySmall,
                color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
        }
        if (!ok) Button(onClick = onClick) { Text(action) }
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, help: String? = null, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LabelWithHelp(label, help, Modifier.weight(1f).padding(end = 8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/**
 * A text field that writes through to a preference on every edit. It starts locked (readable and
 * copyable, but not editable) so a stray tap can't wipe a setting; tap the padlock to edit. It locks
 * again as soon as it loses focus. When [default] is given and the text differs, a button restores it.
 */
@Composable
private fun PrefField(
    label: String,
    initial: String,
    singleLine: Boolean = true,
    secret: Boolean = false,
    default: String? = null,
    reload: (() -> String)? = null,
    help: String? = null,
    save: (String) -> Unit,
) {
    // Re-read when the app comes back to the foreground: the service may have learned new entries.
    val tick = LocalResumeTick.current
    var value by remember(tick) { mutableStateOf(reload?.invoke() ?: initial) }
    var locked by remember { mutableStateOf(true) }
    val hadFocus = remember { booleanArrayOf(false) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    androidx.compose.runtime.LaunchedEffect(locked) {
        if (!locked) runCatching { focus.requestFocus() }
    }
    Row(verticalAlignment = Alignment.Top) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = {
                value = it
                save(it)
            },
            readOnly = locked,
            label = { Text(label) },
            singleLine = singleLine,
            maxLines = if (singleLine) 1 else 8,
            visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
            trailingIcon = {
                androidx.compose.material3.IconButton(onClick = {
                    if (locked) {
                        locked = false
                    } else {
                        locked = true
                        focusManager.clearFocus()
                    }
                }) { PadlockIcon(open = !locked) }
            },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .onFocusChanged { st ->
                    if (st.isFocused) {
                        hadFocus[0] = true
                    } else if (hadFocus[0]) {
                        hadFocus[0] = false
                        locked = true
                    }
                },
        )
        if (default != null && value != default) {
            OutlinedButton(
                onClick = {
                    value = default
                    save(default)
                },
                modifier = Modifier.height(36.dp),
                contentPadding = BUTTON_PAD,
            ) { Text(tr("Restaurar padrão", "Restore default"), style = MaterialTheme.typography.labelLarge, maxLines = 1) }
        }
    }
    if (help != null) Box(Modifier.padding(top = 10.dp, start = 2.dp)) { HelpButton(label, help) }
    }
}

/** Padlock drawn by hand so it can animate: the shackle lifts when [open] and drops when closed. */
@Composable
private fun PadlockIcon(open: Boolean) {
    val progress by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (open) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(260),
        label = "padlock",
    )
    val color = if (open) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24f
        val lift = 3.5f * u * progress
        drawRoundRect(
            color = color,
            topLeft = androidx.compose.ui.geometry.Offset(4.5f * u, 11f * u),
            size = androidx.compose.ui.geometry.Size(15f * u, 10f * u),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.5f * u),
        )
        val shackle = androidx.compose.ui.graphics.Path().apply {
            moveTo(8f * u, 11f * u - lift)
            lineTo(8f * u, 8f * u - lift)
            arcTo(androidx.compose.ui.geometry.Rect(8f * u, 3.5f * u - lift, 16f * u, 12.5f * u - lift), 180f, 180f, false)
            lineTo(16f * u, 11f * u - lift * 1.6f)
        }
        drawPath(
            shackle,
            color,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.2f * u, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
    }
}

/** "Idiomas que eu falo" (lista com caixinhas) e "Idioma principal" (automático ou um dos marcados). */
@Composable
private fun SpokenLanguages() {
    var spoken by remember { mutableStateOf(Languages.spoken()) }
    var main by remember { mutableStateOf(Prefs.language) }
    var pick by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { pick = true }, modifier = Modifier.weight(1f)) {
            Text(
                tr("Idiomas que eu falo: ", "Languages I speak: ") + Languages.summary(spoken),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HelpButton(
            tr("Idiomas que eu falo", "Languages I speak"),
            tr(
                "Marque os idiomas que você costuma ditar. Eles servem de opções para o \"Idioma principal\": sozinhos, os idiomas marcados não mudam a transcrição, porque nenhum modelo aceita \"português ou inglês\" ao mesmo tempo. Cada modelo usa um idioma fixo ou o automático.\n\nA lista tem os 99 idiomas que o Whisper entende. Use a busca para achar o seu.",
                "Mark the languages you usually dictate. They are the options for the \"Main language\": on their own, the marked languages do not change the transcription, because no model accepts \"Portuguese or English\" at the same time. Each model uses one fixed language or automatic.\n\nThe list has the 99 languages Whisper understands. Use the search to find yours.",
            ),
        )
    }
    LabelWithHelp(
        tr("Idioma principal", "Main language"),
        tr(
            "É o idioma que você manda os modelos usarem. Escolha \"Automático\" ou um dos idiomas marcados em \"Idiomas que eu falo\".\n\nQuem usa esta escolha: a transcrição na nuvem e os modelos Whisper (os multilíngues), SenseVoice e Canary. Com o idioma fixo eles ficam mais precisos e mais rápidos, porque não perdem tempo adivinhando.\n\nEm \"Automático\": a nuvem, o Whisper e o SenseVoice descobrem o idioma sozinhos. O Canary não detecta e usa inglês.\n\nO SenseVoice só entende chinês, inglês, japonês, coreano e cantonês, e o Canary só inglês, espanhol, alemão e francês. Se o seu idioma principal for outro, o SenseVoice fica em automático e o Canary em inglês.\n\nOs modelos Parakeet (que detectam o idioma sozinhos) e os que são só de inglês ignoram esta escolha.\n\nO idioma principal também define em qual idioma a lista de modelos mede a precisão.",
            "It is the language you tell the models to use. Choose \"Automatic\" or one of the languages marked in \"Languages I speak\".\n\nWho uses this choice: cloud transcription and the Whisper (multilingual), SenseVoice and Canary models. With the language fixed they are more accurate and faster, because they do not waste time guessing.\n\nOn \"Automatic\": the cloud, Whisper and SenseVoice detect the language on their own. Canary cannot detect and uses English.\n\nSenseVoice only understands Chinese, English, Japanese, Korean and Cantonese, and Canary only English, Spanish, German and French. If your main language is another one, SenseVoice stays on automatic and Canary on English.\n\nParakeet models (which detect the language on their own) and English-only models ignore this choice.\n\nThe main language also sets the language the model list measures accuracy in.",
        ),
    )
    ChipRow {
        FilterChip(
            selected = main.isEmpty(),
            onClick = {
                main = ""
                Prefs.language = ""
            },
            label = { Text(tr("Automático", "Automatic")) },
        )
        spoken.forEach { code ->
            FilterChip(
                selected = main == code,
                onClick = {
                    main = code
                    Prefs.language = code
                },
                label = { Text(Languages.name(code)) },
            )
        }
    }
    if (pick) {
        LanguagePicker(
            marked = spoken.toSet(),
            onToggle = {
                Languages.toggle(it)
                spoken = Languages.spoken()
                main = Prefs.language
            },
            onClose = { pick = false },
        )
    }
}

/** Tela cheia para marcar os idiomas, com busca pelo nome. */
@Composable
private fun LanguagePicker(marked: Set<String>, onToggle: (String) -> Unit, onClose: () -> Unit) {
    val all = remember { Languages.all().map { it to Languages.name(it) } }
    var query by remember { mutableStateOf("") }
    val shown = remember(query) { all.filter { query.isBlank() || it.second.contains(query, ignoreCase = true) || it.first.equals(query.trim(), ignoreCase = true) } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = { ScreenHeader(tr("Idiomas (${marked.size} marcados)", "Languages (${marked.size} marked)"), tr("Pronto", "Done"), onClose, sideWidth = 100.dp) },
            ) { pad ->
                Column(Modifier.padding(pad)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text(tr("Buscar idioma", "Search language")) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    LazyColumn {
                        items(shown, key = { it.first }) { (code, name) ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onToggle(code) }.padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = code in marked, onCheckedChange = null)
                                Spacer(Modifier.width(12.dp))
                                Text(name, style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class AppItem(val label: String, val pkg: String)

/** Tela cheia para marcar apps. A lista só desenha o que está visível. */
@Composable
private fun AppPicker(marked: Set<String>, onChange: (Set<String>) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var apps by remember { mutableStateOf<List<AppItem>?>(null) }
    var query by remember { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        apps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val pm = ctx.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0)
                .map { AppItem(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
                .filter { it.pkg != ctx.packageName }
                .distinctBy { it.pkg }
                .sortedBy { it.label.lowercase() }
        }
    }
    val shown = remember(apps, query) {
        apps.orEmpty().filter { query.isBlank() || it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true) }
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    ScreenHeader(
                        tr("Apps (${marked.size} marcados)", "Apps (${marked.size} marked)"), tr("Pronto", "Done"), onClose,
                        if (marked.isNotEmpty()) tr("Desmarcar tudo", "Unmark all") else null, { onChange(emptySet()) },
                        sideWidth = 132.dp,
                    )
                },
            ) { pad ->
                Column(Modifier.padding(pad)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text(tr("Buscar app", "Search app")) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    if (apps == null) {
                        Text(tr("Carregando apps...", "Loading apps..."), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    LazyColumn {
                        items(shown, key = { it.pkg }) { app ->
                            val on = app.pkg in marked
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { onChange(if (on) marked - app.pkg else marked + app.pkg) }
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = on, onCheckedChange = null)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                    Text(app.pkg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}


/** Botão que roda um teste real (a mesma chamada que o app usa) e mostra o resultado embaixo. */
@Composable
private fun TestButton(label: String, action: () -> String) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    OutlinedButton(
        enabled = !running,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            running = true
            result = null
            scope.launch {
                val t0 = SystemClock.elapsedRealtime()
                val r = withContext(Dispatchers.IO) { runCatching { action() } }
                val ms = SystemClock.elapsedRealtime() - t0
                result = r.fold(
                    { true to tr("Funcionou em $ms ms. $it", "Worked in $ms ms. $it") },
                    { false to tr("Falhou: ${it.message ?: it.javaClass.simpleName}", "Failed: ${it.message ?: it.javaClass.simpleName}") },
                )
                running = false
            }
        },
    ) { Text(if (running) tr("Testando...", "Testing...") else label) }
    result?.let { (ok, msg) ->
        Text(
            msg,
            style = MaterialTheme.typography.bodySmall,
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
    }
}


internal val BUTTON_PAD = PaddingValues(horizontal = 14.dp, vertical = 0.dp)

/** Padrão visual de todo "Voltar", "Fechar" e "Pronto": botão tonal baixo e compacto. */
@Composable
internal fun CloseButton(label: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = Modifier.height(36.dp), contentPadding = BUTTON_PAD) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Ação destrutiva (excluir): mesmo tamanho dos outros botões, em vermelho suave. */
@Composable
internal fun DangerButton(label: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.height(36.dp),
        contentPadding = BUTTON_PAD,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Cabeçalho das telas cheias: botão de voltar à esquerda, título no meio e uma ação opcional à direita. */
@Composable
internal fun ScreenHeader(
    title: String,
    back: String,
    onBack: () -> Unit,
    action: String? = null,
    onAction: () -> Unit = {},
    sideWidth: androidx.compose.ui.unit.Dp = 84.dp,
) {
    val pad = BUTTON_PAD
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(sideWidth), contentAlignment = Alignment.CenterStart) {
                CloseButton(back, onBack)
            }
            Text(
                title,
                Modifier.weight(1f).padding(horizontal = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Box(Modifier.width(sideWidth), contentAlignment = Alignment.CenterEnd) {
                if (action != null) {
                    OutlinedButton(onClick = onAction, modifier = Modifier.height(36.dp), contentPadding = pad) {
                        Text(action, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
        HorizontalDivider()
    }
}

// =============================================================================================
// Abas. Cada opção mostra só o nome; a explicação completa fica no "?" ao lado (veja HelpUi.kt).
// =============================================================================================

/** Ditado: tudo sobre falar e ser entendido (permissões, motor, idioma, gravação e áudio). */
@Composable
private fun DictationTab(
    mic: Boolean,
    bubble: Boolean,
    awake: Boolean,
    onAllowMic: () -> Unit,
    engine: String,
    onEngine: (String) -> Unit,
    apiKey: String,
) {
    Section(
        tr("Permissões e uso", "Permissions and use"),
        help = tr(
            "O GodSpeak precisa de três coisas para funcionar:\n\nMicrofone: para ouvir você.\n\nBotão flutuante: é um serviço de acessibilidade do Android. Ele é o que mostra o botão por cima dos outros apps quando o teclado está aberto e o que escreve o texto no campo onde você está. O GodSpeak lê o campo de texto em foco apenas para inserir o texto no cursor.\n\nManter ativo em segundo plano: sem isso, o celular pausa o GodSpeak depois de alguns segundos e o botão deixa de aparecer.\n\nComo usar: toque em um campo de texto em qualquer app e use o botão flutuante. Toque nele para começar e toque de novo para inserir o texto, ou segure para ditar e solte para terminar. Para trocar entre aparelho e nuvem, arraste o botão até o ícone de troca que aparece ao arrastar.",
            "GodSpeak needs three things to work:\n\nMicrophone: to hear you.\n\nFloating button: this is an Android accessibility service. It is what shows the button over other apps when the keyboard is open and what writes the text into the field you are in. GodSpeak reads the focused text field only to insert the text at the cursor.\n\nKeep running in the background: without it, the phone pauses GodSpeak after a few seconds and the button stops appearing.\n\nHow to use: tap a text field in any app and use the floating button. Tap it to start and tap again to insert the text, or hold to dictate and release to finish. To switch between device and cloud, drag the button onto the switch icon that appears while dragging.",
        ),
    ) {
        SetupRows(mic, bubble, awake, onlyMissing = false, onAllowMic = onAllowMic)
    }

    Section(tr("Experimente", "Try it")) {
        var scratch by remember { mutableStateOf("") }
        OutlinedTextField(
            value = scratch,
            onValueChange = { scratch = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(tr("Toque aqui, depois no botão flutuante, e fale", "Tap here, then the floating button, and speak")) },
            minLines = 3,
        )
    }

    Section(
        tr("Motor de voz", "Speech engine"),
        help = tr(
            "É quem transforma a sua fala em texto. Há dois motores:\n\nNo aparelho: um modelo de voz baixado no próprio celular. O áudio nunca sai do celular e a transcrição funciona sem internet. (Só a limpeza com IA, se estiver ligada, envia o texto, nunca o áudio, para a nuvem.)\n\nNuvem: o áudio é enviado para a API configurada na aba \"IA e nuvem\" (Conta da transcrição). Costuma ser mais rápido e preciso, mas precisa de internet e usa a cota da sua conta.\n\nVocê também pode trocar de motor arrastando o botão flutuante até o ícone de troca.",
            "It is what turns your speech into text. There are two engines:\n\nOn device: a speech model downloaded to the phone itself. Audio never leaves the phone and transcription works without internet. (Only AI cleanup, if turned on, sends the text, never the audio, to the cloud.)\n\nCloud: the audio is sent to the API set up in the \"AI & cloud\" tab (Transcription account). It is usually faster and more accurate, but needs internet and uses your account quota.\n\nYou can also switch engines by dragging the floating button onto the switch icon.",
        ),
    ) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(ENGINE_LOCAL to tr("No aparelho", "On device"), ENGINE_CLOUD to tr("Nuvem", "Cloud")).forEachIndexed { i, (id, label) ->
                SegmentedButton(
                    selected = engine == id,
                    onClick = { onEngine(id) },
                    shape = SegmentedButtonDefaults.itemShape(i, 2),
                ) { Text(label) }
            }
        }
        if (engine == ENGINE_LOCAL) {
            ModelList()
            var unload by remember { mutableStateOf(Prefs.unloadMinutes) }
            LabelWithHelp(
                tr("Tirar o modelo da memória", "Unload the model from memory"),
                tr(
                    "Depois de ditar, o modelo de voz fica carregado na memória por este tempo, para o próximo ditado sair rápido. Passado o tempo, ele é descarregado para liberar a RAM do celular.\n\n\"Nunca\" deixa sempre pronto (o ditado é o mais rápido, mas usa mais RAM o tempo todo).\n\n\"Logo após ditar\" libera a memória na hora, mas o próximo ditado demora alguns segundos a mais para carregar o modelo.\n\nOs valores do meio (2 a 15 minutos, 1 hora) ficam entre os dois: bom se você dita em rajadas.",
                    "After dictating, the speech model stays loaded in memory for this long, so the next dictation is fast. After that it is unloaded to free the phone's RAM.\n\n\"Never\" keeps it always ready (the fastest dictation, but it uses more RAM all the time).\n\n\"Right after dictating\" frees the memory at once, but the next dictation takes a few extra seconds to load the model.\n\nThe middle values (2 to 15 minutes, 1 hour) sit between the two: good if you dictate in bursts.",
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            ChipRow {
                listOf(
                    -1 to tr("Nunca", "Never"), 0 to tr("Logo após ditar", "Right after dictating"),
                    2 to "2 min", 5 to "5 min", 10 to "10 min", 15 to "15 min", 60 to "1 h",
                ).forEach { (minutes, label) ->
                    FilterChip(
                        selected = unload == minutes,
                        onClick = {
                            unload = minutes
                            Prefs.unloadMinutes = minutes
                        },
                        label = { Text(label) },
                    )
                }
            }
        } else {
            if (apiKey.isBlank()) Hint(tr("Falta a chave de API, na aba \"IA e nuvem\".", "The API key is missing, in the \"AI & cloud\" tab."), warn = true)
            var sttRev by remember { mutableStateOf(0) }
            key(sttRev) {
                PrefField(
                    tr("Modelo de transcrição", "Transcription model"), Prefs.sttModel, default = DEFAULT_STT_MODEL,
                    help = tr(
                        "Nome do modelo de voz que a API vai usar. O padrão é whisper-large-v3-turbo, do Groq.\n\nO campo começa travado, para um toque sem querer não mudar nada: toque no cadeado para editar.\n\nSe não souber o nome, use o botão \"Atualizar lista de modelos\" logo abaixo: ele pergunta à API quais modelos a sua conta oferece, e você escolhe um da lista.",
                        "Name of the speech model the API will use. The default is whisper-large-v3-turbo, from Groq.\n\nThe field starts locked, so an accidental tap does not change anything: tap the padlock to edit.\n\nIf you do not know the name, use the \"Refresh model list\" button just below: it asks the API which models your account offers, and you pick one from the list.",
                    ),
                ) { Prefs.sttModel = it }
            }
            ModelRefresh(stt = true, base = { Prefs.apiBase }, key = { Prefs.apiKey }, current = { Prefs.sttModel }) {
                Prefs.sttModel = it
                sttRev++
            }
            TestButton(tr("Testar transcrição na nuvem", "Test cloud transcription")) { CloudClient.testTranscribe() }
        }
    }

    Section(
        tr("Idioma da fala", "Speech language"),
        help = tr(
            "Aqui você diz em que idioma fala. São duas coisas: a lista \"Idiomas que eu falo\" (as opções) e o \"Idioma principal\" (o que os modelos realmente usam). Toque no ? de cada uma para ver os detalhes.\n\nImportante: os modelos Parakeet (o Ultra e o v3) descobrem o idioma sozinhos e ignoram esta escolha. Ela só muda o resultado na nuvem e em alguns modelos (Whisper, SenseVoice, Canary).",
            "Here you say which language you speak. There are two things: the \"Languages I speak\" list (the options) and the \"Main language\" (what the models actually use). Tap the ? on each one for details.\n\nImportant: Parakeet models (Ultra and v3) detect the language on their own and ignore this choice. It only changes the result in the cloud and in some models (Whisper, SenseVoice, Canary).",
        ),
    ) {
        SpokenLanguages()
    }

    Section(tr("Gravação e áudio", "Recording and audio")) {
        var vad by remember { mutableStateOf(Prefs.vad) }
        SwitchRow(
            tr("Filtrar silêncio", "Filter silence"),
            vad,
            tr(
                "Antes de transcrever, o GodSpeak corta os trechos da gravação em que ninguém fala. Isso é feito por um detector de voz pequeno (Silero VAD).\n\nVantagens: a transcrição fica mais rápida e o modelo não inventa texto durante as pausas. Se a gravação tiver só silêncio, nada é inserido.\n\nNa primeira vez, baixa um modelo minúsculo (cerca de 0,6 MB), então precisa de internet uma vez. Sem ele, ou se algo falhar, a gravação segue inteira, como se a opção estivesse desligada.",
                "Before transcribing, GodSpeak cuts the parts of the recording where nobody speaks. A small voice detector (Silero VAD) does this.\n\nBenefits: transcription is faster and the model does not make up text during pauses. If the recording has only silence, nothing is inserted.\n\nThe first time, it downloads a tiny model (about 0.6 MB), so it needs internet once. Without it, or if something fails, the whole recording goes through, as if the option were off.",
            ),
        ) {
            vad = it
            Prefs.vad = it
            if (it) Thread { SilenceFilter.ensureModel() }.apply { isDaemon = true }.start()
        }
        var tail by remember { mutableStateOf(Prefs.tailMs) }
        SliderSetting(
            tr("Gravar um pouco depois de soltar", "Keep recording after release"),
            tr(
                "Continua gravando por este tempo depois que você solta (ou toca) o botão, para não cortar a última sílaba de quem solta um instante antes de terminar de falar.\n\nNesse intervalo o botão já mostra o giro de \"transcrevendo\"; é só o microfone que ainda está ouvindo.\n\nCom 0, a gravação para quase na hora (cerca de 40 ms, o suficiente para a animação aparecer).",
                "Keeps recording for this long after you release (or tap) the button, so the last syllable is not cut off if you let go a moment before finishing speaking.\n\nDuring this time the button already shows the \"transcribing\" spinner; only the microphone is still listening.\n\nWith 0, recording stops almost at once (about 40 ms, enough for the animation to show).",
            ),
            "$tail ms",
            tail.toFloat(),
            0f..1000f,
        ) {
            tail = (it / 50f).roundToInt() * 50
            Prefs.tailMs = tail
        }
        var pauseMusic by remember { mutableStateOf(Prefs.pauseMusic) }
        SwitchRow(
            tr("Pausar a música ao gravar", "Pause music while recording"),
            pauseMusic,
            tr(
                "Enquanto você dita, o GodSpeak pede ao Android que pause o que estiver tocando (música, vídeo, podcast) e deixa voltar quando você termina. Só pausa se algo estiver tocando de verdade: se já estava tudo parado, o app não mexe em nada.\n\nFunciona com os players que respeitam esse pedido do sistema; alguns aplicativos ignoram.",
                "While you dictate, GodSpeak asks Android to pause whatever is playing (music, video, podcast) and lets it resume when you finish. It only pauses if something is really playing: if everything was already stopped, the app touches nothing.\n\nWorks with players that honor this system request; some apps ignore it.",
            ),
        ) {
            pauseMusic = it
            Prefs.pauseMusic = it
        }
        HorizontalDivider()
        var soundOn by remember { mutableStateOf(Prefs.soundOn) }
        SwitchRow(
            tr("Som de início e fim", "Start and stop sounds"),
            soundOn,
            tr(
                "Um bipe curto quando a gravação começa (sobe) e outro quando termina (desce), para dar para distinguir sem olhar para a tela.\n\nO som de fim toca depois de o microfone parar, então não entra na gravação.",
                "A short beep when recording starts (rising) and another when it ends (falling), so you can tell them apart without looking at the screen.\n\nThe end sound plays after the microphone stops, so it does not get into the recording.",
            ),
        ) {
            soundOn = it
            Prefs.soundOn = it
        }
        if (soundOn) {
            var volume by remember { mutableStateOf(Prefs.soundVolume) }
            SliderSetting(
                tr("Volume dos sons", "Sound volume"),
                tr(
                    "Volume dos bipes de início e fim. Ele é aplicado em cima do volume de mídia do celular: se a mídia estiver no mudo, os bipes também ficam mudos.\n\nUse \"Testar os sons\" para ouvir o resultado.",
                    "Volume of the start and stop beeps. It is applied on top of the phone's media volume: if media is muted, the beeps are muted too.\n\nUse \"Test the sounds\" to hear the result.",
                ),
                "$volume%",
                volume.toFloat(),
                0f..100f,
            ) {
                volume = (it / 5f).roundToInt() * 5
                Prefs.soundVolume = volume
            }
            OutlinedButton(onClick = { SoundFx.preview(volume) }) { Text(tr("Testar os sons", "Test the sounds")) }
        }
        HorizontalDivider()
        MicrophoneChooser()
    }
}

/** Texto: o que acontece com o texto depois de transcrito e como ele entra no campo. */
@Composable
private fun TextTab() {
    Section(
        tr("Limpeza automática", "Automatic cleanup"),
        help = tr(
            "Ajustes que o GodSpeak faz no texto logo depois de transcrever. Todos rodam no próprio celular, sem internet e sem IA, com qualquer motor (aparelho ou nuvem).",
            "Adjustments GodSpeak makes to the text right after transcribing. They all run on the phone itself, without internet and without AI, with any engine (device or cloud).",
        ),
    ) {
        var digits by remember { mutableStateOf(Prefs.digits) }
        SwitchRow(
            tr("Números como dígitos", "Numbers as digits"),
            digits,
            tr(
                "Troca números falados por dígitos: \"twenty five\" vira 25, \"three point five\" vira 3.5, \"ten percent\" vira 10%, \"twenty twenty six\" vira 2026.\n\nIMPORTANTE: por enquanto isso só funciona com números falados em inglês. Em português esta opção não muda nada: os números continuam escritos por extenso (\"vinte e cinco\").",
                "Replaces spoken numbers with digits: \"twenty five\" becomes 25, \"three point five\" becomes 3.5, \"ten percent\" becomes 10%, \"twenty twenty six\" becomes 2026.\n\nIMPORTANT: for now this only works with numbers spoken in English. In Portuguese this option changes nothing: numbers stay spelled out (\"vinte e cinco\").",
            ),
        ) {
            digits = it
            Prefs.digits = it
        }
        var fillerOn by remember { mutableStateOf(Prefs.fillerOn) }
        SwitchRow(
            tr("Remover hesitações", "Remove hesitations"),
            fillerOn,
            tr(
                "Tira do texto sons de hesitação como \"hum\", \"ahn\" e \"éh\", sem usar IA nem internet. Também arruma as vírgulas em volta e a maiúscula da palavra que vem depois.\n\nA lista do que é removido fica logo abaixo e você pode editar.",
                "Removes hesitation sounds such as \"hum\", \"ahn\" and \"uh\" from the text, without AI or internet. It also fixes the commas around them and the capital letter of the next word.\n\nThe list of what is removed is just below and you can edit it.",
            ),
        ) {
            fillerOn = it
            Prefs.fillerOn = it
        }
        if (fillerOn) {
            PrefField(
                tr("Hesitações a remover (separadas por vírgula)", "Hesitations to remove (comma separated)"), Prefs.fillerWords, default = DEFAULT_FILLERS,
                help = tr(
                    "As palavras ou sons que serão apagados do texto, separados por vírgula.\n\n\"tipo\", \"né\" e \"então\" não estão na lista de propósito, porque também são palavras de verdade (\"esse tipo de coisa\"). Se você quiser tirá-las mesmo assim, acrescente aqui, sabendo que elas somem de qualquer frase.\n\nO campo começa travado: toque no cadeado para editar. \"Restaurar padrão\" volta à lista original.",
                    "The words or sounds that will be erased from the text, separated by commas.\n\n\"tipo\", \"né\" and \"então\" are not on the list on purpose, because they are also real words (\"esse tipo de coisa\"). If you want them removed anyway, add them here, knowing they vanish from every sentence.\n\nThe field starts locked: tap the padlock to edit. \"Restore default\" goes back to the original list.",
                ),
            ) { Prefs.fillerWords = it }
        }
    }

    Section(
        tr("Dicionário", "Dictionary"),
        help = tr(
            "Ferramentas para o GodSpeak escrever nomes e termos do jeito certo.\n\nCorreções: regras exatas de troca (\"cloud code\" -> \"Claude Code\").\n\nPalavras incomuns: uma lista de nomes e termos difíceis. Na nuvem ela vai como dica para o modelo; no aparelho, a opção \"Corrigir palavras parecidas\" ajusta o texto depois.\n\nAprender com as minhas correções: o app adiciona sozinho ao dicionário o que você corrige depois de ditar.",
            "Tools for GodSpeak to spell names and terms correctly.\n\nCorrections: exact swap rules (\"cloud code\" -> \"Claude Code\").\n\nUncommon words: a list of names and hard terms. In the cloud it goes along as a hint for the model; on device, the \"Fix words similar to the list\" option adjusts the text afterwards.\n\nLearn from my corrections: the app adds to the dictionary, by itself, what you fix after dictating.",
        ),
    ) {
        PrefField(
            tr("Correções (uma por linha)", "Corrections (one per line)"), Prefs.replacements, singleLine = false, reload = { Prefs.replacements },
            help = tr(
                "Cada linha é uma regra de troca, no formato: o que o modelo escreve -> o que você quis dizer.\n\nExemplo: cloud code -> Claude Code\n\nA troca vale para palavras ou frases inteiras, sem diferenciar maiúsculas de minúsculas. Roda com qualquer motor (aparelho ou nuvem) e também depois da limpeza com IA.\n\nO campo começa travado: toque no cadeado para editar.",
                "Each line is a swap rule, in the format: what the model writes -> what you meant.\n\nExample: cloud code -> Claude Code\n\nThe swap applies to whole words or phrases, ignoring case. It runs with any engine (device or cloud) and also after AI cleanup.\n\nThe field starts locked: tap the padlock to edit.",
            ),
        ) { Prefs.replacements = it }
        var learn by remember { mutableStateOf(Prefs.learnCorrections) }
        SwitchRow(
            tr("Aprender com as minhas correções", "Learn from my corrections"),
            learn,
            tr(
                "Depois de ditar, se você corrigir um nome ou termo no próprio texto, o GodSpeak adiciona a correção ao dicionário e avisa com uma mensagem.\n\nEle só aprende trocas pequenas de nomes e termos (palavras com letra maiúscula ou número) e nunca em campos de senha.\n\nPara desfazer algo que ele aprendeu, apague a linha em \"Correções\".",
                "After dictating, if you fix a name or term in the text itself, GodSpeak adds the fix to the dictionary and tells you with a message.\n\nIt only learns small fixes of names and terms (words with a capital letter or a digit) and never in password fields.\n\nTo undo something it learned, delete the line in \"Corrections\".",
            ),
        ) {
            learn = it
            Prefs.learnCorrections = it
        }
        HorizontalDivider()
        PrefField(
            tr("Palavras incomuns (separadas por vírgula)", "Uncommon words (separated by commas)"), Prefs.vocabulary, singleLine = false, reload = { Prefs.vocabulary },
            help = tr(
                "Nomes e termos difíceis que você usa (por exemplo, nomes de marcas, de pessoas ou termos técnicos), separados por vírgula.\n\nNa nuvem, a lista vai como dica para o modelo acertar na hora de transcrever. Na limpeza com IA, ela diz à IA como escrever esses termos.\n\nOs modelos do aparelho não recebem dica: neles, quem acerta o texto depois é a opção \"Corrigir palavras parecidas\", logo abaixo.\n\nOs nomes que o app aprende com as suas correções também entram aqui. O campo começa travado: toque no cadeado para editar.",
                "Hard names and terms you use (for example brand names, people's names or technical terms), separated by commas.\n\nIn the cloud, the list goes along as a hint so the model gets them right while transcribing. In AI cleanup, it tells the AI how to write those terms.\n\nOn-device models get no hint: for them, the \"Fix words similar to the list\" option just below fixes the text afterwards.\n\nNames the app learns from your corrections are also added here. The field starts locked: tap the padlock to edit.",
            ),
        ) { Prefs.vocabulary = it }
        var fuzzyOn by remember { mutableStateOf(Prefs.fuzzyOn) }
        SwitchRow(
            tr("Corrigir palavras parecidas com as da lista", "Fix words similar to the list"),
            fuzzyOn,
            tr(
                "Troca, no texto, palavras que se parecem com uma das \"Palavras incomuns\" pela grafia que você escreveu na lista. Por exemplo, \"cloud code\" vira \"Claude Code\" se \"Claude Code\" estiver na lista.\n\nFunciona com qualquer motor, inclusive os do aparelho, e sem internet.\n\nA comparação é feita pela escrita, não pelo som.",
                "Replaces, in the text, words that look like one of the \"Uncommon words\" with the spelling you wrote in the list. For example, \"cloud code\" becomes \"Claude Code\" if \"Claude Code\" is on the list.\n\nWorks with any engine, including on-device ones, and without internet.\n\nThe comparison is by spelling, not by sound.",
            ),
        ) {
            fuzzyOn = it
            Prefs.fuzzyOn = it
        }
        if (fuzzyOn) {
            var level by remember { mutableStateOf(Prefs.fuzzyLevel) }
            LabelWithHelp(
                tr("Sensibilidade", "Sensitivity"),
                tr(
                    "Quão parecida a palavra precisa ser para ser trocada.\n\nConservador: só troca quando é quase igual.\n\nEquilibrado (o padrão): pega casos como \"cloud code\" -> \"Claude Code\".\n\nAgressivo: troca mais coisas, mas pode mexer em uma palavra que estava certa.\n\nPalavras muito curtas só são trocadas se forem exatamente iguais.",
                    "How similar a word must be to get swapped.\n\nConservative: only swaps when it is nearly identical.\n\nBalanced (the default): catches cases like \"cloud code\" -> \"Claude Code\".\n\nAggressive: swaps more, but may touch a word that was correct.\n\nVery short words are only swapped when exactly identical.",
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            ChipRow {
                listOf(0 to tr("Conservador", "Conservative"), 1 to tr("Equilibrado", "Balanced"), 2 to tr("Agressivo", "Aggressive")).forEach { (v, label) ->
                    FilterChip(
                        selected = level == v,
                        onClick = {
                            level = v
                            Prefs.fuzzyLevel = v
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
    }

    Section(
        tr("Inserção do texto", "Text insertion"),
        help = tr(
            "Como o texto transcrito chega ao campo onde você está digitando.",
            "How the transcribed text gets into the field you are typing in.",
        ),
    ) {
        var paste by remember { mutableStateOf(Prefs.pasteInsert) }
        SwitchRow(
            tr("Inserir colando", "Insert by pasting"),
            paste,
            tr(
                "Em vez de digitar o texto direto no campo, o GodSpeak copia o texto e cola. O texto fica na área de transferência.\n\nUse se, em algum app, o texto cair no lugar errado ou não aparecer.\n\nAtenção: substitui o que você tinha copiado antes.",
                "Instead of typing the text straight into the field, GodSpeak copies the text and pastes it. The text stays on the clipboard.\n\nUse it if, in some app, the text lands in the wrong place or does not show up.\n\nNote: it replaces what you had copied before.",
            ),
        ) {
            paste = it
            Prefs.pasteInsert = it
        }
        var copyAll by remember { mutableStateOf(Prefs.copyAlways) }
        SwitchRow(
            tr("Copiar também para a área de transferência", "Also copy to the clipboard"),
            copyAll,
            tr(
                "Deixa cada texto ditado copiado na área de transferência mesmo quando ele é digitado direto no campo. É útil para colar o mesmo texto em outro lugar.\n\nCom \"Inserir colando\" isso já é automático.\n\nAtenção: substitui o que você tinha copiado antes.",
                "Leaves each dictated text copied to the clipboard even when it is typed straight into the field. Useful to paste the same text somewhere else.\n\nWith \"Insert by pasting\" this is already automatic.\n\nNote: it replaces what you had copied before.",
            ),
        ) {
            copyAll = it
            Prefs.copyAlways = it
        }
    }
}

/** IA e nuvem: a conta da API (transcrição na nuvem e limpeza) e a limpeza do texto com IA. */
@Composable
private fun CloudTab(apiKey: String, onApiKey: (String) -> Unit, cleanup: Boolean, onCleanup: (Boolean) -> Unit) {
    Section(
        tr("Conta da transcrição", "Transcription account"),
        help = tr(
            "A conta de uma API na nuvem. Ela é usada pelo motor \"Nuvem\" (transcrição), pela transcrição de arquivos na nuvem e, se você quiser, também pela limpeza com IA.\n\nVale qualquer API compatível com a da OpenAI. O padrão é o Groq, que tem plano gratuito (console.groq.com). Você cria uma chave lá e cola aqui.\n\nA chave fica guardada só neste celular.",
            "The account of a cloud API. It is used by the \"Cloud\" engine (transcription), by cloud file transcription and, if you want, also by AI cleanup.\n\nAny OpenAI-compatible API works. The default is Groq, which has a free plan (console.groq.com). You create a key there and paste it here.\n\nThe key is stored only on this phone.",
        ),
    ) {
        PrefField(
            tr("URL base da API", "API base URL"), Prefs.apiBase, default = DEFAULT_API_BASE,
            help = tr(
                "O endereço da API. O padrão é o do Groq (https://api.groq.com/openai/v1).\n\nSe você usar outro serviço compatível com a OpenAI (ou um servidor seu), troque aqui pelo endereço dele, sem a parte final do caminho (sem /chat/completions).\n\nO campo começa travado: toque no cadeado para editar.",
                "The API address. The default is Groq's (https://api.groq.com/openai/v1).\n\nIf you use another OpenAI-compatible service (or your own server), change it here to its address, without the final part of the path (without /chat/completions).\n\nThe field starts locked: tap the padlock to edit.",
            ),
        ) { Prefs.apiBase = it }
        PrefField(
            tr("Chave de API", "API key"), apiKey, secret = true,
            help = tr(
                "A chave secreta da sua conta (no Groq, você cria em console.groq.com). Sem ela, o motor \"Nuvem\" não funciona.\n\nFica escondida na tela e guardada só neste celular. O campo começa travado: toque no cadeado para editar.",
                "The secret key of your account (on Groq, you create it at console.groq.com). Without it, the \"Cloud\" engine does not work.\n\nIt is hidden on screen and stored only on this phone. The field starts locked: tap the padlock to edit.",
            ),
        ) { onApiKey(it) }
        TestButton(tr("Testar conta da transcrição", "Test transcription account")) { CloudClient.testTranscribe() }
    }

    Section(tr("Limpeza com IA", "AI cleanup")) {
        SwitchRow(
            tr("Refinar a transcrição", "Refine the transcript"),
            cleanup,
            tr(
                "Depois de transcrever, o texto passa por uma IA que tira vícios de linguagem (\"é\", \"hum\", \"tipo\", \"né\") e recomeços de frase, aplica autocorreções (\"às 3, não, espera, às 4\" vira \"às 4\") e corrige acentos e pontuação. Funciona com qualquer motor, do aparelho ou da nuvem.\n\nO que é enviado: só o texto transcrito, nunca o áudio, para a API configurada nesta aba. Isso gasta tokens da conta.\n\nSe a IA demorar demais ou falhar, entra o texto sem limpar, e o app avisa. Enquanto ela trabalha, o botão mostra uma indicação azul, e tocar nele pula a limpeza.",
                "After transcribing, the text goes through an AI that removes verbal tics (\"é\", \"hum\", \"tipo\", \"né\") and false starts, applies self-corrections (\"at 3, no, wait, at 4\" becomes \"at 4\") and fixes accents and punctuation. It works with any engine, device or cloud.\n\nWhat is sent: only the transcribed text, never the audio, to the API set up in this tab. This spends account tokens.\n\nIf the AI takes too long or fails, the uncleaned text is used and the app tells you. While it works, the button shows a blue indicator, and tapping it skips the cleanup.",
            ),
        ) {
            onCleanup(it)
        }
        if (cleanup) {
            var same by remember { mutableStateOf(Prefs.cleanupSameAccount) }
            var cKey by remember { mutableStateOf(Prefs.cleanupKey) }
            var mode by remember { mutableStateOf(Prefs.cleanupMode) }
            var pick by remember { mutableStateOf(false) }
            var marked by remember { mutableStateOf(Prefs.cleanupApps.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()) }
            HorizontalDivider()
            SwitchRow(
                tr("Usar a mesma conta da transcrição", "Use the same account as transcription"),
                same,
                tr(
                    "Ligado: a limpeza usa a mesma URL e a mesma chave da \"Conta da transcrição\", acima.\n\nDesligue para usar outra conta só na limpeza (por exemplo, o Gemini, que tem plano gratuito para texto). Aí aparecem campos próprios de URL e chave.",
                    "On: cleanup uses the same URL and key as the \"Transcription account\" above.\n\nTurn it off to use another account just for cleanup (for example Gemini, which has a free plan for text). Then separate URL and key fields appear.",
                ),
            ) {
                same = it
                Prefs.cleanupSameAccount = it
            }
            if (same) {
                if (apiKey.isBlank()) Hint(tr("Falta a chave em \"Conta da transcrição\"; sem ela entra a transcrição bruta.", "The key is missing in \"Transcription account\"; without it the raw transcript is used."), warn = true)
            } else {
                PrefField(
                    tr("URL base da limpeza", "Cleanup base URL"), Prefs.cleanupBase, default = DEFAULT_API_BASE,
                    help = tr(
                        "O endereço da API usada só na limpeza. Qualquer API compatível com a OpenAI.\n\nPara usar o Gemini (grátis, a chave vem do Google AI Studio): URL https://generativelanguage.googleapis.com/v1beta/openai e, no campo \"Modelo de limpeza\", o nome de um modelo Gemini.\n\nO campo começa travado: toque no cadeado para editar.",
                        "The address of the API used only for cleanup. Any OpenAI-compatible API.\n\nTo use Gemini (free, the key comes from Google AI Studio): URL https://generativelanguage.googleapis.com/v1beta/openai and, in the \"Cleanup model\" field, the name of a Gemini model.\n\nThe field starts locked: tap the padlock to edit.",
                    ),
                ) { Prefs.cleanupBase = it }
                PrefField(
                    tr("Chave de API da limpeza", "Cleanup API key"), cKey, secret = true,
                    help = tr(
                        "A chave secreta da conta usada só na limpeza. Fica escondida na tela e guardada só neste celular.\n\nO campo começa travado: toque no cadeado para editar.",
                        "The secret key of the account used only for cleanup. It is hidden on screen and stored only on this phone.\n\nThe field starts locked: tap the padlock to edit.",
                    ),
                ) {
                    cKey = it
                    Prefs.cleanupKey = it
                }
            }
            var cleanRev by remember { mutableStateOf(0) }
            key(cleanRev) {
                PrefField(
                    tr("Modelo de limpeza", "Cleanup model"), Prefs.cleanupModel, default = DEFAULT_CLEANUP_MODEL,
                    help = tr(
                        "Nome do modelo de texto (IA) que faz a limpeza. O padrão é openai/gpt-oss-120b, do Groq.\n\nSe o limite diário desse modelo acabar, a opção \"Tentar outros modelos se o limite acabar\" (logo abaixo) passa para os próximos sozinha.\n\nSe não souber o nome, use o botão \"Atualizar lista de modelos\" logo abaixo: ele pergunta à API quais modelos a sua conta oferece, e você escolhe um da lista. A API pode aposentar modelos com o tempo; se a limpeza começar a falhar, atualize a lista e escolha outro.\n\nO campo começa travado: toque no cadeado para editar.",
                        "Name of the text model (AI) that does the cleanup. The default is openai/gpt-oss-120b, from Groq.\n\nIf this model's daily limit runs out, the \"Try other models when the limit is reached\" option (just below) moves on to the next ones automatically.\n\nIf you do not know the name, use the \"Refresh model list\" button just below: it asks the API which models your account offers, and you pick one from the list. APIs may retire models over time; if cleanup starts failing, refresh the list and pick another.\n\nThe field starts locked: tap the padlock to edit.",
                    ),
                ) { Prefs.cleanupModel = it }
            }
            ModelRefresh(stt = false, base = { Prefs.cleanupBaseUrl }, key = { Prefs.cleanupApiKey }, current = { Prefs.cleanupModel }) {
                Prefs.cleanupModel = it
                cleanRev++
            }
            var fallback by remember { mutableStateOf(Prefs.cleanupFallback) }
            SwitchRow(
                tr("Tentar outros modelos se o limite acabar", "Try other models when the limit is reached"),
                fallback,
                tr(
                    "Se o modelo de limpeza bater o limite do provedor (ou estiver fora do ar), o GodSpeak tenta sozinho os próximos modelos da lista, em ordem, antes de desistir. Só depois de tentar todos é que ele entrega o texto sem limpar e avisa o motivo.\n\nHoje a lista vale para a Groq, onde cada modelo tem a sua própria cota por dia: openai/gpt-oss-120b, qwen/qwen3.8-27b e openai/gpt-oss-20b.\n\nDesligue se preferir que, ao bater o limite, ele não tente mais nada.",
                    "If the cleanup model hits the provider's limit (or is down), GodSpeak automatically tries the next models on the list, in order, before giving up. Only after trying them all does it hand over the uncleaned text and tell you why.\n\nFor now the list applies to Groq, where every model has its own daily quota: openai/gpt-oss-120b, qwen/qwen3.8-27b and openai/gpt-oss-20b.\n\nTurn this off if you would rather it try nothing else once the limit is hit.",
                ),
            ) {
                fallback = it
                Prefs.cleanupFallback = it
            }
            TestButton(tr("Testar limpeza", "Test cleanup")) { CloudClient.testCleanup() }
            HorizontalDivider()
            LabelWithHelp(
                tr("Em quais apps limpar", "Which apps to clean in"),
                tr(
                    "Escolha em quais apps a limpeza com IA acontece. O app é o dono do campo de texto onde você está ditando.\n\nTodos os apps: a limpeza vale em qualquer lugar.\n\nSó nos marcados: a limpeza só acontece quando o campo de texto em foco é de um app que você marcou.\n\nTodos, menos os marcados: a limpeza acontece em todos os apps, exceto nos que você marcou.\n\nVale na hora, sem reiniciar. Fora da limpeza, o ditado e o dicionário continuam funcionando em todos os apps. A transcrição de arquivos não segue esta escolha.",
                    "Choose in which apps AI cleanup happens. The app is the owner of the text field you are dictating into.\n\nAll apps: cleanup applies everywhere.\n\nOnly marked apps: cleanup only happens when the focused text field belongs to an app you marked.\n\nAll except marked apps: cleanup happens in all apps, except the ones you marked.\n\nTakes effect immediately, no restart. Apart from cleanup, dictation and the dictionary keep working in all apps. File transcription does not follow this choice.",
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            ChipRow {
                listOf("all" to tr("Todos os apps", "All apps"), "only" to tr("Só nos marcados", "Only marked apps"), "except" to tr("Todos, menos os marcados", "All except marked apps")).forEach { (id, label) ->
                    FilterChip(
                        selected = mode == id,
                        onClick = {
                            mode = id
                            Prefs.cleanupMode = id
                        },
                        label = { Text(label) },
                    )
                }
            }
            if (mode != "all") {
                OutlinedButton(onClick = { pick = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (marked.isEmpty()) tr("Escolher apps", "Choose apps") else tr("Escolher apps (${marked.size} marcados)", "Choose apps (${marked.size} marked)"))
                }
            }
            if (pick) {
                AppPicker(marked, onChange = {
                    marked = it
                    Prefs.cleanupApps = it.sorted().joinToString("\n")
                }, onClose = { pick = false })
            }
            HorizontalDivider()
            var indicator by remember { mutableStateOf(Prefs.cleanupIndicator) }
            LabelWithHelp(
                tr("Aviso no botão enquanto limpa", "Button indicator while cleaning"),
                tr(
                    "Como o botão flutuante mostra que a limpeza com IA está rodando na nuvem.\n\nAnel azul: um anel azul nasce em volta do giro branco.\n\nGiro azul: o próprio giro muda suavemente de branco para azul.\n\nPonto azul: um ponto azul surge no centro do giro.\n\nEm todos, tocar no botão enquanto ele está azul pula a limpeza e entra o texto transcrito.",
                    "How the floating button shows that AI cleanup is running in the cloud.\n\nBlue ring: a blue ring grows around the white spinner.\n\nBlue spinner: the spinner itself fades from white to blue.\n\nBlue dot: a blue dot appears in the middle of the spinner.\n\nIn all of them, tapping the button while it is blue skips the cleanup and the transcribed text is used.",
                ),
                style = MaterialTheme.typography.titleSmall,
            )
            ChipRow {
                listOf("ring" to tr("Anel azul", "Blue ring"), "color" to tr("Giro azul", "Blue spinner"), "dot" to tr("Ponto azul", "Blue dot")).forEach { (id, label) ->
                    FilterChip(
                        selected = indicator == id,
                        onClick = {
                            indicator = id
                            Prefs.cleanupIndicator = id
                        },
                        label = { Text(label) },
                    )
                }
            }
            HorizontalDivider()
            PrefField(
                tr("Instruções da limpeza", "Cleanup instructions"), Prefs.cleanupPrompt, singleLine = false, default = DEFAULT_CLEANUP_PROMPT,
                help = tr(
                    "O texto que diz à IA como limpar a transcrição. Você pode mudar o jeito dela trabalhar: por exemplo, pedir um tom mais formal, manter ou tirar certas palavras, ou escrever em outro idioma.\n\nO texto transcrito é enviado separado dentro de marcações, e as instruções mandam a IA nunca obedecer a pedidos que estejam dentro da fala. Se mexer, mantenha essa ideia.\n\n\"Restaurar padrão\" volta às instruções originais. O campo começa travado: toque no cadeado para editar.",
                    "The text that tells the AI how to clean the transcript. You can change how it works: for example, ask for a more formal tone, keep or remove certain words, or write in another language.\n\nThe transcribed text is sent separately inside markers, and the instructions tell the AI never to obey requests found inside the speech. If you edit it, keep that idea.\n\n\"Restore default\" goes back to the original instructions. The field starts locked: tap the padlock to edit.",
                ),
            ) { Prefs.cleanupPrompt = it }
        }
    }
}

/** Botão: como o botão flutuante se comporta e o alvo da lixeira (e o diagnóstico, escondido). */
@Composable
private fun BubbleTab(diagVisible: Boolean, onSaveLog: () -> Unit) {
    val ctx = LocalContext.current
    Section(tr("Uso do botão flutuante", "Using the floating button")) {
        var hold by remember { mutableStateOf(Prefs.holdToTalk) }
        SwitchRow(
            tr("Segurar para ditar", "Hold to dictate"),
            hold,
            tr(
                "Ligado: segure o botão para falar e solte para terminar. Um toque rápido também funciona: toque para começar e toque de novo para terminar.\n\nSegurar o botão durante a gravação ou a transcrição cancela tudo, sem inserir nada.\n\nSe você mexer o dedo logo depois de apoiar, o app entende que você quer arrastar o botão: a gravação é descartada em silêncio e o botão segue o dedo.\n\nDesligado: só toque (um toque começa e outro termina). Segurar o botão parado, sem gravar, troca o motor entre aparelho e nuvem.\n\nPara trocar o motor com a opção ligada, arraste o botão até o ícone de troca.",
                "On: hold the button to speak and release to finish. A quick tap also works: tap to start and tap again to finish.\n\nHolding the button during recording or transcription cancels everything, inserting nothing.\n\nIf you move your finger right after pressing, the app understands you want to drag the button: the recording is silently discarded and the button follows your finger.\n\nOff: tap only (one tap starts and another ends). Holding the button still, while not recording, switches the engine between device and cloud.\n\nTo switch the engine with this option on, drag the button onto the switch icon.",
            ),
        ) {
            hold = it
            Prefs.holdToTalk = it
        }
        var always by remember { mutableStateOf(Prefs.bubbleAlways) }
        SwitchRow(
            tr("Sempre visível", "Always visible"),
            always,
            tr(
                "Por padrão, o botão flutuante só aparece quando o teclado está aberto (ou seja, quando você pode digitar).\n\nLigado, ele aparece o tempo todo, mesmo sem o teclado aberto.",
                "By default, the floating button only shows when the keyboard is open (that is, when you can type).\n\nOn, it shows all the time, even without the keyboard open.",
            ),
        ) {
            always = it
            Prefs.bubbleAlways = it
        }
        val tickNow = LocalResumeTick.current
        var hiddenUntil by remember(tickNow) { mutableStateOf(Prefs.hiddenUntil) }
        if (hiddenUntil > System.currentTimeMillis()) {
            val until = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(hiddenUntil))
            Hint(tr("O botão flutuante está oculto até $until.", "The floating button is hidden until $until."))
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    Prefs.hiddenUntil = 0L
                    hiddenUntil = 0L
                },
            ) { Text(tr("Mostrar o botão flutuante de novo", "Show the floating button again")) }
        }
    }

    Section(
        tr("Arrastar o botão", "Dragging the button"),
        help = tr(
            "Ao arrastar o botão flutuante, aparecem alvos na parte de baixo da tela. Solte o botão em cima do alvo que quiser:\n\nLixeira: esconde o botão.\n\nÍcone de troca de motor: alterna entre \"No aparelho\" e \"Nuvem\".\n\nEngrenagem: abre as configurações do GodSpeak.",
            "When you drag the floating button, targets appear at the bottom of the screen. Drop the button on the target you want:\n\nTrash: hides the button.\n\nEngine switch icon: toggles between \"On device\" and \"Cloud\".\n\nGear: opens GodSpeak settings.",
        ),
    ) {
        var trashHide by remember { mutableStateOf(Prefs.trashHide) }
        SwitchRow(
            tr("Lixeira para ocultar", "Trash to hide"),
            trashHide,
            tr(
                "Arraste o botão até a lixeira para escondê-lo. Ele volta quando um campo de texto receber foco de novo.\n\nSe você segurar o botão sobre a lixeira, aparecem botões de tempo (5 min a 1 h): solte em um deles para esconder o botão por esse tempo.\n\nDesligada, a lixeira não aparece e o ícone de troca de motor vai para o meio.",
                "Drag the button to the trash to hide it. It comes back when a text field gets focus again.\n\nIf you hold the button over the trash, time buttons appear (5 min to 1 h): drop on one to hide the button for that long.\n\nOff, the trash does not appear and the engine switch icon moves to the middle.",
            ),
        ) {
            trashHide = it
            Prefs.trashHide = it
        }
        var swapTargets by remember { mutableStateOf(Prefs.swapTargets) }
        SwitchRow(
            tr("Inverter lado da lixeira e da nuvem", "Swap trash and engine sides"),
            swapTargets,
            tr(
                "Ao arrastar o botão, a lixeira aparece na direita e o ícone de trocar o motor na esquerda. Ligue para inverter os lados.\n\nSó vale com a lixeira ligada.",
                "When dragging the button, the trash appears on the right and the engine switch icon on the left. Turn on to swap the sides.\n\nOnly applies with the trash on.",
            ),
        ) {
            swapTargets = it
            Prefs.swapTargets = it
        }
    }

    if (diagVisible) {
        Section(
            tr("Diagnóstico", "Diagnostics"),
            help = tr(
                "Opções técnicas para investigar problemas. Elas só aparecem depois de tocar 8 vezes no título \"GodSpeak\".\n\nCom o registro ligado, o app guarda as últimas linhas (até 4000) do que faz: rolagem, toques, tempo de desenho de cada quadro, tarefas demoradas e eventos de acessibilidade. Pode incluir trechos do texto ditado. Fica só na memória do aparelho.\n\n\"Copiar registro\" coloca o texto na área de transferência, \"Salvar em arquivo\" grava um .txt na pasta que você escolher e \"Limpar\" apaga tudo.",
                "Technical options for investigating problems. They only show after tapping the \"GodSpeak\" title 8 times.\n\nWith the log on, the app keeps the latest lines (up to 4000) of what it does: scrolling, touches, drawing time of each frame, long tasks and accessibility events. It may include snippets of dictated text. It stays in the phone's memory only.\n\n\"Copy log\" puts the text on the clipboard, \"Save to file\" writes a .txt to the folder you choose and \"Clear\" erases everything.",
            ),
        ) {
            SwitchRow(
                tr("Registrar desempenho", "Record performance"),
                PerfLog.enabled,
            ) { PerfLog.setEnabled(ctx, it) }
            if (PerfLog.enabled) {
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(1000)
                        PerfLog.refreshCount()
                    }
                }
                Text("${PerfLog.lineCount} linhas gravadas", style = MaterialTheme.typography.bodyMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            PerfLog.refreshCount()
                            var text = PerfLog.dump()
                            if (text.length > 400_000) text = text.takeLast(400_000)
                            ctx.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Registro GodSpeak", text))
                            Toast.makeText(ctx, tr("Registro copiado (${PerfLog.lineCount} linhas)", "Log copied (${PerfLog.lineCount} lines)"), Toast.LENGTH_SHORT).show()
                        },
                    ) { Text(tr("Copiar registro", "Copy log")) }
                    OutlinedButton(modifier = Modifier.weight(1f), onClick = { PerfLog.clear() }) { Text(tr("Limpar", "Clear")) }
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onSaveLog,
                ) { Text(tr("Salvar em arquivo (.txt)", "Save to file (.txt)")) }
            }
        }
    }
}

/**
 * Ícones da barra de baixo: só contorno, mesmo traço, na cor do tema (muda sozinha ao selecionar).
 * Desenhados numa grade de 24 unidades: 0 microfone, 1 "T" de texto, 2 nuvem, 3 botão flutuante de conversa, 4 relógio.
 */
@Composable
private fun TabIcon(kind: Int) {
    val color = androidx.compose.material3.LocalContentColor.current
    androidx.compose.foundation.Canvas(Modifier.size(24.dp)) {
        val u = size.width / 24f
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(
            width = 1.8f * u,
            cap = androidx.compose.ui.graphics.StrokeCap.Round,
            join = androidx.compose.ui.graphics.StrokeJoin.Round,
        )
        fun o(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x * u, y * u)
        val path = androidx.compose.ui.graphics.Path()
        when (kind) {
            0 -> {
                drawRoundRect(color, o(9f, 3f), androidx.compose.ui.geometry.Size(6f * u, 11f * u), androidx.compose.ui.geometry.CornerRadius(3f * u), style = stroke)
                path.moveTo(5.5f * u, 11.5f * u)
                path.arcTo(androidx.compose.ui.geometry.Rect(5.5f * u, 5f * u, 18.5f * u, 18f * u), 180f, -180f, false)
                path.moveTo(12f * u, 18f * u); path.lineTo(12f * u, 21f * u)
                path.moveTo(9f * u, 21f * u); path.lineTo(15f * u, 21f * u)
                drawPath(path, color, style = stroke)
            }
            1 -> {
                path.moveTo(5f * u, 6f * u); path.lineTo(19f * u, 6f * u)
                path.moveTo(12f * u, 6f * u); path.lineTo(12f * u, 19f * u)
                path.moveTo(9f * u, 19f * u); path.lineTo(15f * u, 19f * u)
                drawPath(path, color, style = stroke)
            }
            2 -> {
                // Nuvem: base reta e três gomos redondos (direito, de cima e esquerdo).
                path.moveTo(6.5f * u, 18.5f * u)
                path.lineTo(17.5f * u, 18.5f * u)
                path.arcTo(androidx.compose.ui.geometry.Rect(13.5f * u, 10.5f * u, 21.5f * u, 18.5f * u), 90f, -180f, false)
                path.arcTo(androidx.compose.ui.geometry.Rect(6.5f * u, 5f * u, 17.5f * u, 16f * u), 0f, -180f, false)
                path.arcTo(androidx.compose.ui.geometry.Rect(2.5f * u, 10.5f * u, 10.5f * u, 18.5f * u), 270f, -180f, false)
                path.close()
                drawPath(path, color, style = stroke)
            }
            3 -> {
                // Celular com um botão redondo flutuando sobre a tela.
                drawRoundRect(color, o(5.5f, 2.5f), androidx.compose.ui.geometry.Size(13f * u, 19f * u), androidx.compose.ui.geometry.CornerRadius(2.8f * u), style = stroke)
                drawCircle(color, radius = 2.6f * u, center = o(13.5f, 15.5f), style = stroke)
            }
            else -> {
                drawCircle(color, radius = 8.5f * u, center = o(12f, 12f), style = stroke)
                path.moveTo(12f * u, 7f * u); path.lineTo(12f * u, 12f * u); path.lineTo(15.5f * u, 14f * u)
                drawPath(path, color, style = stroke)
            }
        }
    }
}
