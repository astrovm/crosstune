package com.astrovm.crosstune

import android.app.Activity
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppLanguageTest {

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val olderAndroid = Build.VERSION_CODES.S_V2

    @After
    fun forgetLanguage() {
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun olderAndroidSavesTheLanguageAndAppliesItToEachScreen() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        AppLanguage.set(activity, "ja", olderAndroid)
        assertEquals("ja", AppLanguage.current(app, olderAndroid))
        assertEquals("ja", AppLanguage.wrap(app, olderAndroid).resources.configuration.locales[0].language)

        AppLanguage.set(activity, null, olderAndroid)
        assertNull(AppLanguage.current(app, olderAndroid))
        assertSame(app, AppLanguage.wrap(app, olderAndroid))
    }

    @Test
    fun wordsAreInThePickedLanguageOnEveryVersionAndTheContextItselfWhenNoneIsPicked() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertSame(app, AppLanguage.words(app))
        assertSame(app, AppLanguage.words(app, olderAndroid))

        AppLanguage.set(activity, "ja", olderAndroid)
        assertEquals("ja", AppLanguage.words(app, olderAndroid).resources.configuration.locales[0].language)
        AppLanguage.set(activity, "ja")
        assertEquals("ja", AppLanguage.words(app).resources.configuration.locales[0].language)
        AppLanguage.set(activity, null)
    }

    @Test
    fun newerAndroidAppliesTheLanguageItself() {
        assertSame(app, AppLanguage.wrap(app))
    }

    @Test
    fun newerAndroidKeepsTheLanguageWithAndroidAndFollowsThePhoneWhenNoneIsPicked() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        AppLanguage.set(activity, "ja")
        assertEquals("ja", AppLanguage.current(activity))
        AppLanguage.set(activity, null)
        assertNull(AppLanguage.current(activity))
    }

    @Test
    fun needsRecreateOnlyBelowAndroid13WhenThePickedLanguageChanged() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertFalse(AppLanguage.needsRecreate(app, shown = null, sdk = olderAndroid))
        AppLanguage.set(activity, "ja", olderAndroid, recreate = false)
        assertTrue(AppLanguage.needsRecreate(app, shown = null, sdk = olderAndroid))
        assertFalse(AppLanguage.needsRecreate(app, shown = "ja", sdk = olderAndroid))
        assertTrue(AppLanguage.needsRecreate(app, shown = "de", sdk = olderAndroid))
        AppLanguage.set(activity, null, olderAndroid, recreate = false)
        assertTrue(AppLanguage.needsRecreate(app, shown = "ja", sdk = olderAndroid))
        // At Android 13 (exact boundary) and newer, Android recreates screens itself even when languages differ.
        AppLanguage.set(activity, "ja")
        assertFalse(AppLanguage.needsRecreate(app, shown = "de", sdk = Build.VERSION_CODES.TIRAMISU))
        assertFalse(AppLanguage.needsRecreate(app, shown = "de"))
        AppLanguage.set(activity, null)
        assertFalse(AppLanguage.needsRecreate(app, shown = "de", sdk = Build.VERSION_CODES.TIRAMISU))
    }

    @Test
    fun aTagThatNamesNoLanguageHasNoName() {
        assertEquals("", AppLanguage.displayName("und"))
    }

    @Test
    fun namesEachLanguageInThatLanguage() {
        assertEquals("Español", AppLanguage.displayName("es"))
        assertEquals("日本語", AppLanguage.displayName("ja"))
        assertEquals("Português (Brasil)", AppLanguage.displayName("pt-BR"))
        assertEquals("简体中文", AppLanguage.displayName("zh-CN"))
        assertEquals("繁體中文", AppLanguage.displayName("zh-TW"))
        assertEquals("Español (Argentina)", AppLanguage.displayName("es-AR"))
    }

    @Test
    fun lyricsAreTranslatedIntoALanguageAsSpokenSomewhere() {
        assertEquals("es-ES", AppLanguage.translationTag("es-ES"))
        assertEquals("de", AppLanguage.translationTag("de"))
        // One saved before regions, or a region not listed, is its language's first.
        assertEquals("es-AR", AppLanguage.translationTag("es"))
        assertEquals("en-US", AppLanguage.translationTag("en-AU"))
        assertNull(AppLanguage.translationTag("sv"))
        // Each has a flag.
        AppLanguage.translationTags.forEach { assertNotNull(it, AppLanguage.flag(it)) }
        // Each is a language a song can be told to be in: any variety of it, but Chinese by how it's written.
        assertEquals("es", AppLanguage.untranslatedTag("es-AR"))
        assertEquals("en", AppLanguage.untranslatedTag("en-GB"))
        assertEquals("zh-TW", AppLanguage.untranslatedTag("zh-TW"))
        assertEquals("zh-CN", AppLanguage.untranslatedTag("zh-CN"))
        AppLanguage.translationTags.forEach { assertTrue(it, AppLanguage.untranslatedTag(it) in AppLanguage.untranslatedTags) }
        // Each app language has a flag, and lyrics can be translated into it.
        AppLanguage.tags.forEach { assertNotNull(it, AppLanguage.flag(it)); assertNotNull(it, AppLanguage.translationTag(it)) }
        assertEquals("zh-TW", AppLanguage.translationTag("zh-TW"))
    }
}
