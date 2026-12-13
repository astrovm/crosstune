package com.astrovm.crosstune

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.annotation.DrawableRes
import androidx.annotation.VisibleForTesting
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.focusable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import android.os.Build
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.astrovm.crosstune.ui.theme.Palette
import com.astrovm.crosstune.ui.theme.wallpaperColors
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonSkippableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.em
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import androidx.compose.runtime.NonRestartableComposable

@Composable
internal fun SettingsScreen(
    state: UiState,
    actions: ScreenActions,
    onBack: () -> Unit,
    // Kept by the caller, so coming back from a guide returns to the same source's page.
    openSource: String? = null,
    onOpenSource: (String?) -> Unit = {},
    licenseCache: LicenseCache? = null
) {
    val sources = sourceSettings(state, actions)
    // Kept out here, so a list is where it was on coming back from a page.
    val listScroll = rememberScrollState()
    val aboutScroll = rememberScrollState()
    val sourcesScroll = rememberScrollState()
    val page = openSource?.takeIf { key -> key in PARENTS || sources.any { it.key == key } }
    // The page just left for the one it opened from, so the row that opened it has the remote again.
    val previous = remember { arrayOfNulls<String>(1) }
    val backFrom = remember(page) { previous[0]?.takeIf { parent(it) == page } }
    SideEffect { previous[0] = page }
    // Back from a page: the one it opened from, or the list.
    val up = page?.let(::parent)
    SwipedBackPages(page, back = up, label = "source", forward = { from, to -> depth(to) > depth(from) }, onBack = { onOpenSource(up) }) { key ->
        val item = sources.firstOrNull { it.key == key }
        val back = { onOpenSource(key?.let(::parent)) }
        if (key == CHATGPT_PAGE) {
            ChatGptPage(state, actions, onBack = back)
        } else if (key == ABOUT_PAGE) {
            AboutPage(aboutScroll, onBack = back, onOpen = onOpenSource, backFrom)
        } else if (key == VISUALS_PAGE) {
            VisualsPage(state.visualsSettings, actions, onBack = back)
        } else if (key == OFFLINE_PAGE) {
            OfflinePage(state, actions, onBack = back)
        } else if (key == LICENSES_PAGE) {
            LicensesPage(licenseCache, onBack = back)
        } else if (key == SOURCES_PAGE) {
            SourcesPage(state, actions, sources, sourcesScroll, onOpen = onOpenSource, onBack = back)
        } else if (item != null) {
            SourcePage(item, state.destinations, state.installed, state.claimingAppsBySource.orEmpty(), state.onlyMusicVideos, actions, fixingLinks = state.fixingInOneTap == OneTapFix.LINKS, onBack = back)
        } else {
            SettingsList(state, actions, sources, listScroll, onBack, onOpenSource, backFrom)
        }
    }
    // Over whichever page is open, as the sign-in comes back to any of them.
    if (state.chatGpt.welcome) ChatGptWelcome(onDismiss = actions.onDismissChatGptWelcome)
}

/** The pages the list opens, besides the sources' and the visuals'. */
private const val CHATGPT_PAGE = "chatgpt"
private const val ABOUT_PAGE = "about"

/** Each page with the page its row is on: none for the list's own. A source's own page, not here, opens from the sources'. */
private val PARENTS = mapOf(
    SOURCES_PAGE to null,
    CHATGPT_PAGE to null,
    VISUALS_PAGE to null,
    OFFLINE_PAGE to null,
    ABOUT_PAGE to null,
    LICENSES_PAGE to ABOUT_PAGE
)

/** The page [key]'s row is on, which Back returns to; none for the list. */
private fun parent(key: String): String? = if (key in PARENTS) PARENTS[key] else SOURCES_PAGE

/** How many pages down from the list [key] is, which says the way a page slides in. */
@VisibleForTesting
internal fun depth(key: String?): Int = if (key == null) 0 else 1 + depth(parent(key))

/** A modifier for each row that opens one of [pages]; the row of the page gone [backFrom] has the remote again. */
@Composable
private fun pageOpeners(pages: List<String>, backFrom: String?): (String) -> Modifier {
    val openers = remember { pages.associateWith { FocusRequester() } }
    LaunchedEffect(backFrom) { openers[backFrom.orEmpty()]?.requestFocus() }
    return { page -> Modifier.focusRequester(openers.getValue(page)) }
}

/** Once there's been a session to take the time from; the time is set from the bell on the practice list. */
@Composable
private fun ReminderSetting(state: UiState, actions: ScreenActions) {
    val minute = state.reminderMinute ?: return
    SectionHeader(stringResource(R.string.saved_practice))
    Group {
        SettingSwitch(
            label = stringResource(R.string.practice_reminders),
            description = when {
                state.reminder.blocked -> stringResource(R.string.practice_reminder_blocked)
                state.reminder.on -> reminderTime(LocalContext.current, minute)
                else -> null
            },
            checked = state.reminder.working,
            onCheckedChange = actions.onReminderChange
        )
        // A problem, so in words: Android can hold the reminder until exact access is allowed.
        if (state.reminder.late) ExactReminderRow(state, actions.onReminderExact)
    }
}

