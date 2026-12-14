package com.astrovm.crosstune

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.random.Random

/** Looking for a newer Crosstune on GitHub, for a copy installed from a file. */
@RunWith(RobolectricTestRunner::class)
class UpdatesTest {

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val fake = FakeSpotify()
    private val prefs = app.getSharedPreferences("updates_test", Context.MODE_PRIVATE)
    private var clock = 1_000_000_000L

    private fun checker(installed: String = "2.8.16", flavor: String = "play") =
        UpdateChecker(fake.client(), prefs, installed, now = { clock }, flavor = flavor)

    /** GitHub's latest release, [tag], with [assets] by name. */
    private fun release(tag: String, vararg assets: String) {
        fake.handler = { request ->
            val list = assets.joinToString(",") { """{"name":"$it","browser_download_url":"https://github.com/astrovm/crosstune/releases/download/$tag/$it"}""" }
            FakeSpotify.html(request, """{"tag_name":"$tag","assets":[$list]}""")
        }
    }

    @Test
    fun aNewerReleaseIsTheUpdateWithItsApk() = runBlocking {
        release("v2.9.0", "notes.txt", "Crosstune-v2.9.0.apk")
        assertEquals(Update("2.9.0", "https://github.com/astrovm/crosstune/releases/download/v2.9.0/Crosstune-v2.9.0.apk"), checker().newer())
        assertEquals(listOf("https://api.github.com/repos/astrovm/crosstune/releases/latest"), fake.requestedUrls)
    }

    @Test
    fun eachFlavorSelectsItsOwnApkInEitherOrder() = runBlocking {
        val play = "Crosstune-v2.9.0.apk"
        val foss = "Crosstune-v2.9.0-foss.apk"
        for (assets in listOf(arrayOf(foss, play), arrayOf(play, foss))) {
            for ((flavor, name) in listOf("play" to play, "foss" to foss)) {
                prefs.edit().clear().commit()
                release("v2.9.0", *assets)
                val url = "https://github.com/astrovm/crosstune/releases/download/v2.9.0/$name"
                assertEquals(url, checker(flavor = flavor).newer()?.apkUrl)
                fake.handler = { throw java.io.IOException("offline") }
                assertEquals(url, checker(flavor = flavor).newer()?.apkUrl)
            }
        }
    }

    @Test
    fun wrongMissingOrStaleApksAreNotUpdates() = runBlocking {
        for ((flavor, name) in listOf("play" to "Crosstune-v2.9.0-foss.apk", "foss" to "Crosstune-v2.9.0.apk")) {
            release("v2.9.0", name, "Crosstune-v2.8.0.apk")
            assertNull(checker(flavor = flavor).newer())
            prefs.edit().putLong("update_checked", clock).putString("update_version", "2.9.0")
                .putString("update_apk", "https://github.com/astrovm/crosstune/releases/download/v2.9.0/$name").commit()
            assertNull(checker(flavor = flavor).newer())
            prefs.edit().clear().commit()
        }
        prefs.edit().putLong("update_checked", clock).putString("update_version", "2.10.0")
            .putString("update_apk", "https://github.com/astrovm/crosstune/releases/download/v2.9.0/Crosstune-v2.9.0.apk").commit()
        assertNull(checker().newer())
    }

    @Test
    fun anApkAddressMustMatchItsAssetAndTag() = runBlocking {
        fake.handler = { request ->
            FakeSpotify.html(request, """{"tag_name":"v2.9.0","assets":[{"name":"Crosstune-v2.9.0.apk","browser_download_url":"https://github.com/astrovm/crosstune/releases/download/v2.9.0/Crosstune-v2.9.0-foss.apk"}]}""")
        }
        assertNull(checker().newer())
    }

    @Test
    fun aTagWithoutVAlsoKeepsItsApk() = runBlocking {
        release("2.9.0", "Crosstune-2.9.0.apk")
        val url = "https://github.com/astrovm/crosstune/releases/download/2.9.0/Crosstune-2.9.0.apk"
        assertEquals(url, checker().newer()?.apkUrl)
        assertEquals(url, checker().newer()?.apkUrl)
    }

    @Test
    fun theSameOrAnOlderReleaseIsNone() = runBlocking {
        release("v2.8.16", "Crosstune-v2.8.16.apk")
        assertNull(checker().newer())
        clock += DAY_MS
        release("v2.8.15", "Crosstune-v2.8.15.apk")
        assertNull(checker().newer())
    }

