package app.talktype

import android.content.res.Resources

/**
 * App language: "auto" follows the phone (Portuguese if the phone is in Portuguese, otherwise
 * English), or the user forces "pt" / "en". Every user-visible string goes through [tr].
 */
object AppLang {
    const val AUTO = "auto"
    const val PT = "pt"
    const val EN = "en"

    @Volatile
    var isPt: Boolean = true
        private set

    /** Re-reads the preference (and the phone language, for "auto"). Cheap; call after changing either. */
    fun refresh() {
        isPt = when (Prefs.appLanguage) {
            PT -> true
            EN -> false
            else -> Resources.getSystem().configuration.locales.get(0).language == "pt"
        }
    }
}

/** Returns [pt] or [en] depending on the app language. */
fun tr(pt: String, en: String): String = if (AppLang.isPt) pt else en
