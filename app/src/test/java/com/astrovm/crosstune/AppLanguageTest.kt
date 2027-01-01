package com.astrovm.crosstune

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class AppLanguageTest {

    class LanguageScreen : Activity() {
        var recreates = 0
        override fun recreate() {
            recreates++
        }
    }

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val olderAndroid = Build.VERSION_CODES.S_V2

    @After
    fun forgetLanguage() {
        app.getSharedPreferences(MainViewModel.PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    // These checks need an activity context, not a visible window. Close the activity on failure too.
    private fun <A : Activity> inActivity(type: Class<A>, check: (A) -> Unit) {
        Robolectric.buildActivity(type).create().use { check(it.get()) }
    }

    @Test
    @Config(sdk = [26], qualifiers = "en")
    fun changingLanguageRenamesOnlyTheChannelsAlreadyInUse() = inActivity(LanguageScreen::class.java) { activity ->
        val notices = app.getSystemService(NotificationManager::class.java)
        val names = mapOf(
            "practice_reminders" to R.string.practice_reminders, "return" to R.string.return_channel,
            "chatgpt_sign_in" to R.string.chatgpt_channel, "hearing" to R.string.hearing_channel, "floating_lyrics" to R.string.floating_channel
        )
        fun checkNames(words: Context) {
            for ((id, name) in names) {
                val channel = checkNotNull(notices.getNotificationChannel(id))
                assertEquals(id, words.getString(name), channel.name.toString())
                assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
                assertFalse(channel.canShowBadge())
            }
            assertEquals("Other", notices.getNotificationChannel("other")?.name)
        }
        notices.createNotificationChannel(NotificationChannel("other", "Other", NotificationManager.IMPORTANCE_DEFAULT))
        AppLanguage.set(activity, "de")
        assertEquals(setOf("other"), notices.notificationChannels.map { it.id }.toSet())
        for ((id, name) in names) {
            notices.createNotificationChannel(NotificationChannel(id, app.getString(name), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
        AppLanguage.set(activity, "de")
        checkNames(AppLanguage.wordsFor(app, "de"))
        AppLanguage.set(activity, null)
        checkNames(app)
    }

    @Test
    fun olderAndroidSavesTheLanguageAndAppliesItToEachScreen() = inActivity(LanguageScreen::class.java) { activity ->
        AppLanguage.set(activity, "ja", olderAndroid)
        assertEquals("ja", AppLanguage.current(app, olderAndroid))
        assertEquals("ja", AppLanguage.wrap(app, olderAndroid).resources.configuration.locales[0].language)

        AppLanguage.set(activity, null, olderAndroid)
        assertNull(AppLanguage.current(app, olderAndroid))
        assertSame(app, AppLanguage.wrap(app, olderAndroid))
        assertEquals(2, activity.recreates)
    }

    @Test
    fun wordsAreInThePickedLanguageOnEveryVersionAndTheContextItselfWhenNoneIsPicked() = inActivity(Activity::class.java) { activity ->
        assertSame(app, AppLanguage.words(app))
        assertSame(app, AppLanguage.words(app, olderAndroid))

        AppLanguage.set(activity, "ja", olderAndroid)
        assertEquals("ja", AppLanguage.words(app, olderAndroid).resources.configuration.locales[0].language)
        AppLanguage.set(activity, "ja")
        assertEquals("ja", AppLanguage.words(app).resources.configuration.locales[0].language)
        AppLanguage.set(activity, null)
    }

    @Test
    @Config(sdk = [33])
    fun newerAndroidAppliesTheLanguageItself() = inActivity(LanguageScreen::class.java) { activity ->
        // Keep the language picked before updating Android. It must no longer wrap screens.
        AppLanguage.set(activity, "ja", olderAndroid)
        assertEquals("ja", AppLanguage.current(app, olderAndroid))
        assertSame(app, AppLanguage.wrap(app))
    }

    @Test
    @Config(sdk = [33])
    fun newerAndroidKeepsTheLanguageWithAndroidAndFollowsThePhoneWhenNoneIsPicked() = inActivity(LanguageScreen::class.java) { activity ->
        AppLanguage.set(activity, "ja")
        assertEquals("ja", AppLanguage.current(activity))
        AppLanguage.set(activity, null)
        assertNull(AppLanguage.current(activity))
        assertEquals(0, activity.recreates)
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
    fun aLanguageHasTheCodeEveryServiceTakes() {
        // Java's old codes, which some phones still say, and Norwegian as one language.
        val codes = mapOf("in" to "id", "iw" to "he", "ji" to "yi", "nb" to "no", "nn" to "nn", "es" to "es", "" to "")
        assertEquals(codes, codes.mapValues { (code, _) -> AppLanguage.codeOf(code) })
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