    @Test
    fun githubIsAskedAtMostOnceADay() = runBlocking {
        release("v2.9.0", "Crosstune-v2.9.0.apk")
        assertEquals("2.9.0", checker().newer()?.version)
        // Within the day, what it said is kept, and still says so once this copy's updated.
        clock += DAY_MS - 1
        assertEquals("2.9.0", checker().newer()?.version)
        assertNull(checker(installed = "2.9.0").newer())
        assertEquals(1, fake.requestedUrls.size)
        // A day on, it's asked again.
        clock += 1
        release("v2.10.0", "Crosstune-v2.10.0.apk")
        assertEquals("2.10.0", checker().newer()?.version)
        assertEquals(2, fake.requestedUrls.size)
    }

    @Test
    fun noAnswerIsNoUpdateAndIsAskedAgainNextTime() = runBlocking {
        fake.handler = { request -> FakeSpotify.html(request, "", code = 503) }
        assertNull(checker().newer())
        fake.handler = { request -> FakeSpotify.html(request, "not json") }
        assertNull(checker().newer())
        fake.handler = { throw java.io.IOException("offline") }
        assertNull(checker().newer())
        // A release with no APK, or no version, isn't one to update to.
        release("v2.9.0", "notes.txt")
        assertNull(checker().newer())
        release("", "Crosstune.apk")
        assertNull(checker().newer())
        assertEquals(5, fake.requestedUrls.size)
        release("v2.9.0", "Crosstune-v2.9.0.apk")
        assertEquals("2.9.0", checker().newer()?.version)
    }

    @Test
    fun aBareTagPrefixDoesNotCacheAnEmptyVersionAndHideTheNextRelease() = runBlocking {
        release("v", "Crosstune-v.apk")
        assertNull(checker().newer())
        release("v2.9.0", "Crosstune-v2.9.0.apk")
        assertEquals("2.9.0", checker().newer()?.version)
        assertEquals(2, fake.requestedUrls.size)
    }

    @Test
    fun aVersionIsNewerByItsFirstNumberThatDiffers() {
        assertTrue(UpdateChecker.isNewer("2.8.17", "2.8.16"))
        assertTrue(UpdateChecker.isNewer("2.10.0", "2.9.9"))
        assertTrue(UpdateChecker.isNewer("3.0.0", "2.99.99"))
        assertTrue(UpdateChecker.isNewer("2.8.17", "2.8.16-dev"))
        assertTrue(UpdateChecker.isNewer("2.8.16", "2.8.16-dev"))
        // The same version, however it's written, is never newer than itself.
        assertFalse(UpdateChecker.isNewer("2.8.16", "2.8.16"))
        assertFalse(UpdateChecker.isNewer("2.27.0-rc.1", "2.27.0-rc.1"))
        assertFalse(UpdateChecker.isNewer("2.08.016", "2.8.16"))
        assertFalse(UpdateChecker.isNewer("2.8.16", "2.08.016"))
        assertFalse(UpdateChecker.isNewer("2.8.15", "2.8.16"))
        // Each number counts by value, up to the largest there is.
        assertTrue(UpdateChecker.isNewer("2.8.2147483647", "2.8.999"))
        assertTrue(UpdateChecker.isNewer("2.100.0", "2.99.0"))
        // A test version comes before its version, and after the one before.
        assertTrue(UpdateChecker.isNewer("2.27.0", "2.27.0-rc.1"))
        assertTrue(UpdateChecker.isNewer("2.27.0", "2.27.0.1"))
        assertTrue(UpdateChecker.isNewer("2.28.0", "2.27.0.1"))
        assertFalse(UpdateChecker.isNewer("2.27.0-rc.1", "2.27.0"))
        assertFalse(UpdateChecker.isNewer("2.26.0", "2.27.0-rc.1"))
        assertFalse(UpdateChecker.isNewer("2.27.0-rc.2", "2.27.0-rc.1"))
        // What isn't X.Y.Z is never newer, and nothing is newer than it.
        assertFalse(UpdateChecker.isNewer("2.9.0", "2.8.99999999999"))
        assertFalse(UpdateChecker.isNewer("2.8.99999999999", "2.8.16"))
        assertFalse(UpdateChecker.isNewer("2.9.0.", "2.8.16"))
        assertFalse(UpdateChecker.isNewer("2.9", "2.8.16"))
        assertFalse(UpdateChecker.isNewer("2.9.0", "beta"))
        assertFalse(UpdateChecker.isNewer("next", "2.8.16"))
    }

    @Test
    fun ofAnyTwoDifferentVersionsExactlyOneIsNewer() {
        val random = Random(17)
        repeat(500) {
            val one = List(3) { random.nextInt(0, 12) }
            val other = List(3) { random.nextInt(0, 12) }
            val (a, b) = one.joinToString(".") to other.joinToString(".")
            if (one == other) assertFalse(UpdateChecker.isNewer(a, b))
            else assertTrue("$a $b", UpdateChecker.isNewer(a, b) != UpdateChecker.isNewer(b, a))
        }
    }

