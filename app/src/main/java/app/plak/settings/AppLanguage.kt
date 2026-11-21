package app.plak.settings

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.annotation.RequiresApi

/** The languages the app can be switched to; [SYSTEM] follows the phone. */
enum class AppLanguage(val tag: String?) {
    SYSTEM(null),
    TURKISH("tr"),
    ENGLISH("en"),
    ;

    companion object {
        /** The choice that a per-app language list stands for; [tags] is empty when none is set. */
        fun fromLanguageTags(tags: String): AppLanguage {
            val first = tags.substringBefore(',').substringBefore('-').substringBefore('_').lowercase()
            return entries.firstOrNull { it.tag == first } ?: SYSTEM
        }
    }
}

/**
 * The app's own language, kept by Android itself (per-app language, Android 13 and later), so
 * the choice also shows up in the phone's settings and survives reinstalling the app's data.
 * Changing it recreates the activity with the new language. On older versions the app follows
 * the phone and [isSupported] is false.
 */
object AppLanguages {
    val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun current(context: Context): AppLanguage =
        AppLanguage.fromLanguageTags(manager(context).applicationLocales.toLanguageTags())

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun set(context: Context, language: AppLanguage) {
        manager(context).applicationLocales =
            language.tag?.let { LocaleList.forLanguageTags(it) } ?: LocaleList.getEmptyLocaleList()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun manager(context: Context) = context.getSystemService(LocaleManager::class.java)
}
