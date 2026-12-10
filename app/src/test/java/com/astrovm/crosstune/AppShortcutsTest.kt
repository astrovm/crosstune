package com.astrovm.crosstune

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import androidx.compose.ui.graphics.ImageBitmap
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.File

/** The launcher's shortcuts: the latest songs, and where a shortcut that was used leads. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppShortcutsTest {

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val covers = mutableListOf<String>()

    private fun song(n: Int, cover: String?) = HistoryEntry(
        MusicLink(MusicService.DEEZER, ItemType.TRACK, "$n", "https://www.deezer.com/track/$n"),
        MusicMetadata("Title $n", "Artist $n", artworkUrl = cover)
    )

    private fun shortcuts(context: Context = app) = AppShortcuts(context) { url -> ImageBitmap(2, 2).also { covers += url } }

    private fun listed() = app.getSystemService(ShortcutManager::class.java).dynamicShortcuts.sortedBy { it.rank }.map { it.shortLabel.toString() }

    @Test
    fun aSongWithACoverAsksForItAndOneWithoutDoesNot() = runBlocking {
        shortcuts().update(listOf(song(1, "https://img.example/1.jpg"), song(2, null)), shareSheet = false, app = null)
        assertEquals(listOf("Title 1", "Title 2"), listed())
        assertEquals(listOf("https://img.example/1.jpg"), covers)
    }

    @Test
    @Config(sdk = [30])
    fun theLauncherLeavesRoomForTheBuiltInShortcutAndKeepsTheShareActions() = runBlocking {
        val manager = app.getSystemService(ShortcutManager::class.java)
        val launcher = shadowOf(manager)
        launcher.setMaxShortcutCountPerActivity(5)
        // Reserve one slot as Android does for the copied-link shortcut from shortcuts.xml.
        launcher.setManifestShortcuts(listOf(ShortcutInfo.Builder(app, "copied-link")
            .setShortLabel("Copied link")
            .setIntent(Intent(MainActivity.ACTION_PASTE_FROM_CLIPBOARD))
            .build()))

        shortcuts().update(listOf(song(1, null), song(2, null)), shareSheet = true, app = MusicService.DEEZER)

        assertEquals(listOf("Title 1", "Title 2", app.getString(R.string.target_deezer), app.getString(R.string.share_link_button)), listed())
        val share = manager.dynamicShortcuts.single { it.id == "action:SHARE" }
        assertTrue(ReflectionHelpers.callInstanceMethod<Boolean>(share, "isLongLived"))
        assertEquals(4, share.rank)
        val icon = ReflectionHelpers.callInstanceMethod<Icon>(share, "getIcon")
        assertEquals(R.drawable.ic_shortcut_share, icon.resId)
    }

    @Test
    fun withoutAShortcutServiceNothingIsChanged() = runBlocking {
        shortcuts().update(listOf(song(1, null)), shareSheet = false, app = null)
        val without = object : ContextWrapper(app) {
            override fun getSystemServiceName(serviceClass: Class<*>): String? = null
        }
        shortcuts(without).update(emptyList(), shareSheet = false, app = null)
        assertEquals(listOf("Title 1"), listed())
    }

    @Test
    fun theShareActionAShortcutDoesIsReadFromItsId() {
        fun chosen(id: String?) = AppShortcuts.chosenAction(Intent().apply { if (id != null) putExtra(Intent.EXTRA_SHORTCUT_ID, id) })
        assertEquals(AppShortcuts.ShareAction.SHARE, chosen("action:SHARE"))
        assertEquals(AppShortcuts.ShareAction.SHOW, chosen("action:SHOW"))
        assertNull(chosen("action:LOSE"))
        assertNull(chosen("open_in:DEEZER"))
        assertNull(chosen(null))
    }

    @Test
    fun theDevBuildHasTheSameShortcutsPointingAtItself() {
        // Comments aside, the dev build's copy is the app's, opening the dev build instead.
        fun shortcuts(build: String) = File("src/$build/res/xml/shortcuts.xml").readText().replace(Regex("""\s*<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
        assertEquals(shortcuts("main"), shortcuts("debug").replace("""android:targetPackage="com.astrovm.crosstune.dev${'"'}""", """android:targetPackage="com.astrovm.crosstune${'"'}"""))
    }
}
