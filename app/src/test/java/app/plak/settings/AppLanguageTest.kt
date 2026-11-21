package app.plak.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AppLanguageTest {
    @Test
    fun languageTagsMapToTheChoice() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLanguageTags(""))
        assertEquals(AppLanguage.TURKISH, AppLanguage.fromLanguageTags("tr"))
        assertEquals(AppLanguage.TURKISH, AppLanguage.fromLanguageTags("tr-TR"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromLanguageTags("en-US,tr-TR"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromLanguageTags("EN"))
        // A language the app is not translated into shows as "phone's language".
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLanguageTags("de-DE"))
    }
}
