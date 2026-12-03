package app.talktype

import java.util.Locale

/**
 * Idiomas que a pessoa fala. Os modelos só aceitam um idioma fixo ou o automático, então a lista serve
 * para escolher o "principal" ([Prefs.language], vazio = automático); os modelos que detectam sozinho
 * (Parakeet) ignoram os dois.
 */
object Languages {
    /** Os 99 idiomas do Whisper (os códigos que ele aceita). */
    private val WHISPER = (
        "en zh de es ru ko fr ja pt tr pl ca nl ar sv it id hi fi vi he uk el ms cs ro da hu ta no th ur hr bg " +
            "lt la mi ml cy sk te fa lv bn sr az sl kn et mk br eu is hy ne mn bs kk sq sw gl mr pa si km sn yo so " +
            "af oc ka be tg sd gu am yi lo uz fo ht ps tk nn mt sa lb my bo tl mg as tt haw ln ha ba jw su yue"
        ).split(" ")

    /** Códigos que o Java não sabe nomear sozinho. */
    private val NAMES_PT = mapOf("haw" to "Havaiano", "jw" to "Javanês", "yue" to "Cantonês", "la" to "Latim", "ba" to "Basquir")
    private val NAMES_EN = mapOf("haw" to "Hawaiian", "jw" to "Javanese", "yue" to "Cantonese", "la" to "Latin", "ba" to "Bashkir")

    fun name(code: String): String {
        val pt = AppLang.isPt
        (if (pt) NAMES_PT else NAMES_EN)[code]?.let { return it }
        val locale = if (pt) Locale("pt", "BR") else Locale.US
        val n = Locale(code).getDisplayLanguage(locale)
        return if (n.isBlank() || n.equals(code, ignoreCase = true)) code.uppercase() else n.replaceFirstChar { it.titlecase(locale) }
    }

    /** Todos os idiomas, em ordem alfabética pelo nome mostrado. */
    fun all(): List<String> = WHISPER.sortedBy { name(it).lowercase(Locale.ROOT) }

    fun parse(raw: String): List<String> =
        raw.split(',', ';', ' ', '\n').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

    fun spoken(): List<String> = parse(Prefs.spokenLanguages)

    fun summary(codes: List<String>): String =
        if (codes.isEmpty()) tr("Nenhum marcado", "None selected") else codes.joinToString(", ") { name(it) }

    /** Marca ou desmarca um idioma. Mantém o principal válido: sempre um dos marcados, ou "" (automático). */
    fun toggle(code: String) {
        val list = spoken().toMutableList()
        val wasEmpty = list.isEmpty()
        if (!list.remove(code)) list.add(code)
        Prefs.spokenLanguages = list.joinToString(",")
        val main = Prefs.language
        Prefs.language = when {
            main.isNotEmpty() && main in list -> main
            wasEmpty && code in list -> code
            main.isNotEmpty() -> list.firstOrNull().orEmpty()
            else -> ""
        }
    }

    /** Nas configurações antigas o campo era texto livre ("pt" ou até "pt,en"): vira lista + principal. */
    fun migrate() {
        val old = parse(Prefs.language)
        if (!Prefs.spokenMigrated) {
            Prefs.spokenMigrated = true
            Prefs.spokenLanguages = old.joinToString(",")
        }
        // Nunca deixa um texto com vírgula ou código solto como idioma principal.
        val main = old.firstOrNull().orEmpty()
        if (Prefs.language != main) Prefs.language = main
    }
}
