package app.talktype

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------------------------------------------------------------------------------------
// Transcrever arquivo de áudio ou vídeo
// ---------------------------------------------------------------------------------------------

/** Arquivo recebido (compartilhado de outro app ou escolhido aqui) esperando o usuário confirmar. */
internal data class PendingFile(val uri: Uri, val name: String)

internal var pendingFile by mutableStateOf<PendingFile?>(null)

internal fun displayName(ctx: Context, uri: Uri): String =
    runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: tr("arquivo", "file")

private fun copyText(ctx: Context, label: String, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(ctx, tr("Copiado", "Copied"), Toast.LENGTH_SHORT).show()
}

private fun shareText(ctx: Context, text: String) {
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
}

@Composable
private fun SmallButton(label: String, filled: Boolean = false, onClick: () -> Unit) {
    if (filled) {
        FilledTonalButton(onClick = onClick, modifier = Modifier.height(36.dp), contentPadding = BUTTON_PAD) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    } else {
        OutlinedButton(onClick = onClick, modifier = Modifier.height(36.dp), contentPadding = BUTTON_PAD) {
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
internal fun FileSection() {
    val ctx = LocalContextCompat()
    val st by FileJob.state.collectAsState()
    val pending = pendingFile
    var viewAll by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pendingFile = PendingFile(uri, displayName(ctx, uri))
    }
    val s = st
    Section(
        tr("Transcrever arquivo", "Transcribe file"),
        help = tr(
            "Transcreve um arquivo de áudio ou de vídeo com o motor escolhido na aba Ditado (no aparelho ou na nuvem).\n\nVocê pode escolher o arquivo aqui ou compartilhá-lo de outro app (WhatsApp, Galeria, Arquivos...) direto para o GodSpeak: o app abre nesta aba.\n\nArquivos longos demoram: o texto aparece aos poucos, com uma barra de progresso. Você pode sair desta tela, porque a transcrição continua em segundo plano.\n\nNo aparelho, não gasta token nem internet. Na nuvem, o áudio inteiro é enviado à API e conta no limite da sua conta (nas contas gratuitas, em geral cerca de uma hora de áudio por hora).\n\nA \"limpeza com IA\" é opcional e escolhida a cada arquivo: ela manda o texto à API em blocos e gasta tokens.\n\nO texto pronto também é guardado no histórico.",
            "Transcribes an audio or video file with the engine chosen in the Dictation tab (on device or cloud).\n\nYou can pick the file here or share it from another app (WhatsApp, Gallery, Files...) straight to GodSpeak: the app opens on this tab.\n\nLong files take a while: the text shows up gradually, with a progress bar. You can leave this screen, because the transcription continues in the background.\n\nOn device, it uses no tokens or internet. In the cloud, the whole audio is sent to the API and counts against your account limit (on free plans, usually about one hour of audio per hour).\n\n\"AI cleanup\" is optional and chosen per file: it sends the text to the API in blocks and spends tokens.\n\nThe finished text is also saved in the history.",
        ),
    ) {
        when {
            s == null && pending == null -> {
                OutlinedButton(onClick = { pick.launch(arrayOf("audio/*", "video/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr("Escolher áudio ou vídeo", "Choose audio or video"))
                }
            }
            s == null && pending != null -> {
                var clean by remember(pending) { mutableStateOf(Prefs.cleanup) }
                Text(pending.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                val engine = if (Prefs.engine == ENGINE_CLOUD) tr("Nuvem (${Prefs.sttModel})", "Cloud (${Prefs.sttModel})")
                else ModelStore.active()?.title ?: tr("nenhum modelo baixado", "no model downloaded")
                Hint(tr("Motor: $engine", "Engine: $engine"))
                if (Prefs.cleanupApiKey.isNotBlank()) {
                    SwitchRow(
                        tr("Limpar o texto com IA", "Clean the text with AI"), clean,
                        tr(
                            "Corrige pontuação e erros do texto transcrito, como a limpeza dos ditados.\n\nO texto todo é enviado, em blocos, para a API de limpeza e gasta tokens da conta: um texto longo são vários envios. Se algum bloco falhar, ele fica sem limpar e o app avisa.\n\nNesta transcrição de arquivo, a limpeza vale para o arquivo inteiro, independentemente da escolha de apps da limpeza.",
                            "Fixes punctuation and mistakes in the transcribed text, like dictation cleanup.\n\nAll the text is sent, in blocks, to the cleanup API and spends account tokens: a long text means several requests. If a block fails, it is left uncleaned and the app tells you.\n\nIn this file transcription, cleanup applies to the whole file, regardless of the cleanup apps choice.",
                        ),
                    ) { clean = it }
                }
                val problem = Pipeline.readinessProblem()
                if (problem != null) Hint(problem, warn = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = problem == null,
                        onClick = {
                            if (!FileJob.start(ctx, pending.uri, pending.name, clean)) {
                                Toast.makeText(ctx, tr("Já há uma transcrição em andamento", "A transcription is already running"), Toast.LENGTH_SHORT).show()
                            }
                            pendingFile = null
                        },
                    ) { Text(tr("Transcrever", "Transcribe")) }
                    OutlinedButton(onClick = { pendingFile = null }) { Text(tr("Cancelar", "Cancel")) }
                }
            }
            s != null && (s.stage == FileStage.DECODING || s.stage == FileStage.TRANSCRIBING || s.stage == FileStage.CLEANING) -> {
                Text(s.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                LinearProgressIndicator(progress = { s.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                val stage = when (s.stage) {
                    FileStage.DECODING -> tr("Preparando o áudio", "Preparing the audio")
                    FileStage.TRANSCRIBING -> tr("Transcrevendo", "Transcribing")
                    else -> tr("Limpando com IA", "Cleaning with AI")
                }
                Text("$stage... ${(s.progress * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
                if (s.text.isNotEmpty()) {
                    Text("…" + s.text.takeLast(220), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                OutlinedButton(onClick = { FileJob.cancel() }) { Text(tr("Cancelar", "Cancel")) }
            }
            s != null && s.stage == FileStage.DONE -> {
                Text(s.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                SelectionContainer {
                    Text(s.text, maxLines = 10, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
                s.note?.let { Hint(it, warn = true) }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton(tr("Copiar", "Copy")) { copyText(ctx, "Transcrição", s.text) }
                    SmallButton(tr("Compartilhar", "Share")) { shareText(ctx, s.text) }
                    SmallButton(tr("Ver tudo", "View all")) { viewAll = true }
                    SmallButton(tr("Fechar", "Close")) { FileJob.dismiss() }
                }
            }
            s != null -> {
                Text(s.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Hint(tr("Não consegui transcrever: ${s.error}", "Could not transcribe: ${s.error}"), warn = true)
                OutlinedButton(onClick = { FileJob.dismiss() }) { Text(tr("Fechar", "Close")) }
            }
            else -> {}
        }
    }
    if (viewAll && s != null) {
        Dialog(onDismissRequest = { viewAll = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                Scaffold(topBar = { ScreenHeader(s.name, tr("Fechar", "Close"), { viewAll = false }, tr("Copiar", "Copy"), { copyText(ctx, "Transcrição", s.text) }, sideWidth = 100.dp) }) { pad ->
                    SelectionContainer {
                        Text(s.text, Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(16.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalContextCompat(): Context = androidx.compose.ui.platform.LocalContext.current

// ---------------------------------------------------------------------------------------------
// Atualizar lista de modelos da API
// ---------------------------------------------------------------------------------------------

private fun filterModels(all: List<String>, stt: Boolean): List<String> {
    val speech = listOf("whisper", "transcribe", "stt", "speech", "audio", "parakeet")
    val notChat = listOf("whisper", "tts", "embed", "guard", "moderation", "transcribe", "image", "audio", "rerank")
    return all.filter { id ->
        val l = id.lowercase()
        if (stt) speech.any { it in l } else notChat.none { it in l }
    }
}

/** Botão que pergunta à API quais modelos existem e deixa escolher um da lista. */
@Composable
internal fun ModelRefresh(stt: Boolean, base: () -> String, key: () -> String, current: () -> String, onPick: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf<List<String>?>(null) }
    OutlinedButton(
        enabled = !loading,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            loading = true
            failure = null
            val b = base()
            val k = key()
            scope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { CloudClient.listModels(b, k) } }
                loading = false
                r.fold(
                    { all ->
                        if (all.isEmpty()) failure = tr("a API não listou nenhum modelo", "the API listed no models")
                        else models = filterModels(all, stt).ifEmpty { all }
                    },
                    { failure = it.message ?: it.javaClass.simpleName },
                )
            }
        },
    ) { Text(if (loading) tr("Buscando...", "Fetching...") else tr("Atualizar lista de modelos", "Refresh model list")) }
    failure?.let { Hint(tr("Não consegui buscar a lista: $it", "Could not fetch the list: $it"), warn = true) }
    models?.let { list ->
        var query by remember { mutableStateOf("") }
        val shown = list.filter { query.isBlank() || it.contains(query, ignoreCase = true) }
        val now = current()
        AlertDialog(
            onDismissRequest = { models = null },
            confirmButton = { CloseButton(tr("Fechar", "Close")) { models = null } },
            title = { Text(tr("Modelos (${list.size})", "Models (${list.size})")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text(tr("Buscar", "Search")) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(Modifier.height(320.dp)) {
                        items(shown, key = { it }) { id ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    onPick(id)
                                    models = null
                                }.padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = id == now, onClick = null)
                                Spacer(Modifier.width(10.dp))
                                Text(id, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Histórico
// ---------------------------------------------------------------------------------------------

private fun whenText(id: Long) = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(id))

@Composable
internal fun HistorySection() {
    val ctx = LocalContextCompat()
    val items by History.items.collectAsState()
    var limit by remember { mutableStateOf(Prefs.historyLimit) }
    var keep by remember { mutableStateOf(Prefs.audioKeepDays) }
    var full by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var retrans by remember { mutableStateOf<HistoryEntry?>(null) }
    val player = rememberHistoryPlayer()
    Section(
        tr("Histórico", "History"),
        help = tr(
            "Os ditados recentes ficam guardados aqui, para nada se perder se a inserção do texto falhar. Tudo fica somente neste celular.\n\nOs 5 últimos aparecem logo abaixo. Toque em \"Ações\" ao lado de um ditado para copiar o texto, ouvir o áudio, enviar o áudio, transcrever de novo com outro modelo, salvar (★) ou apagar.\n\nToque em \"Abrir o histórico\" para ver a lista completa, com busca; lá também dá para fazer todas essas ações.",
            "Recent dictations are kept here, so nothing is lost if inserting the text fails. Everything stays only on this phone.\n\nThe last 5 show just below. Tap \"Actions\" next to a dictation to copy the text, play the audio, send the audio, transcribe again with another model, save (★) or delete.\n\nTap \"Open the history\" to see the full list, with search; you can do all these actions there too.",
        ),
    ) {
        LabelWithHelp(
            tr("Quantos ditados guardar", "How many dictations to keep"),
            tr(
                "O histórico guarda até esta quantidade de ditados. Passou do limite, os mais antigos dão lugar aos novos.\n\nOs ditados marcados com ★ (Salvar) ficam de fora do limite e nunca são apagados sozinhos.",
                "The history keeps up to this many dictations. Past the limit, the oldest make room for new ones.\n\nDictations marked with ★ (Save) do not count toward the limit and are never deleted automatically.",
            ),
        )
        ChipRow {
            listOf(20, 50, 100, 200, 500).forEach { n ->
                FilterChip(
                    selected = limit == n,
                    onClick = {
                        limit = n
                        Prefs.historyLimit = n
                        History.enforce()
                    },
                    label = { Text("$n") },
                )
            }
        }
        LabelWithHelp(
            tr("Guardar o áudio de cada ditado", "Keep each dictation's audio"),
            tr(
                "Além do texto, o app pode guardar o áudio de cada ditado por um tempo. O áudio vira um arquivo .m4a pequeno (cerca de 0,25 MB por minuto), que você pode ouvir, enviar a alguém ou transcrever de novo com outro modelo.\n\nPassado o prazo, só o áudio é apagado; o texto continua no histórico. Ditados salvos (★) mantêm o áudio.\n\n\"Não guardar\" desliga isso. \"Enquanto no histórico\" mantém o áudio até o ditado sair do histórico.",
                "Besides the text, the app can keep each dictation's audio for a while. The audio becomes a small .m4a file (about 0.25 MB per minute), which you can play, send to someone or transcribe again with another model.\n\nAfter the period, only the audio is deleted; the text stays in the history. Saved dictations (★) keep their audio.\n\n\"Don't keep\" turns this off. \"While in history\" keeps the audio until the dictation leaves the history.",
            ),
        )
        ChipRow {
            listOf(
                0 to tr("Não guardar", "Don't keep"), 1 to tr("1 dia", "1 day"), 7 to tr("7 dias", "7 days"),
                30 to tr("30 dias", "30 days"), -1 to tr("Enquanto no histórico", "While in history"),
            ).forEach { (days, label) ->
                FilterChip(
                    selected = keep == days,
                    onClick = {
                        keep = days
                        Prefs.audioKeepDays = days
                        History.enforce()
                    },
                    label = { Text(label) },
                )
            }
        }
        HorizontalDivider()
        if (items.isEmpty()) {
            Hint(tr("Ainda não há ditados.", "No dictations yet."))
        } else {
            items.take(5).forEachIndexed { i, e ->
                if (i > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            (if (e.saved) "★ " else "") + whenText(e.id) + (e.source?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(e.text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.width(10.dp))
                    EntryActions(e, player) { retrans = it }
                }
            }
            Button(onClick = { full = true }, modifier = Modifier.fillMaxWidth()) {
                Text(tr("Abrir o histórico (${items.size})", "Open the history (${items.size})"))
            }
            OutlinedButton(onClick = { confirmClear = true }, enabled = items.any { !it.saved }) { Text(tr("Limpar histórico", "Clear history")) }
        }
    }
    if (full) HistoryScreen { full = false }
    retrans?.let { RetranscribeDialog(it) { retrans = null } }
    if (confirmClear) {
        val n = items.count { !it.saved }
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(tr("Limpar histórico?", "Clear history?")) },
            text = { Text(tr("Apaga $n ditado(s) e os áudios deles. Os salvos (★) ficam.", "Deletes $n dictation(s) and their audio. Saved ones (★) stay.")) },
            confirmButton = {
                DangerButton(tr("Apagar", "Delete")) {
                    History.clear()
                    confirmClear = false
                }
            },
            dismissButton = { CloseButton(tr("Cancelar", "Cancel")) { confirmClear = false } },
        )
    }
}

/** Toca o áudio de um ditado guardado, um de cada vez. */
private class HistoryPlayer(private val ctx: Context) {
    var playing by mutableStateOf<Long?>(null)
    private var mp: MediaPlayer? = null

    fun stop() {
        mp?.let { runCatching { it.stop() }; it.release() }
        mp = null
        playing = null
    }

    /** Toca o áudio do ditado; se ele já está tocando, para. */
    fun toggle(e: HistoryEntry) {
        val wasPlaying = playing == e.id
        stop()
        if (wasPlaying) return
        val f = History.audioFile(e) ?: return
        runCatching {
            mp = MediaPlayer().apply {
                setDataSource(f.path)
                // Ao acabar, volta o botão para "Ouvir" (this@HistoryPlayer: aqui dentro "stop()" sozinho seria o do MediaPlayer).
                setOnCompletionListener { this@HistoryPlayer.stop() }
                setOnErrorListener { _, _, _ ->
                    this@HistoryPlayer.stop()
                    true
                }
                prepare()
                start()
            }
            playing = e.id
        }.onFailure {
            stop()
            Toast.makeText(ctx, tr("Não consegui tocar o áudio", "Could not play the audio"), Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
private fun rememberHistoryPlayer(): HistoryPlayer {
    val ctx = LocalContextCompat()
    val player = remember { HistoryPlayer(ctx) }
    DisposableEffect(Unit) { onDispose { player.stop() } }
    return player
}

private fun shareAudio(ctx: Context, file: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        ctx.startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                null,
            ),
        )
    }
}

/** Botão "Ações" de um ditado: abre um menu com tudo o que dá para fazer com ele (as mesmas ações do histórico completo). */
@Composable
private fun EntryActions(e: HistoryEntry, player: HistoryPlayer, onRetranscribe: (HistoryEntry) -> Unit) {
    val ctx = LocalContextCompat()
    var open by remember { mutableStateOf(false) }
    val file = History.audioFile(e)
    Box {
        SmallButton(tr("Ações", "Actions")) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(tr("Copiar texto", "Copy text")) }, onClick = {
                open = false
                copyText(ctx, "Ditado", e.text)
            })
            if (file != null) {
                DropdownMenuItem(text = { Text(if (player.playing == e.id) tr("Parar o áudio", "Stop the audio") else tr("Ouvir o áudio", "Play the audio")) }, onClick = {
                    open = false
                    player.toggle(e)
                })
                DropdownMenuItem(text = { Text(tr("Enviar o áudio", "Send the audio")) }, onClick = {
                    open = false
                    shareAudio(ctx, file)
                })
                DropdownMenuItem(text = { Text(tr("Transcrever de novo", "Transcribe again")) }, onClick = {
                    open = false
                    player.stop()
                    onRetranscribe(e)
                })
            }
            DropdownMenuItem(text = { Text(if (e.saved) tr("★ Salvo (tocar para desmarcar)", "★ Saved (tap to unmark)") else tr("☆ Salvar", "☆ Save")) }, onClick = {
                open = false
                History.toggleSaved(e.id)
            })
            DropdownMenuItem(text = { Text(tr("Apagar", "Delete"), color = MaterialTheme.colorScheme.error) }, onClick = {
                open = false
                if (player.playing == e.id) player.stop()
                History.delete(e.id)
            })
        }
    }
}

/** Tela cheia com todo o histórico: buscar, ouvir, compartilhar o áudio, transcrever de novo, salvar e apagar. */
@Composable
private fun HistoryScreen(onClose: () -> Unit) {
    val ctx = LocalContextCompat()
    val items by History.items.collectAsState()
    var query by remember { mutableStateOf("") }
    var retrans by remember { mutableStateOf<HistoryEntry?>(null) }
    val player = rememberHistoryPlayer()
    val shown = remember(items, query) { items.filter { query.isBlank() || it.text.contains(query, ignoreCase = true) } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = { ScreenHeader(tr("Histórico (${items.size})", "History (${items.size})"), tr("Fechar", "Close"), onClose, sideWidth = 100.dp) }) { pad ->
                Column(Modifier.padding(pad)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text(tr("Buscar no texto", "Search the text")) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    LazyColumn {
                        items(shown, key = { it.id }) { e ->
                            var expanded by remember { mutableStateOf(false) }
                            val file = History.audioFile(e)
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    (if (e.saved) "★ " else "") + whenText(e.id) + (e.source?.let { " · $it" } ?: ""),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    e.text,
                                    maxLines = if (expanded) Int.MAX_VALUE else 4,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
                                )
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SmallButton(tr("Copiar", "Copy")) { copyText(ctx, "Ditado", e.text) }
                                    if (file != null) {
                                        SmallButton(if (player.playing == e.id) tr("Parar", "Stop") else tr("Ouvir", "Play"), filled = player.playing == e.id) { player.toggle(e) }
                                        SmallButton(tr("Enviar áudio", "Send audio")) { shareAudio(ctx, file) }
                                        SmallButton(tr("Transcrever de novo", "Transcribe again")) {
                                            player.stop()
                                            retrans = e
                                        }
                                    }
                                    SmallButton(if (e.saved) tr("★ Salvo", "★ Saved") else tr("☆ Salvar", "☆ Save"), filled = e.saved) { History.toggleSaved(e.id) }
                                    SmallButton(tr("Apagar", "Delete")) {
                                        if (player.playing == e.id) player.stop()
                                        History.delete(e.id)
                                    }
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
    retrans?.let { RetranscribeDialog(it) { retrans = null } }
}

/** Transcreve de novo o áudio guardado, com o motor e o modelo que o usuário escolher, e deixa trocar o texto. */
@Composable
private fun RetranscribeDialog(entry: HistoryEntry, onClose: () -> Unit) {
    val ctx = LocalContextCompat()
    val scope = rememberCoroutineScope()
    val installed by ModelStore.installed.collectAsState()
    val models = remember(installed) { ModelStore.catalog.filter { it.id in installed } }
    val cloudOk = Prefs.apiKey.isNotBlank()
    var choice by remember {
        mutableStateOf(
            when {
                Prefs.engine == ENGINE_CLOUD && cloudOk -> "cloud"
                else -> ModelStore.active()?.id ?: if (cloudOk) "cloud" else ""
            },
        )
    }
    val canClean = Prefs.cleanupApiKey.isNotBlank()
    var clean by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val appCtx = ctx.applicationContext
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(tr("Transcrever de novo", "Transcribe again")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Escolha com qual motor refazer:", "Choose which engine to redo it with:"), style = MaterialTheme.typography.bodyMedium)
                if (cloudOk) {
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { choice = "cloud" }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = choice == "cloud", onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(tr("Nuvem (${Prefs.sttModel})", "Cloud (${Prefs.sttModel})"))
                    }
                }
                models.forEach { m ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { choice = m.id }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = choice == m.id, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(m.title)
                    }
                }
                if (!cloudOk && models.isEmpty()) Hint(tr("Nenhum modelo baixado e sem chave da nuvem.", "No model downloaded and no cloud key."), warn = true)
                if (canClean) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Limpar com IA depois", "Clean with AI afterwards"), Modifier.weight(1f))
                        Switch(checked = clean, onCheckedChange = { clean = it }, enabled = !busy)
                    }
                }
                if (busy) Text(tr("Transcrevendo...", "Transcribing..."), style = MaterialTheme.typography.bodyMedium)
                failure?.let { Hint(tr("Falhou: $it", "Failed: $it"), warn = true) }
                result?.let {
                    HorizontalDivider()
                    Text(tr("Novo texto:", "New text:"), style = MaterialTheme.typography.labelLarge)
                    SelectionContainer { Text(it.ifEmpty { tr("(nada encontrado)", "(nothing found)") }) }
                }
            }
        },
        confirmButton = {
            val r = result
            if (r != null && r.isNotEmpty()) {
                CloseButton(tr("Usar este texto", "Use this text")) {
                    History.replaceText(entry.id, r)
                    onClose()
                }
            } else {
                CloseButton(if (busy) tr("Aguarde", "Wait") else tr("Transcrever", "Transcribe")) {
                    if (busy || choice.isEmpty()) return@CloseButton
                    busy = true
                    failure = null
                    result = null
                    scope.launch {
                        val out = withContext(Dispatchers.Default) {
                            runCatching {
                                val file = History.audioFile(entry) ?: throw IOException(tr("o áudio não existe mais", "the audio no longer exists"))
                                val pcm = AudioCodec.decodeToArray(appCtx, file)
                                val voice = if (Prefs.vad) SilenceFilter.trim(pcm) ?: pcm else pcm
                                if (voice.isEmpty()) {
                                    ""
                                } else {
                                    val text = if (choice == "cloud") Pipeline.recognize(voice, ENGINE_CLOUD)
                                    else Pipeline.recognize(voice, ENGINE_LOCAL, ModelStore.byId(choice))
                                    if (clean && canClean && text.isNotEmpty()) Pipeline.polish(CloudClient.cleanup(text).ifBlank { text }) else text
                                }
                            }
                        }
                        busy = false
                        out.fold({ result = it }, { failure = it.message ?: it.javaClass.simpleName })
                    }
                }
            }
        },
        dismissButton = { CloseButton(tr("Fechar", "Close")) { if (!busy) onClose() } },
    )
}
