package app.talktype

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/**
 * Ajuda de cada opção: um "?" pequeno ao lado do nome da opção. A explicação completa só aparece
 * numa janela quando se toca nele, para a tela não ficar cheia de texto. Parágrafos separados por linha em branco.
 */
@Composable
internal fun HelpButton(title: String, text: String) {
    var open by remember { mutableStateOf(false) }
    Box(
        Modifier.size(36.dp).clip(CircleShape).clickable(onClickLabel = tr("Explicar esta opção", "Explain this option")) { open = true },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(20.dp).border(1.2.dp, MaterialTheme.colorScheme.outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text("?", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (open) HelpDialog(title, text) { open = false }
}

@Composable
internal fun HelpDialog(title: String, text: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                text.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }.forEach {
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { CloseButton(tr("Entendi", "Got it")) { onClose() } },
    )
}

/**
 * Nome da opção com o "?" logo depois da última palavra (sem "?" se [help] for null). O "?" faz parte do
 * próprio texto, então, se o nome quebrar em duas linhas, ele fica no fim da última linha, bem alinhado.
 */
@Composable
internal fun LabelWithHelp(
    label: String,
    help: String?,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyLarge,
) {
    if (help == null) {
        Text(label, style = style, modifier = modifier)
        return
    }
    var open by remember { mutableStateOf(false) }
    val text = buildAnnotatedString {
        append(label)
        append(Char(0x00A0).toString())
        appendInlineContent(HELP_ID, "?")
    }
    val inline = mapOf(
        HELP_ID to InlineTextContent(
            Placeholder(width = 2.0.em, height = 1.5.em, placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter),
        ) {
            Box(
                Modifier.fillMaxSize().clip(CircleShape).clickable(onClickLabel = tr("Explicar esta opção", "Explain this option")) { open = true },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.size(18.dp).border(1.2.dp, MaterialTheme.colorScheme.outline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("?", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    )
    Text(text, style = style, modifier = modifier, inlineContent = inline)
    if (open) HelpDialog(label, help) { open = false }
}

private const val HELP_ID = "help"