/** Allows exact reminders in one tap when available, or opens Android's page. */
@Composable
private fun ExactReminderRow(state: UiState, onClick: () -> Unit) {
    val oneTap = state.canSetUpInOneTap
    Row(
        modifier = Modifier.fillMaxWidth().then(if (oneTap) Modifier else Modifier.clickable(onClick = onClick)).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // At a big font, Allow goes under the words rather than squeezing them a part of a word a line.
        LabelAndValue(
            label = {
                Column {
                    LabelText(stringResource(R.string.practice_reminder_exact), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(R.string.practice_reminder_late),
                        style = MaterialTheme.typography.bodySmall.copy(hyphens = Hyphens.Auto),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            },
            modifier = Modifier.weight(1f)
        ) {
            if (oneTap) {
                OneTapButton(stringResource(R.string.allow_button), onClick, fixing = state.fixingInOneTap == OneTapFix.EXACT)
            } else {
                AppIcon(R.drawable.ic_open_in_new, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * Every setting on one list, in the order they're met: where songs open and what a link does, the
 * words' language, how the app looks, what's playing, and the app itself. What's set where it's used,
 * like who translates or when a line lights, is on the lyrics, not here.
 */
@Composable
private fun SettingsList(state: UiState, actions: ScreenActions, sources: List<SourceSettings>, scroll: ScrollState, onBack: () -> Unit, onOpen: (String?) -> Unit, backFrom: String?) {
    val opener = pageOpeners(listOf(SOURCES_PAGE, VISUALS_PAGE, OFFLINE_PAGE, CHATGPT_PAGE, ABOUT_PAGE), backFrom)
    Page(title = stringResource(R.string.settings_title), navigationIcon = { BackButton(onBack) }, scrollState = scroll) {
        Group(modifier = Modifier.padding(top = 8.dp)) {
            DefaultDestinationRow(state, actions.onTargetChange)
            LinkOpensRow(state, actions)
            // Always here: the main card asks with no tick to keep the answer, so this is where it's kept from there.
            NotFoundRow(state.notFoundAction, actions.onNotFoundActionChange)
            // A TV has nowhere to allow links in, so they can't open here: its page has only the apps and sites added by hand.
            if (state.phone == Phone.TV) {
                PageRow(stringResource(R.string.settings_custom_title), opener(SOURCES_PAGE), onOpen = { onOpen(SOURCES_PAGE) })
            } else {
                SourcesRow(sources, opener(SOURCES_PAGE), onOpen = { onOpen(SOURCES_PAGE) })
            }
        }

        ReminderSetting(state, actions)

        Spacer(Modifier.height(16.dp))
        Group {
            ThemeRow(state.theme, state.pureBlack, actions)
            PaletteRow(state.palette, actions.onPaletteChange)
            LanguageRow(actions.onLanguageChange)
            VisualsListRow(state.visualsSettings, opener(VISUALS_PAGE), onOpen = { onOpen(VISUALS_PAGE) })
        }

        Spacer(Modifier.height(16.dp))
        Group {
            SettingSwitch(
                label = stringResource(R.string.setting_playing_bar),
                description = null,
                checked = state.playingBar,
                onCheckedChange = actions.onPlayingBarChange
            )
            // With a PIN, pattern or password, the screen turned on shows the lock, and Spotify still waits.
            if (state.lockless) {
                SettingSwitch(
                    label = stringResource(R.string.setting_wakes_for_next_song),
                    description = stringResource(R.string.setting_wakes_for_next_song_description),
                    checked = state.wakesForNextSong,
                    onCheckedChange = actions.onWakesForNextSongChange
                )
            }
            // Nothing kept, there's nothing to say: the row is its name alone.
            PageRow(stringResource(R.string.offline), opener(OFFLINE_PAGE), value = offlineUsed(state.offlineUsedBytes).takeIf { state.offlineUsedBytes > 0 }, onOpen = { onOpen(OFFLINE_PAGE) })
        }

        Spacer(Modifier.height(16.dp))
        Group {
            // Signed in, the account says so.
            PageRow(stringResource(R.string.settings_chatgpt_title), opener(CHATGPT_PAGE), value = state.chatGpt.email, onOpen = { onOpen(CHATGPT_PAGE) })
            ReportRow()
            // Beside the report made by hand, the ones made without asking.
            SettingSwitch(
                label = stringResource(R.string.setting_auto_report),
                // Turned on, it also sends what was put in time by hand before, which waited on the phone.
                description = stringResource(R.string.setting_auto_report_hint),
                checked = state.autoReports == true,
                onCheckedChange = actions.onAllowAutoReports
            )
            PageRow(stringResource(R.string.settings_about_title), opener(ABOUT_PAGE), onOpen = { onOpen(ABOUT_PAGE) })
        }
    }
}

/** What a link that comes in does. Searching the app, set before it was one of these, shows only while it's still set. */
private enum class LinkOpens { PLAYS, SHOWS, SHOWS_AND_PLAYS, SEARCHES }

/**
 * "When I open a link": the song plays in the music app, by its name; or shows in Crosstune first,
 * to play from there or right away.
 */
@Composable
private fun LinkOpensRow(state: UiState, actions: ScreenActions) {
    val app = state.defaultDestination.label()
    val now = when {
        state.linksInCrosstune && state.playRightAway -> LinkOpens.SHOWS_AND_PLAYS
        state.linksInCrosstune -> LinkOpens.SHOWS
        state.playRightAway -> LinkOpens.PLAYS
        else -> LinkOpens.SEARCHES
    }
    ChoiceRow(
        label = stringResource(R.string.setting_link_opens),
        choices = listOfNotNull(
            LinkOpens.PLAYS to stringResource(R.string.link_plays_in, app),
            LinkOpens.SHOWS to stringResource(R.string.link_shows),
            LinkOpens.SHOWS_AND_PLAYS to stringResource(R.string.link_shows_and_plays),
            (LinkOpens.SEARCHES to stringResource(R.string.search_in_destination, app)).takeIf { now == LinkOpens.SEARCHES }
        ),
        selected = now,
        onSelect = { picked ->
            val shows = picked == LinkOpens.SHOWS || picked == LinkOpens.SHOWS_AND_PLAYS
            if (shows != state.linksInCrosstune) actions.onShowInCrosstuneFirstChange(shows)
            // The search, picked again where it's set, stays a search.
            val plays = picked == LinkOpens.PLAYS || picked == LinkOpens.SHOWS_AND_PLAYS
            if (plays != state.playRightAway) actions.onPlayRightAwayChange(plays)
        }
    )
}

/** Opens the form to say what went wrong; closed, its row has the remote again. */
@Composable
private fun ReportRow() {
    var reporting by rememberSaveable { mutableStateOf(false) }
    val reportRow = remember { FocusRequester() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(reportRow)
            .clickable { reporting = true }
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LabelText(stringResource(R.string.report_problem), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        AppIcon(R.drawable.ic_feedback, contentDescription = null, modifier = Modifier.size(20.dp))
    }
    if (reporting) ReportDialog(Report(appVersion()), onDismiss = { reporting = false }, opener = reportRow)
}

/** The AI features run on the user's ChatGPT plan, once signed in. */
@Composable
private fun ChatGptPage(state: UiState, actions: ScreenActions, onBack: () -> Unit) {
    val openWebPage = rememberWebOpener()
    Page(title = stringResource(R.string.settings_chatgpt_title), navigationIcon = { BackButton(onBack) }, scrollState = rememberScrollState()) {
        Group(modifier = Modifier.padding(top = 8.dp)) {
            ChatGptRow(state.chatGpt, actions)
            if (state.chatGpt.email != null) {
                ManageUsageRow(onClick = { openWebPage(ChatGpt.USAGE_URL) })
            }
            // Signed in, which of the account's models to ask.
            val model = state.chatGpt.model?.takeIf { slug -> state.chatGpt.email != null && state.chatGpt.models.any { it.slug == slug } }
            if (model != null) {
                ChoiceRow(
                    label = stringResource(R.string.chatgpt_model),
                    choices = state.chatGpt.models.map { it.slug to it.name },
                    selected = model,
                    onSelect = actions.onChatGptModelChange
                )
            }
        }
    }
}

/** The version, the privacy policy, the licences, and where the code is. */
@Composable
private fun AboutPage(scroll: ScrollState, onBack: () -> Unit, onOpen: (String?) -> Unit, backFrom: String?) {
    val openWebPage = rememberWebOpener()
    val opener = pageOpeners(listOf(LICENSES_PAGE), backFrom)
    val githubUrl = stringResource(R.string.github_repo_url)
    val privacyUrl = stringResource(R.string.privacy_policy_url)
    Page(title = stringResource(R.string.settings_about_title), navigationIcon = { BackButton(onBack) }, scrollState = scroll) {
        Group(modifier = Modifier.padding(top = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LabelAndValue(label = { LabelText(stringResource(R.string.settings_version), style = MaterialTheme.typography.bodyLarge) }, modifier = Modifier.weight(1f)) {
                    Text(text = appVersion(), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { openWebPage(privacyUrl) }
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LabelText(stringResource(R.string.privacy_policy), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                AppIcon(R.drawable.ic_open_in_new, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            PageRow(stringResource(R.string.settings_licenses), opener(LICENSES_PAGE), onOpen = { onOpen(LICENSES_PAGE) })
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { openWebPage(githubUrl) }
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MadeWithLove(Modifier.weight(1f))
                AppIcon(R.drawable.ic_open_in_new, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun LinkOwnerRow(app: LinkApp, opensThem: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = stringResource(if (opensThem) R.string.link_owner_opens_them else R.string.link_owner_lets_crosstune),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        AppIcon(R.drawable.ic_open_in_new, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

/** "Opens videos on yewtu.be": the site a web frontend opens on; tapping it edits the site in place. */
@Composable
private fun FrontendSiteRow(web: Destination.Alternative, onChange: (String) -> Boolean) {
    var editing by rememberSaveable { mutableStateOf(false) }
    if (!editing) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { editing = true }
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.frontend_site_on, web.instance.orEmpty().removePrefix("https://")),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            AppIcon(R.drawable.ic_edit, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        return
    }
    var address by rememberSaveable { mutableStateOf(web.instance.orEmpty()) }
    var invalid by rememberSaveable { mutableStateOf(false) }
    Form {
        LabeledTextField(
            value = address,
            onValueChange = { address = it; invalid = false },
            label = stringResource(R.string.frontend_address_title, web.frontend.label),
            supportingText = { if (invalid) Text(stringResource(R.string.frontend_address_invalid), modifier = Modifier.problem(0)) },
            isError = invalid,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth().field(0)
        )
        FormButtons(
            icon = R.drawable.ic_check,
            label = stringResource(R.string.save_button),
            onClick = { if (onChange(address)) editing = false else invalid = true },
            onCancel = { editing = false }
        )
    }
}

/** Where lyrics are translated, signed in with ChatGPT: by ChatGPT, or by Google Translate. */
@Composable
internal fun TranslationSourceRow(chatGpt: Boolean, onSelect: (Boolean) -> Unit) = ChoiceRow(
    label = stringResource(R.string.setting_translation_server),
    choices = listOf(true to CHATGPT, false to GOOGLE_TRANSLATE),
    selected = chatGpt,
    onSelect = onSelect,
    inset = 0.dp,
    mark = { chatGpt, inList ->
        AppIcon(if (chatGpt) R.drawable.ic_translator_chatgpt else R.drawable.ic_translator_google, contentDescription = null, modifier = Modifier.size(if (inList) 20.dp else 18.dp))
    }
)

/** A language's flag, or a globe for the app's or the phone's own. */
@Composable
private fun LanguageMark(tag: String?, modifier: Modifier = Modifier) {
    val flag = tag?.let(AppLanguage::flag)
    if (flag != null) Text(flag, style = MaterialTheme.typography.bodyLarge, modifier = modifier)
    else AppIcon(R.drawable.ic_language, contentDescription = null, modifier = modifier.size(18.dp))
}

/**
 * The ChatGPT account: OpenAI's own "Continue with ChatGPT" to sign in, the browser being waited
 * for, or who's signed in, by its logo, to sign out.
 */
@Composable
private fun ChatGptRow(chatGpt: ChatGptState, actions: ScreenActions) {
    Column(modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)) {
        val email = chatGpt.email
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
            // Signed out, the logo's on the button.
            if (email != null) AppIcon(R.drawable.ic_translator_chatgpt, contentDescription = null, modifier = Modifier.padding(end = 16.dp).size(24.dp))
            Text(
                email ?: stringResource(R.string.chatgpt_use_plan),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = if (email == null) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (email != null) TextButton(onClick = actions.onSignOutOfChatGpt) { Text(stringResource(R.string.chatgpt_sign_out)) }
        }
        if (email == null) ContinueWithChatGpt(chatGpt, actions, modifier = Modifier.align(Alignment.End).padding(end = 8.dp, top = 4.dp))
    }
}

/**
 * OpenAI's own "Continue with ChatGPT", or the browser being waited for, and what went wrong the
 * last time, for wherever a feature needs it.
 */
@Composable
internal fun ContinueWithChatGpt(chatGpt: ChatGptState, actions: ScreenActions, modifier: Modifier = Modifier) {
    Column(horizontalAlignment = Alignment.End, modifier = modifier) {
        chatGpt.problem?.let { problem ->
            Text(
                stringResource(if (problem == ChatGptSignInResult.DECLINED) R.string.chatgpt_declined else R.string.chatgpt_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (chatGpt.signingIn) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                TextButton(onClick = actions.onCancelChatGptSignIn) { Text(stringResource(R.string.cancel_button)) }
            }
        } else {
            // Black, as OpenAI asks of its sign-in button.
            Button(
                onClick = actions.onSignInWithChatGpt,
                colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White),
                // Edged, so it shows on a pure black ground too.
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.padding(top = 4.dp)
            ) {
                // OpenAI's logo starts its button, or goes over its words where a word wouldn't fit beside it.
                LeadAndWords(lead = { AppIcon(R.drawable.ic_translator_chatgpt, contentDescription = null, modifier = Modifier.size(20.dp)) }, gap = 10.dp) {
                    Text(stringResource(R.string.chatgpt_continue), autoSize = wholeWords(MaterialTheme.typography.labelLarge.fontSize))
                }
            }
        }
    }
}

/** Opens where the user sees, and limits, what Crosstune uses of their plan. */
@Composable
private fun ManageUsageRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(stringResource(R.string.chatgpt_manage_usage), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        AppIcon(R.drawable.ic_open_in_new, contentDescription = null, modifier = Modifier.size(18.dp))
    }
}

/** Said once, after the first sign-in: the AI features use the user's ChatGPT plan from now on. */
@Composable
private fun ChatGptWelcome(onDismiss: () -> Unit) {
    ScreenAlert(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chatgpt_welcome_title)) },
        text = { Text(stringResource(R.string.chatgpt_welcome_message)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.got_it_button)) } }
    )
}

/** The translation service used when no server is set; a name, so never translated. */
private const val GOOGLE_TRANSLATE = "Google Translate"
private const val CHATGPT = "ChatGPT"

/** Marks where the heart icon goes in [R.string.made_with_love]. */
internal const val HEART = "\uFFFC"

/** The page listing the visuals. */
private const val VISUALS_PAGE = "visuals"

/** How many of the visuals are on, opening the list of them. */
@Composable
private fun VisualsListRow(settings: VisualsSettings, modifier: Modifier, onOpen: () -> Unit) {
    val names = presetNames()
    LabelAndValue(
        label = { LabelText(stringResource(R.string.settings_visuals_title), style = MaterialTheme.typography.bodyLarge) },
        modifier = modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        SummaryValue(stringResource(R.string.visuals_list_summary, names.count(settings::shows), names.size), mark = null)
    }
}

/** The visuals that come with the app, by name. */
@Composable
private fun presetNames(): List<String> {
    val assets = LocalContext.current.assets
    return remember(assets) { milkdropPresets(assets) }
}

/** How long each visual shows, short, as the phone's language writes it: "15 sec", "1 min", or never. */
@Composable
private fun changeEveryText(ms: Long): String {
    if (ms == VisualsSettings.NEVER) return stringResource(R.string.visuals_change_never)
    val format = android.icu.text.MeasureFormat.getInstance(LocalConfiguration.current.locales[0], android.icu.text.MeasureFormat.FormatWidth.SHORT)
    return if (ms < 60_000) format.format(Measure(ms / 1000, MeasureUnit.SECOND)) else format.format(Measure(ms / 60_000, MeasureUnit.MINUTE))
}

/**
 * How long each visual shows, on a slider from swapping every few seconds to staying on one, with
 * what it's set to beside it. Also in the visuals' own menu.
 */
@Composable
internal fun VisualsChangeRow(changeMs: Long, onChange: (Long) -> Unit, modifier: Modifier = Modifier, inset: Dp = 20.dp, @DrawableRes icon: Int? = null) =
    StepsRow(stringResource(R.string.setting_visuals_change), changeEveryText(changeMs), VisualsSettings.CHANGE_EVERY, changeMs, onChange, modifier, inset, icon)

/**
 * How far ahead of the voice a line lights, on a slider from on the voice to a second and a half
 * before, with what it's set to beside it.
 */
@Composable
internal fun LinesEarlyRow(earlyMs: Long, onChange: (Long) -> Unit, modifier: Modifier) {
    val format = android.icu.text.MeasureFormat.getInstance(LocalConfiguration.current.locales[0], android.icu.text.MeasureFormat.FormatWidth.SHORT)
    StepsRow(stringResource(R.string.setting_lines_early), format.format(Measure(earlyMs / 1000.0, MeasureUnit.SECOND)), LINES_EARLY_STEPS, earlyMs, onChange, modifier, inset = 0.dp)
}

/** A setting picked from [steps] on a slider, labeled, with what it's set to, [shown], beside it. */
@Composable
private fun StepsRow(
    label: String,
    shown: String,
    steps: List<Long>,
    value: Long,
    onChange: (Long) -> Unit,
    modifier: Modifier = Modifier,
    inset: Dp = 20.dp,
    @DrawableRes icon: Int? = null
) {
    Column(modifier = modifier.fillMaxWidth().padding(start = inset, end = inset, top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) AppIcon(icon, contentDescription = null, modifier = Modifier.padding(end = 12.dp).size(22.dp))
            LabelAndValue(label = { LabelText(label, style = MaterialTheme.typography.bodyLarge) }, modifier = Modifier.weight(1f)) {
                Text(shown, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        AppSlider(
            value = steps.indexOf(value).coerceAtLeast(0).toFloat(),
            onValueChange = { at -> steps[at.roundToInt().coerceIn(steps.indices)].takeIf { it != value }?.let(onChange) },
            valueRange = 0f..steps.lastIndex.toFloat(),
            steps = steps.size - 2,
            modifier = Modifier.heightIn(min = 48.dp).slidesSideways().semantics {
                contentDescription = label
                stateDescription = shown
            }
        )
    }
}

/** A row that opens a page of its own, with what that page is set to as [value], when it's worth a glance. */
@Composable
private fun PageRow(label: String, modifier: Modifier, value: String? = null, onOpen: () -> Unit) {
    Row(
        modifier = modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The name takes the room it needs; with a value, that takes the rest, at the row's end.
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = if (value == null) Modifier.weight(1f) else Modifier)
        if (value != null) {
            // An account's address can be long: it gives way, never the row's name.
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)
            )
        }
        AppIcon(R.drawable.ic_chevron_right, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

/** The page listing the sources of links. */
private const val SOURCES_PAGE = "sources"

/** How many sources' links Crosstune opens, opening the list of them; marked when one's links can't reach it yet. */
@Composable
@VisibleForTesting
internal fun SourcesRow(sources: List<SourceSettings>, modifier: Modifier, onOpen: () -> Unit) {
    val trouble = sources.firstNotNullOfOrNull { it.trouble() }
    LabelAndValue(
        label = { LabelText(stringResource(R.string.settings_links_title), style = MaterialTheme.typography.bodyLarge) },
        modifier = modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        SummaryValue(
            // Web frontends' sites have no switch, so they're not counted as off.
            sources.filter { it.onToggle != null }.let { switches -> stringResource(R.string.visuals_list_summary, switches.count { it.on }, switches.size) },
            mark = trouble?.let { problem ->
                { AppIcon(R.drawable.ic_error, contentDescription = problem, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp)) }
            }
        )
    }
}

/**
 * A row value without a chevron, such as a count or the name of the picked color. It fits its words as [MenuRow] does.
 */
@Composable
private fun SummaryValue(shown: String, mark: (@Composable () -> Unit)?) {
    val usual = MaterialTheme.typography.bodyMedium
    val widthOf = rememberTextWidth()
    val oneLine = remember(widthOf, shown, usual) { widthOf(shown, usual) }
    MarkedValue(oneLine = oneLine, mark = mark?.let { mark -> { ValueMark(mark) } }, chevron = { Spacer(Modifier) }) { room ->
        FittedValueText(shown, usual, room)
    }
}

/**
 * Every source of links with its switch; tapping one's name opens the rest of its options. What still
 * keeps links from Crosstune is on top, as on the list, so turning one on shows what Android needs next.
 */
@Composable
private fun SourcesPage(state: UiState, actions: ScreenActions, sources: List<SourceSettings>, scroll: ScrollState, onOpen: (String) -> Unit, onBack: () -> Unit) {
    Page(
        title = stringResource(if (state.phone == Phone.TV) R.string.settings_custom_title else R.string.settings_links_title),
        navigationIcon = { BackButton(onBack) },
        scrollState = scroll
    ) {
        // A TV has nowhere to allow links in, so no source's links can open here.
        if (state.phone != Phone.TV) {
            Group(modifier = Modifier.padding(top = 4.dp)) {
                sources.forEach { item -> SourceSummaryRow(item, state.installed, onOpen = { onOpen(item.key) }) }
            }
            SectionHeader(stringResource(R.string.settings_custom_title))
        }
        CustomDestinations(state.destinations, state.installed, actions, tv = state.phone == Phone.TV)
    }
}

/** The page of the works by others that Crosstune ships or downloads, with their licences. */
internal const val LICENSES_PAGE = "licenses"

/**
 * Each work by others in the app, or downloaded by it: who it's by, its licence and what was changed,
 * always shown; its licence's full text and where it is, under it once it's opened. Only what's on
 * screen is drawn, as some licences are long. The remote starts on the first work when the page opens,
 * and steps through a licence a piece at a time, each short enough to fit the screen at the largest
 * font, so none is skipped. Back closes the open licence the remote is in, or the last one opened,
 * and returns to that work's row; with none open, Back leaves the page. Turned or otherwise made
 * again, the page keeps what's open, where it was scrolled to, and what the remote was on. A text is
 * read and split once, never on the main thread: the longest is about half a million characters.
 */
@Composable
private fun LicensesPage(cache: LicenseCache?, onBack: () -> Unit) {
    val openWebPage = rememberWebOpener()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf(listOf<String>()) }
    var focusedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var entered by rememberSaveable { mutableStateOf(false) }
    // A new one once a licence has been split, so the page draws the pieces it kept. The split itself
    // stays off this pass: the longest text is hundreds of thousands of characters.
    var splitDone by remember { mutableStateOf(Any()) }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    // Keep the same layout while the page slides out without its cache.
    val lastCache = remember { arrayOf(cache) }
    val layoutCache = cache ?: lastCache[0]
    val lastUnits = remember { arrayOf(emptyMap<String, List<LicenseUnit>>()) }
    val units = remember(cache, open, splitDone) {
        if (cache == null) lastUnits[0] else open.mapNotNull { name -> cache.pieces(name)?.let { name to it } }.toMap()
    }
    SideEffect {
        lastCache[0] = layoutCache
        lastUnits[0] = units
    }
    // A new cache may lack the open pieces after a restart or a quick return during the exit.
    var restoring by remember(layoutCache) { mutableStateOf(units.size != open.size) }
    val words = licenseWords(cache)
    val shown = words.takeUnless { restoring }
    // Measuring fewer rows with the reading list's state would reset its scroll position.
    val pageListState = if (shown == null) rememberLazyListState() else listState
    val look = LicenseLook(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), MaterialTheme.shapes.large)
    // One path for a press and for a remote. The page's own Back still leaves once nothing is open, and
    // while the words are read: nothing is shown to close yet, and the main thread doesn't wait for the notices.
    BackHandler(enabled = cache != null && open.isNotEmpty() && words != null) {
        val closing = licenceToClose(focusedKey, open)
        val next = open - closing
        open = next
        focusedKey = "work:$closing"
        scope.launch { returnToLicenceRow(closing, next, units, listState, requesters) }
    }
    val type = MaterialTheme.typography
    LazyPage(
        title = stringResource(R.string.settings_licenses),
        // Leave room for a name and two lines of credits, including the row's padding.
        keeps = with(LocalDensity.current) { 28.dp.roundToPx() + type.bodyLarge.lineHeight.roundToPx() + 2 * type.bodySmall.lineHeight.roundToPx() },
        navigationIcon = { BackButton(onBack) },
        listState = pageListState
    ) {
        if (shown != null) {
            licenseItems(open, units, shown, look, openWebPage, focusing = { key ->
                Modifier.licenseRowFocus(requesters, key, listState, onFocus = { focusedKey = key }) { by ->
                    scope.launch { listState.scrollBy(by.toFloat()) }
                }
            }) { name -> open = if (name in open) open - name else open + name }
        }
    }
    val opened = open
    LaunchedEffect(cache, opened) {
        if (cache == null) return@LaunchedEffect
        // Already split ones are kept. Only a work that is not split yet is split, and not while drawing.
        if (opened.any { cache.pieces(it) == null }) {
            withContext(MainActivity.systemDispatcher) { Notices.all.filter { it.name in opened }.forEach(cache::make) }
        }
        // Another page may have filled the cache since this page first read it.
        splitDone = Any()
        restoring = false
    }
    LaunchedEffect(Unit) {
        // Wait for the rows to be placed, as the list draws only those on screen.
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.key } }.first { it.isNotEmpty() }
        withFrameNanos { }
        // A fresh visit starts on the first work; made again, the page goes back to what the remote was on.
        val key = if (entered) focusedKey else "work:${Notices.all.first().name}"
        entered = true
        key?.let { requesters[it] }?.takeIf { listState.layoutInfo.visibleItemsInfo.any { item -> item.key == key } }?.requestFocus()
    }
}

/** Keeps the remote's focus key on a row and steps through tall rows on a short TV. */
private fun Modifier.licenseRowFocus(
    requesters: MutableMap<String, FocusRequester>,
    key: String,
    listState: LazyListState,
    onFocus: () -> Unit,
    onStep: (Int) -> Unit
): Modifier = focusRequester(requesters.getOrPut(key) { FocusRequester() })
    .onFocusChanged { if (it.isFocused) onFocus() }
    .onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val by = listState.licenseStep(key, event.key)
        if (by == 0) return@onPreviewKeyEvent false
        onStep(by)
        true
    }

/** On a very short TV even a single note can take several screens. Read it half a screen at a time before leaving the row. */
internal fun LazyListState.licenseStep(key: String, direction: Key): Int {
    val view = layoutInfo
    val item = view.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0
    val step = view.viewportSize.height / 2
    return when (direction) {
        Key.DirectionDown -> (item.offset + item.size - view.viewportEndOffset).coerceIn(0, step)
        Key.DirectionUp -> (item.offset - view.viewportStartOffset).coerceIn(-step, 0)
        else -> 0
    }
}

/** Reads the notices in the app's language. A page that turns can use the words it already has. */
@Composable
private fun licenseWords(cache: LicenseCache?): Map<String, NoticeWords>? {
    val tag = stringResource(R.string.language_tag)
    val words by produceState(cache?.wordsRead(tag), cache, tag) {
        if (cache != null) value = cache.wordsRead(tag) ?: withContext(MainActivity.systemDispatcher) { cache.words(tag) }
    }
    return words
}

/** Scrolls to [name]'s row, once the licence under it has gone, and puts the remote there; [units] are the open licences' pieces. */
private suspend fun returnToLicenceRow(
    name: String,
    open: List<String>,
    units: Map<String, List<LicenseUnit>>,
    listState: LazyListState,
    requesters: Map<String, FocusRequester>
) {
    // The list still has the pieces until the next frame. The row's place is the one after they go.
    withFrameNanos { }
    // LazyPage reserves the first item for the bar, pinned or scrolling.
    listState.scrollToItem(1 + licenseWorkIndex(name, open, units))
    val key = "work:$name"
    snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == key } }.first { it }
    withFrameNanos { }
    requesters[key]?.requestFocus()
}

/** How the licences' group looks: its color, its hairlines' and its rounded corners. */
private class LicenseLook(private val color: Color, val hairline: Color, val corner: CornerBasedShape) {
    private val square = CornerSize(0)

    /** The group's rounded box, drawn a row at a time, as only the rows on screen are drawn. */
    fun box(first: Boolean, last: Boolean) = Modifier.background(
        color,
        corner.copy(
            topStart = if (first) corner.topStart else square,
            topEnd = if (first) corner.topEnd else square,
            bottomEnd = if (last) corner.bottomEnd else square,
            bottomStart = if (last) corner.bottomStart else square
        )
    )
}

/** Each work's row, and under an open one where it is and its licence's pieces, each keyed, so the list keeps its place. */
private fun LazyListScope.licenseItems(
    open: List<String>,
    units: Map<String, List<LicenseUnit>>,
    words: Map<String, NoticeWords>,
    look: LicenseLook,
    openWebPage: (String) -> Unit,
    focusing: (String) -> Modifier,
    onToggle: (String) -> Unit
) {
    Notices.all.forEachIndexed { index, notice ->
        val isOpen = notice.name in open
        val last = index == Notices.all.lastIndex
        item(key = "work:${notice.name}") {
            Column(look.box(first = index == 0, last = last && !isOpen)) {
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = look.hairline)
                NoticeRow(words.getValue(notice.name), isOpen, focusing("work:${notice.name}")) { onToggle(notice.name) }
            }
        }
        if (isOpen && notice.url != null) {
            item(key = "url:${notice.name}") { NoticeLink(notice.url, look.box(first = false, last = false).then(focusing("url:${notice.name}")), openWebPage) }
        }
        val pieces = units[notice.name].orEmpty()
        pieces.forEachIndexed { at, unit ->
            item(key = "text:${notice.name}:$at") {
                val end = at == pieces.lastIndex
                LicensePiece(unit, end, look.box(first = false, last = last && end).then(focusing("text:${notice.name}:$at")))
            }
        }
    }
}

/** One work: who it's by, its licence and what was changed; tapped, its licence opens under it, and tapped again it closes. */
@Composable
private fun NoticeRow(notice: NoticeWords, open: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(modifier)
            .clickable(onClickLabel = stringResource(if (open) R.string.license_hide else R.string.license_show), onClick = onToggle)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(notice.name, style = MaterialTheme.typography.bodyLarge)
            Text(
                "${notice.by} · ${notice.license}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (notice.note != null) {
                Text(
                    notice.note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        AppIcon(R.drawable.ic_expand_more, contentDescription = null, modifier = Modifier.padding(start = 12.dp).size(20.dp).flipWhen(open))
    }
}

/** Where a work is, opened in the browser only on a tap. */
@Composable
private fun NoticeLink(url: String, modifier: Modifier, openWebPage: (String) -> Unit) {
    Row(
        modifier = modifier.fillMaxWidth().clickable { openWebPage(url) }.padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            url.removePrefix("https://"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f)
        )
        AppIcon(R.drawable.ic_open_in_new, contentDescription = null, modifier = Modifier.padding(start = 12.dp).size(18.dp))
    }
}

/** A piece of a licence; the remote stops on each, marked, so the text scrolls on under it. */
@Composable
private fun LicensePiece(unit: LicenseUnit, endsTheText: Boolean, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    Text(
        unit.text,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .background(if (focused) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)
            .focusable()
            .padding(start = 20.dp, end = 20.dp, top = if (unit.starts) 4.dp else 0.dp, bottom = if (endsTheText) 16.dp else if (unit.ends) 4.dp else 0.dp)
    )
}

/** A piece of a licence's paragraph, and whether it [starts] or [ends] the paragraph, which is spaced from the next. */
internal data class LicenseUnit(val text: String, val starts: Boolean, val ends: Boolean)

/** The open licence Back closes: the one the remote is in, or the last one opened when it is in none. */
internal fun licenceToClose(focusedKey: String?, open: List<String>): String {
    val holding = focusedKey?.let(::licenseFocusWork)?.takeIf { it in open }
    return holding ?: open.last()
}

/** The work a list key belongs to: "work:Name", "url:Name" or "text:Name:3". */
internal fun licenseFocusWork(key: String): String =
    if (key.startsWith("text:")) key.removePrefix("text:").substringBeforeLast(':') else key.substringAfter(':')

/** Where [name]'s row sits in the list, once each open licence's link and pieces are counted. */
internal fun licenseWorkIndex(name: String, open: Collection<String>, units: Map<String, List<LicenseUnit>>): Int {
    var at = 0
    for (notice in Notices.all) {
        if (notice.name == name) break
        at++
        if (notice.name !in open) continue
        if (notice.url != null) at++
        at += units[notice.name].orEmpty().size
    }
    return at
}

/** About how many characters a line of a licence holds on a phone; a shorter line, like a list's, takes a whole one. */
internal const val LICENSE_ROW = 64

/** The most lines a piece of a licence takes: at the largest font, on a TV, it still fits the screen. */
internal const val LICENSE_ROWS = 5

/** How many of a phone's lines [text] takes. */
internal fun licenseRows(text: String): Int = text.lines().sumOf { maxOf(1, (it.length + LICENSE_ROW - 1) / LICENSE_ROW) }

/** [text]'s paragraphs, each in pieces of at most [LICENSE_ROWS] lines: a list's items together while they fit, a long line cut. */
internal fun licenseUnits(text: String): List<LicenseUnit> = licenseParagraphs(text).flatMap { paragraph ->
    val pieces = mutableListOf<String>()
    paragraph.lines().flatMap(::cutLicenseLine).forEach { line ->
        val joined = pieces.lastOrNull()?.let { "$it\n$line" }
        if (joined != null && licenseRows(joined) <= LICENSE_ROWS) pieces[pieces.lastIndex] = joined else pieces += line
    }
    pieces.mapIndexed { index, piece -> LicenseUnit(piece, starts = index == 0, ends = index == pieces.lastIndex) }
}

/** Sentence-ending punctuation followed by a space; abbreviations are filtered in [isLicenseSentenceEnd]. */
private val LICENSE_END = phoneRegex("[.;:!?] ")

/** [line] in pieces of at most [LICENSE_ROWS] lines, cut at a sentence's end where one is near, else between words. */
private fun cutLicenseLine(line: String): List<String> {
    val most = LICENSE_ROW * LICENSE_ROWS
    val pieces = mutableListOf<String>()
    var rest = line
    while (rest.length > most) {
        val window = rest.substring(0, most + 1)
        val sentence = LICENSE_END.matchesIn(window)
            .lastOrNull { isLicenseSentenceEnd(rest, it.range.first) }
            ?.let { it.range.first + 1 }
            ?.takeIf { it >= most / 3 }
        val cut = sentence ?: window.lastIndexOf(' ').takeIf { it > 0 } ?: most
        pieces += rest.substring(0, cut).trimEnd()
        rest = rest.substring(cut).trimStart()
    }
    return pieces + rest
}

/**
 * Whether a `[.;:!?] ` match at [at] in [text] ends a sentence. A dotted abbreviation can introduce
 * a name ("e.g. German"); "Inc." and "etc." end a sentence only before an uppercase letter.
 */
internal fun isLicenseSentenceEnd(text: String, at: Int): Boolean {
    if (text[at] != '.') return true
    if (isDottedAbbreviation(text, at)) return false
    return !isWordAbbreviation(text, at) || startsNewSentence(text, at + 2)
}

/** Whether [text] has `[A-Za-z].[A-Za-z]` right before the period at [at], as in "e.g." or "M.I.T.". */
private fun isDottedAbbreviation(text: String, at: Int): Boolean {
    if (at < 3 || text[at - 2] != '.') return false
    return text[at - 1].isAsciiLetter() && text[at - 3].isAsciiLetter()
}

/** Whether [text] has "etc" or "Inc" (not part of a longer letter word) right before the period at [at]. */
private fun isWordAbbreviation(text: String, at: Int): Boolean {
    if (at > 3 && text[at - 4].isAsciiLetter()) return false
    return text.regionMatches(at - 3, "etc", 0, 3) || text.regionMatches(at - 3, "Inc", 0, 3)
}

/** Whether [text] from [from] has optional spaces followed by an ASCII uppercase letter. */
private fun startsNewSentence(text: String, from: Int): Boolean {
    var next = from
    while (next < text.length && text[next] == ' ') next++
    return next < text.length && text[next] in 'A'..'Z'
}

private fun Char.isAsciiLetter(): Boolean = this in 'A'..'Z' || this in 'a'..'z'

/**
 * [text]'s paragraphs, apart where a line is blank, each paragraph's lines joined, as licences break
 * them for a page as wide as a terminal; a line starting a list item stays a line of its own.
 */
internal fun licenseParagraphs(text: String): List<String> =
    text.split(phoneRegex("\n\\s*\n")).map { paragraph ->
        paragraph.lines().map(String::trim).filter(String::isNotEmpty).fold("") { joined, line ->
            when {
                joined.isEmpty() -> line
                LIST_ITEM.containsMatchIn(line) -> "$joined\n$line"
                else -> "$joined $line"
            }
        }
    }.filter(String::isNotEmpty)

/** A line that starts an item of a list: "* Name", "- Name", "1. Definitions", "(a) You must". */
private val LIST_ITEM = phoneRegex("^([*•-]|\\(?([0-9]{1,3}|[a-z])[.)])\\s")

/** The page of what's kept offline: how much room it may take, and whether its app keeps it too. */
private const val OFFLINE_PAGE = "offline"

/** How much room what's kept offline takes now, as "12 MB used". */
@Composable
private fun offlineUsed(bytes: Long): String =
    stringResource(R.string.setting_offline_space_used, android.text.format.Formatter.formatShortFileSize(LocalContext.current, bytes))

@Composable
private fun OfflinePage(state: UiState, actions: ScreenActions, onBack: () -> Unit) {
    Page(title = stringResource(R.string.offline), navigationIcon = { BackButton(onBack) }, scrollState = rememberScrollState()) {
        Group(modifier = Modifier.padding(top = 8.dp)) {
            OfflineSpaceRow(state, actions.onOfflineSpaceChange)
            SettingSwitch(
                label = stringResource(R.string.setting_offline_likes),
                description = stringResource(R.string.setting_offline_likes_description),
                checked = state.offlineLikes,
                onCheckedChange = actions.onOfflineLikesChange
            )
        }
    }
}

/** How much room songs kept offline may take, on a slider, and how much they take now. */
@Composable
private fun OfflineSpaceRow(state: UiState, onChange: (Int) -> Unit) = Column {
    val context = LocalContext.current
    fun size(bytes: Long) = android.text.format.Formatter.formatShortFileSize(context, bytes)
    StepsRow(
        stringResource(R.string.setting_offline_space),
        size(state.offlineSpaceMb * MainViewModel.BYTES_PER_MB),
        OFFLINE_SPACE_STEPS,
        state.offlineSpaceMb.toLong(),
        { onChange(it.toInt()) }
    )
    // Nothing kept, there's nothing to say.
    if (state.offlineUsedBytes > 0) {
        Text(
            offlineUsed(state.offlineUsedBytes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp)
        )
    }
}

/** From a few dozen songs' worth to a couple of thousand, in megabytes. */
private val OFFLINE_SPACE_STEPS = listOf(50L, 100L, 200L, 500L, 1000L, 2000L)

/** Apps and sites added by hand, each opened by a search link, with a way to add another. */
@Composable
private fun CustomDestinations(destinations: List<Destination>, installed: Set<MusicService>, actions: ScreenActions, tv: Boolean) {
    var addingCustom by rememberSaveable { mutableStateOf(false) }
    // On a TV the remote goes with the form, into its first field as it opens and back to the button as it
    // closes, rather than up to Back, where it fell as the button or the form it was on went.
    var opened by remember { mutableStateOf(false) }
    Group {
        val customs = destinations.filterIsInstance<Destination.Custom>()
        val focus = LocalFocusManager.current
        // Keyed, so the remote stays on the row it was moved to as the one above it goes.
        customs.forEach { custom ->
            key(custom.id) {
                var removeFocused by remember { mutableStateOf(false) }
                Row(
                    modifier = Modifier.padding(start = 20.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Like every other app and site, it's shown with its icon: its first letter.
                    DestinationIcon(custom, installed)
                    Column(modifier = Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(custom.name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            custom.template,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = {
                            // The remote goes to the row that takes this one's place, or to the one before it when
                            // this was the last, or down to adding one when none is left, rather than up to Back.
                            val lastOfSeveral = custom == customs.last() && customs.size > 1
                            if (removeFocused) focus.moveFocus(if (lastOfSeveral) FocusDirection.Up else FocusDirection.Down)
                            actions.onRemoveCustom(custom)
                        },
                        modifier = Modifier.onFocusChanged { removeFocused = it.isFocused }
                    ) {
                        AppIcon(R.drawable.ic_delete, contentDescription = stringResource(R.string.remove_button))
                    }
                }
            }
        }
        AnimatedContent(targetState = addingCustom, transitionSpec = { swap() }, label = "add") { adding ->
            val remote = remember { FocusRequester() }
            // Keyed on where it's going, as the form opened again while it fades out is the same one, kept.
            if (tv && opened) LaunchedEffect(addingCustom) { if (adding == addingCustom) remote.requestFocus() }
            if (adding) {
                AddCustomDestinationForm(
                    onAdd = { name, template ->
                        actions.onAddCustom(name, template).also { added -> if (added) addingCustom = false }
                    },
                    onCancel = { addingCustom = false },
                    first = remote,
                    tv = tv
                )
            } else {
                TextButton(
                    onClick = { addingCustom = true; opened = true },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp).focusRequester(remote)
                ) {
                    AppIcon(R.drawable.ic_add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.add_custom_destination_button), modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

/**
 * Whether heavy visuals are skipped, then every visual by kind, each with a still and switched on or off;
 * those too heavy for this phone say so, and can be switched on anyway. The last one on stays on. Tapped,
 * they play one at a time, to swipe through.
 */
@Composable
private fun VisualsPage(settings: VisualsSettings, actions: ScreenActions, onBack: () -> Unit) {
    val assets = LocalContext.current.assets
    val kinds = remember(assets) { milkdropKinds(assets) }
    val names = kinds.flatMap { it.second }
    val on = names.count(settings::shows)
    var seeing by rememberSaveable { mutableStateOf<Int?>(null) }
    // Kept out here, so the list is where it was on coming back from one.
    val scroll = rememberScrollState()
    val canTurnOff = { name: String -> !(settings.shows(name) && on == 1) }
    SwipedBackPages(seeing, back = null, label = "visual", forward = { _, to -> to != null }, onBack = { seeing = null }) { playing ->
        if (playing != null) VisualsPager(kinds, playing, settings, canTurnOff, actions, onBack = { seeing = null }) else VisualsList(settings, actions, kinds, scroll, canTurnOff, onBack, onSee = { seeing = it })
    }
}

/** Each visual by kind, with whether heavy ones are skipped over them. */
@Composable
private fun VisualsList(
    settings: VisualsSettings,
    actions: ScreenActions,
    kinds: List<Pair<String, List<String>>>,
    scroll: ScrollState,
    canTurnOff: (String) -> Boolean,
    onBack: () -> Unit,
    onSee: (Int) -> Unit
) {
    val names = kinds.flatMap { it.second }
    Page(
        title = stringResource(R.string.settings_visuals_title),
        navigationIcon = { BackButton(onBack) },
        scrollState = scroll
    ) {
        Group(modifier = Modifier.padding(top = 8.dp)) {
            SettingSwitch(
                label = stringResource(R.string.setting_skip_heavy_visuals),
                description = stringResource(R.string.setting_skip_heavy_visuals_description),
                checked = settings.skipHeavy,
                onCheckedChange = actions.onSkipHeavyVisualsChange
            )
            VisualsChangeRow(settings.changeMs, actions.onVisualsChangeEveryChange)
        }
        kinds.forEach { (kind, inKind) ->
            SectionHeader(
                stringResource(kindName(kind)),
                description = stringResource(R.string.visuals_list_summary, inKind.count(settings::shows), inKind.size)
            )
            Group {
                inKind.forEach { name ->
                    VisualRow(name, settings, canTurnOff(name), actions, onSee = { onSee(names.indexOf(name)) })
                }
            }
        }
    }
}

/** A visual's still, name and switch; tapped anywhere but the switch, it plays. */
@Composable
internal fun VisualRow(name: String, settings: VisualsSettings, canTurnOff: Boolean, actions: ScreenActions, onSee: () -> Unit) {
    val assets = LocalContext.current.assets
    val shows = settings.shows(name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.visual_see), onClick = onSee)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        CoverArt(name, load = { withContext(Dispatchers.IO) { milkdropThumb(assets, it) } }, size = 56.dp)
        // At a big font, the switch goes under the name rather than squeezing it.
        LabelAndValue(
            label = {
                Column {
                    // Similar preset names can differ only at their ends.
                    LabelText(name, style = MaterialTheme.typography.bodyLarge)
                    if (name in settings.heavy) HeavyNote()
                }
            },
            modifier = Modifier.weight(1f),
            gap = 16.dp
        ) {
            Switch(
                checked = shows,
                onCheckedChange = { actions.onVisualOnChange(name, it) },
                enabled = canTurnOff,
                modifier = Modifier.semantics { contentDescription = name }
            )
        }
    }
}

@Composable
private fun HeavyNote() = Text(
    text = stringResource(R.string.visual_heavy),
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(top = 2.dp)
)

/**
 * The visuals one at a time, from [start], to swipe through and pick fast: the one in view plays as it
 * would behind the words, with how many frames a second this phone draws it at, and its switch stays
 * in the same spot under it. Those beside it show their still till swiped to, so swiping stays smooth.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VisualsPager(
    kinds: List<Pair<String, List<String>>>,
    start: Int,
    settings: VisualsSettings,
    canTurnOff: (String) -> Boolean,
    actions: ScreenActions,
    onBack: () -> Unit
) {
    val names = remember(kinds) { kinds.flatMap { it.second } }
    val pager = rememberPagerState(initialPage = start) { names.size }
    val name = names[pager.currentPage]
    val kind = kinds.first { name in it.second }.first
    // Drawn even when off or too heavy, and kept on it, so it can be judged before it's picked.
    val alone = VisualsSettings(skipHeavy = false, changeMs = VisualsSettings.NEVER)
    var fps by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(pager.settledPage) { fps = null }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(kindName(kind)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    Text(
                        stringResource(R.string.visuals_position, pager.currentPage + 1, names.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 16.dp)
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
            )
        },
        bottomBar = {
            Group(modifier = Modifier.navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)) {
                SettingSwitch(
                    label = stringResource(R.string.visual_show),
                    description = if (name in settings.heavy) stringResource(R.string.visual_heavy) else null,
                    checked = settings.shows(name),
                    onCheckedChange = { actions.onVisualOnChange(name, it) },
                    enabled = canTurnOff(name)
                )
            }
        }
    ) { padding ->
        HorizontalPager(
            state = pager,
            contentPadding = PaddingValues(horizontal = 16.dp),
            pageSpacing = 8.dp,
            modifier = Modifier.padding(padding).fillMaxSize()
        ) { page ->
            Box(Modifier.fillMaxSize().clip(MaterialTheme.shapes.large).background(Color.Black)) {
                VisualStill(names[page], Modifier.fillMaxSize())
                if (page == pager.settledPage) {
                    LocalVisuals.current(VisualsPlay(settings = alone, only = names[page], onFps = { fps = it }), Modifier.fillMaxSize())
                    fps?.let { FpsBadge(it, Modifier.align(Alignment.TopEnd).padding(12.dp)) }
                }
            }
        }
    }
}

/** What a kind of visual is called, by its key in assets/milkdrop-kinds.txt. */
private fun kindName(kind: String) = when (kind) {
    "dancers" -> R.string.visual_kind_dancers
    "drawing" -> R.string.visual_kind_drawing
    "fractals" -> R.string.visual_kind_fractals
    "geometric" -> R.string.visual_kind_geometric
    "hypnotic" -> R.string.visual_kind_hypnotic
    "particles" -> R.string.visual_kind_particles
    "liquid" -> R.string.visual_kind_liquid
    "sparkle" -> R.string.visual_kind_sparkle
    "supernova" -> R.string.visual_kind_supernova
    "waveforms" -> R.string.visual_kind_waveforms
    else -> R.string.visual_kind_classics
}

/** A visual's still, filling [modifier], once loaded. */
@Composable
private fun VisualStill(name: String, modifier: Modifier) {
    val assets = LocalContext.current.assets
    val still by produceState<ImageBitmap?>(null, name) { value = withContext(Dispatchers.IO) { milkdropThumb(assets, name) } }
    still?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier.testTag(ARTWORK_TAG)) }
}

/** How many frames a second, red when too few to keep it, as with those skipped as too heavy. */
@Composable
private fun FpsBadge(fps: Int, modifier: Modifier) {
    val slow = fps < MilkdropRenderer.SLOW_FPS
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (slow) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
    ) {
        Text(
            stringResource(R.string.visual_fps, fps),
            style = MaterialTheme.typography.labelLarge,
            color = if (slow) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

/** What happens when the app a song goes to doesn't have it: ask, open it where it's from, or search anyway. */
@Composable
private fun NotFoundRow(action: NotFoundAction, onSelect: (NotFoundAction) -> Unit) = ChoiceRow(
    stringResource(R.string.setting_not_found),
    listOf(
        NotFoundAction.ASK to stringResource(R.string.not_found_ask),
        NotFoundAction.ORIGINAL to stringResource(R.string.not_found_original),
        NotFoundAction.SEARCH to stringResource(R.string.not_found_search)
    ),
    action,
    onSelect
)

/** Picks light, dark or pure black, which is dark with nothing lit behind the words, or the phone's with "System default". */
@Composable
private fun ThemeRow(theme: ThemeMode, pureBlack: Boolean, actions: ScreenActions) {
    // Black is a kind of dark: set before with another look, it's that look that shows as picked.
    val shown = theme to (pureBlack && theme == ThemeMode.DARK)
    ChoiceRow(
        stringResource(R.string.setting_theme),
        listOf(
            (ThemeMode.SYSTEM to false) to stringResource(R.string.language_system_default),
            (ThemeMode.LIGHT to false) to stringResource(R.string.theme_light),
            (ThemeMode.DARK to false) to stringResource(R.string.theme_dark),
            (ThemeMode.DARK to true) to stringResource(R.string.setting_pure_black)
        ),
        shown,
        { picked ->
            // The one showing picked again changes nothing, so the phone's look keeps a black set before.
            if (picked != shown) {
                val (look, black) = picked
                if (black != pureBlack) actions.onPureBlackChange(black)
                if (look != theme) actions.onThemeChange(look)
            }
        }
    )
}

/**
 * A setting picked from a short list, with the one picked shown beside its name as [shown]. [mark], when there's
 * one, draws a choice's icon before its name: in the list, and beside the setting for the one picked.
 */
// Each caller makes its list of choices anew, so Compose would never find this row's inputs the same and skip it.
@NonSkippableComposable
@Composable
private fun <T> ChoiceRow(
    label: String,
    choices: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    shown: String = choices.first { it.first == selected }.second,
    inset: Dp = 20.dp,
    mark: (@Composable (choice: T, inList: Boolean) -> Unit)? = null
) = MenuRow(label, shown, inset = inset, shownMark = mark?.let { { it(selected, false) } }) { close ->
    choices.forEach { (choice, name) ->
        PickedChoice(name, choice == selected, onClick = { close(); onSelect(choice) }, icon = mark?.let { { it(choice, true) } })
    }
}

/**
 * "Music app   Spotify ▾": the app songs open and play in. Its menu lists the apps on the phone first, then More for
 * the rest, as the one under a song does.
 */
@Composable
private fun DefaultDestinationRow(state: UiState, onSelect: (Destination) -> Unit) = MenuRow(
    label = stringResource(R.string.settings_default_label),
    shown = state.defaultDestination.label(),
    modifier = Modifier.testTag(DEFAULT_MENU_TAG),
    shownMark = { DestinationIcon(state.defaultDestination, state.installed, size = 20.dp) }
) { close ->
    DestinationChoices(state.destinations, state.installed, state.defaultDestination) { destination ->
        close()
        onSelect(destination)
    }
}

/**
 * A setting whose value, [shown] after its name, opens [menu], which is handed a way to close it. The whole row is the
 * button, so a screen reader says what's set with what it's for, and the value keeps its words whole beside the name,
 * or under it at a big font.
 */
@Composable
private fun MenuRow(
    label: String,
    shown: String,
    modifier: Modifier = Modifier,
    inset: Dp = 20.dp,
    shownMark: (@Composable () -> Unit)? = null,
    menu: @Composable (close: () -> Unit) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val usual = MaterialTheme.typography.bodyMedium
    val widthOf = rememberTextWidth()
    val oneLine = remember(widthOf, shown, usual) { widthOf(shown, usual) }
    // Where the row's content starts closer to its edge than its focus ring reaches, the row reaches out by the rest, as the card around it allows.
    val room = (FOCUS_RING_ROOM - inset).coerceAtLeast(0.dp)
    Box(Modifier.fillMaxWidth().ringRoom(room) { clickable(role = Role.Button) { expanded = true }.then(modifier) }) {
        LabelAndValue(
            label = { LabelText(label, style = MaterialTheme.typography.bodyLarge) },
            modifier = Modifier.padding(horizontal = inset, vertical = 16.dp)
        ) {
            Box {
                MarkedValue(
                    oneLine = oneLine,
                    mark = shownMark?.let { mark -> { ValueMark(mark) } },
                    chevron = { ValueChevron(expanded) }
                ) { room ->
                    // At the row's width, under the name, where the value is longest; beside it, it fits in one line.
                    // A word is never broken, but at a hyphen it has: in a size where the longest of them fits, its lines as close as that size has them.
                    // Android hyphenates a word of its own only where not even the smallest size fits it, which is better than a letter cut off.
                    FittedValueText(shown, usual, room)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) { menu { expanded = false } }
            }
        }
    }
}

/** A value's mark, with the gap before its words. It reads only what it's handed, so it's never recomposed alone. */
@NonRestartableComposable
@Composable
private fun ValueMark(mark: @Composable () -> Unit) = Box(Modifier.padding(end = VALUE_MARK_GAP)) { mark() }

/** A value's chevron, with the room before it. It reads only what it's handed, so it's never recomposed alone. */
@NonRestartableComposable
@Composable
private fun ValueChevron(expanded: Boolean) =
    AppIcon(R.drawable.ic_expand_more, contentDescription = null, modifier = Modifier.padding(start = VALUE_CHEVRON_GAP).size(VALUE_CHEVRON).flipWhen(expanded))

/** A value's chevron, and the room before it. */
private val VALUE_CHEVRON = 16.dp
private val VALUE_CHEVRON_GAP = 2.dp

/** Between a value's mark and its words. */
private val VALUE_MARK_GAP = 6.dp

/**
 * The app's color, picked from swatches in the look it has now, dark or light. The wallpaper's is
 * offered only where Android shares it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteRow(selected: Palette, onSelect: (Palette) -> Unit) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp)) {
        // The picked one by name, as the other rows say theirs, since a swatch alone doesn't say it.
        LabelAndValue(label = { LabelText(stringResource(R.string.setting_color), style = MaterialTheme.typography.bodyLarge) }) {
            SummaryValue(stringResource(selected.labelRes), mark = null)
        }
        // All in sight, spread across the row, onto another only on a screen too narrow for them.
        FlowRow(
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .selectableGroup()
        ) {
            Palette.entries.filter { it != Palette.WALLPAPER || wallpaperColors }.forEach { palette ->
                val wallpaper = if (palette == Palette.WALLPAPER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)).primary
                } else {
                    null
                }
                val accent = if (dark) palette.dark else palette.light
                Swatch(wallpaper ?: accent.primary, accent.onPrimary, stringResource(palette.labelRes), palette == selected) { onSelect(palette) }
            }
        }
    }
}

/** One color to pick: a round of it, ringed and ticked when it's the one picked. */
@Composable
private fun Swatch(color: Color, onColor: Color, name: String, isSelected: Boolean, onClick: () -> Unit) {
    // The ring fades rather than thins: a border of no width is still drawn, as a hairline.
    val ring by animateFloatAsState(if (isSelected) 1f else 0f, label = "swatch ring")
    Box(
        contentAlignment = Alignment.Center,
        // Its whole round takes a touch, as big as Android asks of one.
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .selectable(selected = isSelected, interactionSource = null, indication = focusRing(CircleShape), role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = name }
            .border(2.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = ring), CircleShape)
            .padding(6.dp)
            .clip(CircleShape)
            .background(color)
    ) {
        AnimatedVisibility(visible = isSelected, enter = Motion.pop, exit = fadeOut(Motion.fadeOut)) {
            Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = onColor, modifier = Modifier.size(18.dp))
        }
    }
}

private val Palette.labelRes: Int
    get() = when (this) {
        Palette.VIOLET -> R.string.palette_violet
        Palette.WALLPAPER -> R.string.palette_wallpaper
        Palette.OCEAN -> R.string.palette_ocean
        Palette.FOREST -> R.string.palette_forest
        Palette.SUNSET -> R.string.palette_sunset
        Palette.ROSE -> R.string.palette_rose
    }

/** Picks the language lyrics are translated into, or the app's own. */
@Composable
internal fun TranslateIntoRow(into: String?, onSelect: (String?) -> Unit) {
    val appLanguage = stringResource(R.string.translate_into_app_language)
    ChoiceRow(
        label = stringResource(R.string.setting_translate_into),
        choices = (listOf(null) + AppLanguage.translationTags).map { it to (it?.let(AppLanguage::displayName) ?: appLanguage) },
        selected = into,
        onSelect = onSelect,
        shown = into?.let(AppLanguage::displayName) ?: appLanguage,
        inset = 0.dp,
        mark = { tag, _ -> LanguageMark(tag) }
    )
}

/** Picks the languages the user reads, whose songs aren't translated: as many as they like, so the list stays open. */
@Composable
internal fun UntranslatedRow(untranslated: Set<String>, onChange: (Set<String>) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    LabelAndValue(
        label = { LabelText(stringResource(R.string.setting_untranslated), style = MaterialTheme.typography.bodyLarge) },
        modifier = Modifier
            .fillMaxWidth()
            .ringRoom { clickable(role = Role.Button) { expanded = true }.padding(vertical = 16.dp) }
    ) {
        val none = stringResource(R.string.untranslated_none)
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = AppLanguage.untranslatedTags.filter { it in untranslated }.joinToString { AppLanguage.displayName(it) }.ifEmpty { none },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                    // A long list moves under the name and runs out at the row's end, never one word cut short.
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                ValueChevron(expanded)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                AppLanguage.untranslatedTags.forEach { tag ->
                    val picked = tag in untranslated
                    PickedChoice(AppLanguage.displayName(tag), picked, onClick = { onChange(if (picked) untranslated - tag else untranslated + tag) }) { LanguageMark(tag) }
                }
            }
        }
    }
}

/** Picks the app's language, or the phone's with "System default". */
@Composable
private fun LanguageRow(onSelect: (String?) -> Unit) {
    val context = LocalContext.current
    val current = remember { AppLanguage.current(context) }
    val systemDefault = stringResource(R.string.language_system_default)
    ChoiceRow(
        label = stringResource(R.string.setting_language),
        choices = (listOf(null) + AppLanguage.tags).map { it to (it?.let(AppLanguage::displayName) ?: systemDefault) },
        selected = current,
        onSelect = onSelect,
        shown = current?.let(AppLanguage::displayName) ?: systemDefault,
        mark = { tag, _ -> LanguageMark(tag) }
    )
}

/** The installed version, e.g. "1.2.1", or "1.2.1-dev.5" for a build made after a release. */
@Composable
internal fun appVersion(): String {
    val context = LocalContext.current
    return remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
}

/** Everything Settings offers for one source of links: a service, or a web frontend's sites. */
internal class SourceSettings(
    val key: String,
    /** Whose icon it shows. */
    val icon: Destination,
    val label: String,
    val on: Boolean,
    /** The app the user listens in, which can't be turned on while its links would just go back to it. */
    val locked: Boolean,
    val listeningNote: String?,
    val notAllowed: Boolean,
    /** Installed apps that still open its links themselves, so none of them reach Crosstune. */
    val keptBy: List<String>,
    val rule: Destination?,
    /** Where its links go without a rule of their own. */
    val fallback: Destination,
    /** Null where tapped links can't reach Crosstune, as for web frontends' sites. */
    val onToggle: ((Boolean) -> Unit)?,
    val onRule: (Destination?) -> Unit,
    /** YouTube and its frontends, which are mostly videos that aren't music. */
    val video: Boolean = false,
    /** For web frontends, the site they open videos on when picked as where to open things. */
    val site: Destination.Alternative? = null
)

@Composable
private fun sourceSettings(state: UiState, actions: ScreenActions): List<SourceSettings> {
    val keptBy = { key: String -> state.claimingAppsBySource?.get(key).orEmpty().filterValues { it }.keys.map { it.label }.sorted() }
    val services = MusicService.entries.filter { it.canBeSource }.map { source ->
        val intercepted = source in state.intercepted
        val rule = state.rules[source]
        val listeningHere = source == state.listeningService() && rule == null
        val label = stringResource(source.labelRes)
        SourceSettings(
            key = source.name,
            icon = Destination.Service(source),
            label = label,
            on = intercepted,
            // Already on from before the rule existed: it can still be turned off.
            locked = listeningHere && !intercepted,
            // Off and locked, the note also says how to turn it on.
            listeningNote = if (listeningHere) {
                stringResource(if (intercepted) R.string.setup_sources_listening_note else R.string.settings_listening_locked, label)
            } else {
                null
            },
            notAllowed = intercepted && state.unapprovedHosts?.get(source).orEmpty().isNotEmpty(),
            keptBy = if (intercepted) keptBy(source.name) else emptyList(),
            rule = rule,
            fallback = state.defaultDestination,
            // Links Crosstune can't open when tapped still come shared or pasted, so like the frontends' only where they go is set.
            onToggle = if (source.opensTappedLinks) { on -> actions.onInterceptChange(source, on) } else null,
            onRule = { actions.onRuleChange(source, it) },
            video = source == MusicService.YOUTUBE
        )
    }
    // Their links reach Crosstune shared or pasted, so only where they go and their site are set here.
    val frontends = Frontend.SOURCES.map { frontend ->
        SourceSettings(
            key = Destination.FRONTEND_PREFIX + frontend.name,
            icon = Destination.Alternative(frontend),
            label = frontend.label,
            on = false,
            locked = false,
            listeningNote = null,
            notAllowed = false,
            keptBy = emptyList(),
            rule = state.frontendRules[frontend],
            // Without a rule of its own, its videos go where YouTube's do.
            fallback = state.rules[MusicService.YOUTUBE] ?: state.defaultDestination,
            onToggle = null,
            onRule = { actions.onFrontendRuleChange(frontend, it) },
            video = true,
            site = state.destinations.filterIsInstance<Destination.Alternative>().firstOrNull { it.frontend == frontend }
        )
    }
    return services + frontends
}

/**
 * What keeps a source on from getting its links, if anything: Android not allowing them yet, or apps
 * that still open them themselves. Either way Crosstune gets none of them until it's fixed.
 */
@Composable
private fun SourceSettings.trouble(): String? = when {
    notAllowed -> stringResource(R.string.setup_not_allowed)
    keptBy.size == 1 -> stringResource(R.string.notice_app_still_opens, keptBy.single())
    keptBy.isNotEmpty() -> stringResource(R.string.notice_apps_still_open, keptBy.joinToString(", "))
    else -> null
}

/**
 * One source in the list: its name, what needs attention or where its links go, and its switch.
 * Tapping the name opens the rest of its options.
 */
private val SourceSettings.showsRule: Boolean get() {
    if (notAllowed || locked) return false
    return on || onToggle == null
}

@Composable
private fun SourceSummaryRow(item: SourceSettings, installed: Set<MusicService>, onOpen: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(end = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onOpen)
                .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DestinationIcon(item.icon, installed)
            Column(modifier = Modifier.weight(1f, fill = false).padding(start = 16.dp)) {
            Text(item.label, style = MaterialTheme.typography.bodyLarge)
            item.rule?.takeIf { item.showsRule }?.let { rule ->
                // Only when it differs from the default, so the list stays quiet.
                Text(
                    stringResource(R.string.rule_opens_in, rule.label()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            }
            // Marks, not words, so a list of them stays quiet: the notice above says what to do.
            val trouble = item.trouble()
            if (trouble != null) {
                AppIcon(
                    R.drawable.ic_error, contentDescription = trouble,
                    tint = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 8.dp).size(18.dp)
                )
            } else if (item.locked) {
                // The switch is off and can't be turned on; the reason is on the source's page.
                AppIcon(
                    R.drawable.ic_lock, contentDescription = stringResource(R.string.settings_where_you_listen),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp).size(18.dp)
                )
            }
        }
        item.onToggle?.let { onToggle ->
            Switch(
                checked = item.on,
                onCheckedChange = onToggle,
                enabled = !item.locked,
                modifier = Modifier.semantics { contentDescription = item.label }
            )
        }
    }
}

/**
 * One source's own page: whether Crosstune opens its links, whether Android lets it, where they go,
 * for web frontends their site, and the apps that can open the same links.
 */
@Composable
private fun SourcePage(
    item: SourceSettings,
    destinations: List<Destination>,
    installed: Set<MusicService>,
    claimingApps: Map<String, Map<LinkApp, Boolean>>,
    onlyMusicVideos: Boolean,
    actions: ScreenActions,
    fixingLinks: Boolean,
    onBack: () -> Unit
) {
    Page(
        title = item.label,
        navigationIcon = { BackButton(onBack) }
    ) {
        Group(modifier = Modifier.padding(top = 8.dp)) {
            val onToggle = item.onToggle
            // What keeps it from getting its links goes with the switch, not apart from it.
            if (onToggle != null) {
                Column {
                    SettingSwitch(
                        label = stringResource(R.string.source_open_links),
                        description = item.listeningNote,
                        checked = item.on,
                        onCheckedChange = onToggle,
                        enabled = !item.locked
                    )
                    if (item.notAllowed) NotAllowedRow(fixingLinks, actions)
                }
            }
            if (item.video) {
                // Shared by YouTube, Invidious and Piped.
                SettingSwitch(
                    label = stringResource(R.string.setting_only_music_videos),
                    description = stringResource(R.string.setting_only_music_videos_description),
                    checked = onlyMusicVideos,
                    onCheckedChange = actions.onOnlyMusicVideosChange
                )
            }
            RuleMenu(item.rule, item.fallback, destinations, installed, item.onRule)
            item.site?.let { site ->
                FrontendSiteRow(site) { actions.onFrontendInstanceChange(site.frontend, it) }
            }
        }
        // Kept here even once they let Crosstune open the links, so the choice can be undone.
        // Locked, the app the user listens in keeping its links is just what should happen.
        val owners = if (item.locked) emptyMap() else claimingApps[item.key].orEmpty()
        if (owners.isNotEmpty()) {
            SectionHeader(
                title = stringResource(R.string.settings_link_owners_title),
                description = stringResource(R.string.settings_link_owners_description)
            )
            Group {
                owners.entries.forEach { (app, opensThem) ->
                    LinkOwnerRow(app, opensThem = opensThem, onClick = { actions.onOpenAppLinkSettings(app) })
                }
            }
        }
    }
}

@Composable
private fun NotAllowedRow(fixing: Boolean, actions: ScreenActions) {
    Row(modifier = Modifier.padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        LabelAndValue(
            label = { LabelText(stringResource(R.string.setup_not_allowed), style = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.error)) },
            modifier = Modifier.weight(1f)
        ) {
            OneTapButton(stringResource(R.string.allow_button), actions.onAllowLinks, fixing = fixing)
        }
    }
}

/** The arrow on the menu of where a source's links open. */
internal const val RULE_MENU_ARROW_TAG = "rule-menu-arrow"

@Composable
private fun RuleMenu(rule: Destination?, fallback: Destination, destinations: List<Destination>, installed: Set<MusicService>, onChange: (Destination?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val defaultLabel = stringResource(R.string.rule_default, fallback.label())
    Box(modifier = Modifier.padding(start = 8.dp)) {
        TextButton(onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 12.dp)) {
            // The words give way to the arrow, onto more lines, so a long name can't squeeze it out.
            Text(
                stringResource(R.string.rule_opens_in, rule?.label() ?: defaultLabel),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f, fill = false)
            )
            AppIcon(
                R.drawable.ic_expand_more,
                contentDescription = null,
                modifier = Modifier
                    .padding(start = 2.dp)
                    .size(16.dp)
                    .flipWhen(expanded)
                    .testTag(RULE_MENU_ARROW_TAG)
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            PickedChoice(defaultLabel, rule == null, onClick = {
                expanded = false
                onChange(null)
            })
            destinations.forEach { destination ->
                PickedChoice(destination.label(), destination == rule, onClick = {
                    expanded = false
                    onChange(destination)
                }) { DestinationIcon(destination, installed) }
            }
        }
    }
}

@Composable
private fun AddCustomDestinationForm(onAdd: (String, String) -> Boolean, onCancel: () -> Unit, first: FocusRequester, tv: Boolean) {
    var name by rememberSaveable { mutableStateOf("") }
    var template by rememberSaveable { mutableStateOf("https://") }
    var invalid by rememberSaveable { mutableStateOf(false) }
    val remote = LocalFocusManager.current.takeIf { tv }
    var typedIn by remember { mutableStateOf(false) }
    // How tall the Search URL field is with its hint, as last laid out with it.
    var tall by remember { mutableIntStateOf(0) }
    // Two lines long, the hint steps aside while it's typed in where it would leave the field no room to show whole over
    // the keyboard, as in a window wide and short; the field says what it's for, and a problem still shows (Issue #1554).
    val hint = invalid || !typedIn || !keyboardLeavesLessThan(tall)
    Form {
        LabeledTextField(
            value = name,
            onValueChange = { name = it; invalid = false },
            label = stringResource(R.string.custom_name_label),
            singleLine = true,
            keyboardOptions = KeyboardOptions.Default,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth().focusRequester(first).upAndDownLeave(remote).field(0)
        )
        LabeledTextField(
            value = template,
            onValueChange = { template = it; invalid = false },
            label = stringResource(R.string.custom_template_label),
            supportingText = if (hint) {
                {
                    if (invalid) Text(stringResource(R.string.custom_template_invalid), modifier = Modifier.problem(1))
                    else Text(stringResource(R.string.custom_template_hint))
                }
            } else {
                null
            },
            isError = invalid,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            shape = MaterialTheme.shapes.small,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .upAndDownLeave(remote)
                .field(1)
                .onFocusChanged { typedIn = it.isFocused }
                .onSizeChanged { if (hint) tall = it.height }
        )
        FormButtons(
            icon = R.drawable.ic_add,
            label = stringResource(R.string.add_button),
            onClick = { invalid = !onAdd(name, template) },
            onCancel = onCancel
        )
    }
}

/** Whether the keyboard, if up, leaves less room under the status bar than [tall] pixels: something that tall can't show whole over it. */
@Composable
private fun keyboardLeavesLessThan(tall: Int): Boolean {
    val density = LocalDensity.current
    return LocalWindowInfo.current.containerSize.height - WindowInsets.ime.getBottom(density) - WindowInsets.statusBars.getTop(density) < tall
}

@Preview(showBackground = true)
@Composable
internal fun SettingsScreenPreview() {
    CrosstuneTheme {
        SettingsScreen(
            state = UiState(
                intercepted = setOf(MusicService.SPOTIFY, MusicService.YOUTUBE),
                rules = mapOf(MusicService.YOUTUBE to Destination.Service(MusicService.YOUTUBE_MUSIC)),
                destinations = MusicService.entries.map(Destination::Service)
            ),
            actions = ScreenActions(),
            onBack = {},
            openSource = SOURCES_PAGE
        )
    }
}

/**
 * "Made with ♥ by astro", the heart drawn in the words where the translation puts it, so the words
 * wrap as one line of text at a big font rather than each piece squeezed beside the others.
 * Screen readers read the words without it.
 */
@Composable
private fun MadeWithLove(modifier: Modifier = Modifier) {
    val (before, after) = stringResource(R.string.made_with_love, HEART).split(HEART)
    val text = buildAnnotatedString {
        append(before)
        appendInlineContent(HEART_ID, HEART)
        append(after)
    }
    val heart = mapOf(
        HEART_ID to InlineTextContent(Placeholder(1.2.em, 1.em, PlaceholderVerticalAlign.TextCenter)) {
            Image(painterResource(R.drawable.ic_heart), contentDescription = null, modifier = Modifier.padding(horizontal = 1.dp).fillMaxSize())
        }
    )
    Text(text, style = MaterialTheme.typography.bodyLarge.copy(hyphens = Hyphens.Auto), inlineContent = heart, modifier = modifier.semantics { contentDescription = (before + after).replace(Regex("\\s+"), " ").trim() })
}

private const val HEART_ID = "heart"
