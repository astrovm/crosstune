package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Whether there's one tap now, and through what, or Shizuku stopped, which takes it away. */
internal fun UiState.withOneTap(oneTap: OneTapSetup?): UiState =
    copy(canSetUpInOneTap = oneTap?.available() == true, oneTapRoot = oneTap?.root() == true, shizukuStopped = oneTap?.shizukuStopped() == true)

/** Runs Shizuku/root one-tap setup and drives Fix Center step navigation. */
internal class OneTapFixes(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val oneTap: OneTapSetup?,
    private val hasFollowAccess: () -> Boolean,
    private val refreshAfterSetup: () -> Unit
) {
    private var uiState by screen

    /** Shizuku can start or stop at any time, which takes setting up in one tap with it. */
    private val stopWatching = oneTap?.watch { uiState = uiState.withOneTap(oneTap) }

    fun withOneTap(state: UiState): UiState = state.withOneTap(oneTap)

    fun close() {
        stopWatching?.invoke()
    }

    /**
     * Does all there is to fix, through Shizuku or root: stops the apps in the way, allows the
     * links, the microphone, lyrics following music apps, and a late reminder's exact minute. What it couldn't do is still there to fix by hand.
     */
    fun setUp() {
        val setup = oneTap ?: return
        if (uiState.settingUpInOneTap) return
        val state = uiState
        uiState = uiState.copy(settingUpInOneTap = true, oneTapFailed = false)
        scope.launch {
            val worked = inOneTap(
                setup, apps = state.blockingApps.orEmpty().map { it.packageName }, links = state.interceptsAnything,
                follow = !state.canFollowApps, microphone = state.microphone != MicAccess.ALLOWED, exact = state.reminder.late
            )
            uiState = uiState.copy(settingUpInOneTap = false, oneTapFailed = !worked)
            refreshAfterSetup()
        }
    }

    /**
     * Fixes [fix] in one tap, through Shizuku or root, after setup as during it, rather than by hand,
     * and [then] does what it was for; what it couldn't is left to the steps. Whether there's one tap to try.
     */
    fun fix(fix: OneTapFix, then: () -> Unit = {}): Boolean {
        val setup = oneTap ?: return false
        if (!uiState.canSetUpInOneTap) return false
        uiState.fixingInOneTap?.let { return it == fix }
        uiState = uiState.copy(fixingInOneTap = fix)
        scope.launch {
            val worked = inOneTap(
                setup, links = fix == OneTapFix.LINKS, follow = fix == OneTapFix.FOLLOW, floating = fix == OneTapFix.FLOAT, exact = fix == OneTapFix.EXACT
            )
            val need = when (fix) {
                OneTapFix.LINKS -> Need.Links
                OneTapFix.FOLLOW -> Need.Follow
                OneTapFix.FLOAT -> Need.Float
                OneTapFix.EXACT -> Need.Exact
            }
            uiState = uiState.copy(fixingInOneTap = null, fixes = if (worked) uiState.fixes else Fixes(list = uiState.fixes?.list == true, steps = listOf(need), failed = true))
            refreshAfterSetup()
            if (worked) then()
        }
        return true
    }

    private suspend fun inOneTap(
        setup: OneTapSetup,
        apps: List<String> = emptyList(),
        links: Boolean,
        follow: Boolean,
        microphone: Boolean = false,
        floating: Boolean = false,
        exact: Boolean
    ): Boolean {
        val worked = setup.setUp(apps = apps, links = links, follow = follow, microphone = microphone, floating = floating, exact = exact)
        // Android lets Crosstune follow music apps a moment after it's told to.
        if (worked && follow) {
            var waits = 0
            while (!hasFollowAccess() && waits++ < FOLLOW_WAITS) delay(FOLLOW_WAIT_MS)
        }
        return worked
    }

    /** The list of things to fix, from the bar; one tap starts afresh there. */
    fun openFixes() {
        uiState = uiState.copy(fixes = Fixes(list = true), oneTapFailed = false)
    }

    /** The steps of [needs], one at a time, from the list or wherever they're needed. */
    fun fixSteps(needs: List<Need>) {
        uiState = uiState.copy(fixes = Fixes(list = uiState.fixes?.list == true, steps = needs))
    }

    /** On to the next thing to fix, done or skipped; after the last, back to the list, or out. */
    fun nextFix() {
        val fixes = uiState.fixes ?: return
        uiState = uiState.copy(fixes = if (fixes.at + 1 < fixes.steps.size) fixes.copy(at = fixes.at + 1) else fixes.listed())
    }

    /** Out of the steps, back to the list they came from, if they did. */
    fun fixBack() {
        uiState = uiState.copy(fixes = uiState.fixes?.listed())
    }

    private fun Fixes.listed(): Fixes? = Fixes(list = true).takeIf { list }

    fun closeFixes() {
        uiState = uiState.copy(fixes = null)
    }

    /**
     * Before Android 12, which can't tell, a test link to [host] reached Crosstune: its links open
     * here, so the app of the service the link is of doesn't take them.
     */
    fun linkTested(host: String?) {
        val service = LinkInterception.HOSTS.keys.firstOrNull { host == testHost(it) }
        val apps = uiState.installedSourceApps.filter { service != null && MusicService.ofPackage(it.packageName) == service }
        uiState = uiState.copy(linksTested = uiState.linksTested + Need.Links.key + apps.map { Need.StopApp(it).key })
    }

    private companion object {
        /** How many times, and how long apart, setup in one tap looks for lyrics being let follow music apps. */
        const val FOLLOW_WAITS = 10
        const val FOLLOW_WAIT_MS = 100L
    }
}