    @Test
    fun onlyACopyInstalledFromAFileLooksForUpdates() {
        val packages = shadowOf(app.packageManager)
        fun installedBy(installer: String?) = packages.setInstallSourceInfo(app.packageName, null, null, null, installer, null, PackageInstaller.PACKAGE_SOURCE_UNSPECIFIED)
        // Over USB, or by Android's own installer, it's from a file.
        installedBy(null)
        assertTrue(installedFromAFile(app))
        installedBy("com.google.android.packageinstaller")
        assertTrue(installedFromAFile(app))
        // An app store updates its own.
        for (store in listOf("com.android.vending", "org.fdroid.fdroid", "dev.imranr.obtainium")) {
            installedBy(store)
            assertFalse(store, installedFromAFile(app))
        }
    }

    @Test
    @Config(sdk = [30])
    fun android11StartsUsingTheInstallSource() {
        val packages = shadowOf(app.packageManager)
        packages.setInstallSourceInfo(app.packageName, null, "com.android.vending")
        assertFalse(installedFromAFile(app))
        packages.setInstallSourceInfo(app.packageName, null, "com.google.android.packageinstaller")
        assertTrue(installedFromAFile(app))
    }

    @Test
    @Config(sdk = [29])
    @Suppress("DEPRECATION")
    fun beforeAndroid11TheInstallerIsAskedTheOldWay() {
        app.packageManager.setInstallerPackageName(app.packageName, "com.android.vending")
        assertFalse(installedFromAFile(app))
        app.packageManager.setInstallerPackageName(app.packageName, "com.android.packageinstaller")
        assertTrue(installedFromAFile(app))
    }

    @Test
    fun onlyTheReleasedAppLooksForUpdates() {
        // Tests run the dev build, which GitHub doesn't have.
        assertEquals("com.astrovm.crosstune.dev", app.packageName)
        assertFalse(isRelease(app))
        val checks = MainActivity.checksForUpdates
        assertFalse(checks(app))
        // Simulate the released package as well as its release flags.
        val release = object : android.content.ContextWrapper(app) {
            override fun getPackageName() = "com.astrovm.crosstune"
        }
        app.applicationInfo.flags = app.applicationInfo.flags or ApplicationInfo.FLAG_DEBUGGABLE
        assertFalse(isRelease(release))
        app.applicationInfo.flags = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE.inv()
        assertTrue(isRelease(release))
        // And only from a file.
        shadowOf(app.packageManager).setInstallSourceInfo(release.packageName, null, null, null, "com.android.vending", null, PackageInstaller.PACKAGE_SOURCE_STORE)
        assertFalse(checks(release))
        shadowOf(app.packageManager).setInstallSourceInfo(release.packageName, null, null, null, null, null, PackageInstaller.PACKAGE_SOURCE_UNSPECIFIED)
        assertTrue(checks(release))
        app.applicationInfo.flags = app.applicationInfo.flags or ApplicationInfo.FLAG_DEBUGGABLE
        assertFalse(checks(release))
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }

    @Test
    fun anApkWithNoDownloadAddressIsNoUpdate() = runBlocking {
        fake.handler = { request -> FakeSpotify.html(request, """{"tag_name":"v2.9.0","assets":[{"name":"Crosstune-v2.9.0.apk"}]}""") }
        assertNull(checker().newer())
    }

    @Test
    fun aClockSetBackAsksGithubAgainInsteadOfTrustingWhatWasKept() = runBlocking {
        release("v2.9.0", "Crosstune-v2.9.0.apk")
        assertEquals("2.9.0", checker().newer()?.version)
        clock -= 1_000
        release("v2.10.0", "Crosstune-v2.10.0.apk")
        assertEquals("2.10.0", checker().newer()?.version)
        assertEquals(2, fake.requestedUrls.size)
    }

    @Test
    fun halfOfWhatWasKeptIsNothingKept() = runBlocking {
        fake.handler = { request -> FakeSpotify.html(request, "", code = 503) }
        prefs.edit().putLong("update_checked", clock).putString("update_apk", "https://example.com/a.apk").commit()
        assertNull(checker().newer())
        prefs.edit().remove("update_apk").putString("update_version", "2.9.0").commit()
        assertNull(checker().newer())
        assertEquals(emptyList<String>(), fake.requestedUrls)
    }

    @Test
    fun anAppAndroidDoesntKnowIsNotInstalledFromAFile() {
        val stranger = object : android.content.ContextWrapper(app) {
            override fun getPackageName() = "com.example.stranger"
        }
        assertFalse(installedFromAFile(stranger))
    }
}
