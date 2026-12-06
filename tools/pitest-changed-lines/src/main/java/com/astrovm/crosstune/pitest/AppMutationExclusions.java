package com.astrovm.crosstune.pitest;

import java.util.List;
import java.util.Set;
import org.pitest.mutationtest.engine.MutationDetails;

/** App-specific exclusions. Keep these narrower than the behavior the screens and services own. */
final class AppMutationExclusions {
    private static final String CALL = "removed call to ";
    // These super calls hand lifecycle events back to Android. The app's handling of the same events stays in scope.
    private static final Set<String> MAIN_LIFECYCLE = Set.of(
        CALL + "androidx/activity/ComponentActivity::onDestroy",
        CALL + "androidx/activity/ComponentActivity::onNewIntent",
        CALL + "androidx/activity/ComponentActivity::onUserInteraction",
        CALL + "androidx/activity/ComponentActivity::onWindowFocusChanged");
    private static final Set<String> SERVICE_LIFECYCLE = Set.of(
        CALL + "android/app/Service::onCreate",
        CALL + "android/app/Service::onConfigurationChanged",
        CALL + "android/app/Service::onDestroy");
    // Only tests call these @VisibleForTesting accessors. The app reads the fields, whose values and
    // use in the actual factories stay in scope.
    private static final Set<String> MAIN_TEST_ACCESSORS = Set.of(
        "getLyricsMatchingDispatcher$app", "getLookAheadLyrics$app", "getMusicBrainzGapMs$app",
        "getLyricsBusyPauseMs$app", "setLyricsBusyPauseMs$app", "getReportPaceMs$app",
        "getListenAlongPauseMs$app", "getQuietPauseMs$app", "getHearingFactory$app", "getLyricsLanguageFactory$app");
    // Report reads these internal payload fields directly. The wire format never calls these generated getters.
    private static final Set<String> REPORT_UNUSED_GETTERS = Set.of(
        "getVersion", "getSong", "getTimed", "getSynced", "getComment", "getSung", "getLengthMs", "getTiming", "getProblem");
    private static final Set<String> LABELLED_LYRIC_ICONS = Set.of(
        "SizeSlider", "VisualsMenu$lambda$1", "MenuAction", "MenuSwitch", "LineAction$lambda$1", "SongsNamed",
        // The songs-like button's glyph, beside its label, and those beside Yes on the offer to report and Download on the speech model's.
        "lambda__688929502$lambda$0", "lambda__2130154271$lambda$0", "lambda__2031180022$lambda$0",
        // The translation chip's glyph, over its label.
        "lambda_2043844921$lambda$0");
    private static final Set<String> BAR_TOOL_LOOKS = Set.of(
        "ListenAlongButton$lambda$1", "ListenAlongButton$lambda$3$0", "BreathingButton$lambda$0", "BreathingButton$lambda$2$0$0$0",
        "LitButton$lambda$0", "LitButton$lambda$1");
    private static final Set<String> LABELLED_SETTINGS_ICONS = Set.of(
        "LinkOwnerRow", "FrontendSiteRow", "LanguageMark", "ChatGptRow", "ManageUsageRow", "StepsRow-0vH8DBg", "PageRow", "NoticeLink",
        "ExactReminderRow$lambda$0$0");
    private static final Set<String> MAIN_SCREEN_GLYPHS = Set.of(
        "lambda_603765026$lambda$0", "lambda__521640490$lambda$0", "lambda_1205451222$lambda$0", "lambda__1712586204$lambda$0");

    private AppMutationExclusions() {
    }

    /**
     * Where an exclusion below may leave a mutant out: in [file], the class [owner]'s [method], from line [from] to line
     * [to], which hold the code [first] and [last]. Kotlin names lambdas and Compose's singletons by number and hash, so
     * an edit above can give a name to other code: the lines keep a rule to the code it was written for, and
     * ExcludedLinesTest fails when a rule matches a mutant of the app outside them, or a line no longer holds its code.
     */
    record Place(String file, String owner, String method, int from, int to, String first, String last) {
        boolean holds(MutationDetails mutation) {
            int line = mutation.getLineNumber();
            return mutation.getFilename().equals(file) && mutation.getClassName().asInternalName().equals(APP + owner) &&
                mutation.getMethod().equals(method) && from <= line && line <= to;
        }
    }

    private static final String APP = "com/astrovm/crosstune/";

    private static Place place(String file, String owner, String method, int line, String code) {
        return new Place(file, owner, method, line, line, code, code);
    }

    private static Place place(String file, String owner, String method, int from, int to, String first, String last) {
        return new Place(file, owner, method, from, to, first, last);
    }

    /** Each method and lines an exclusion is for, made from the mutants it leaves out of the app as built. */
    static final List<Place> PLACES = List.of(
        place("AndroidPictures.kt", "AndroidPicturesKt", "AndroidAppIcon", 170, 174, "internal fun AndroidAppIcon() {", "}"),
        place("AndroidPictures.kt", "AndroidPicturesKt", "ControlFor", 113, 132, "private fun ControlFor(control: Control) {", "}"),
        place("AndroidPictures.kt", "AndroidPicturesKt", "PictureGap", 290, "internal fun PictureGap() = Spacer(Modifier.size(10.dp))"),
        place("AndroidPictures.kt", "ComposableSingletons$AndroidPicturesKt", "lambda_1444673093$lambda$0", 224, "AndroidRow(stringResource(R.string.app_name), Control.SWITCH"),
        place("AndroidPictures.kt", "ComposableSingletons$AndroidPicturesKt", "lambda__1093355589$lambda$0", 172, "Box(contentAlignment = Alignment.Center) { AppLogo(size = 20"),
        place("AndroidPictures.kt", "ComposableSingletons$AndroidPicturesKt", "lambda__1704756082$lambda$0", 277, "leading = { AndroidAppIcon() }"),
        place("BorrowedTimings.kt", "BorrowedTimings", "timeAt", 77, 80, "val after = anchors.indexOfFirst { it.first > at }", "after < 0 -> (lastTime + (at - lastAt) * perLetter).toLong()"),
        place("CardTypesPanel.kt", "ComposableSingletons$CardTypesPanelKt", "lambda_1897824761$lambda$0", 130, "Box(Modifier.size(40.dp), contentAlignment = Alignment.Cente"),
        place("CardTypesPanel.kt", "ComposableSingletons$CardTypesPanelKt", "lambda__367918779$lambda$0", 120, 121, "AppIcon(R.drawable.ic_edit, contentDescription = null, modif", "Spacer(Modifier.width(8.dp))"),
        place("ChatGptSignInService.kt", "ChatGptSignInService$Companion", "stop", 35, "fun stop(context: Context) = context.stopService(Intent(cont"),
        place("Choices.kt", "ChoicesKt", "PackageIcon-rAjV9yQ", 53, 59, "internal fun PackageIcon(packageName: String, size: Dp = 32.", "}"),
        place("Choices.kt", "ChoicesKt", "appsToStop", 72, "val known = seen.split(',').filter { it.isNotEmpty() }"),
        place("Chords.kt", "ChordSheets", "estimatedOffsets", 883, "for (at in start + 1 until end) offsets[at] = offsets[start]"),
        place("Chords.kt", "ChordSheets", "letterAt", 412, 414, "val nearer = distance < bestDistance - JTOTAL_TIE_DISTANCE", "if (nearer || (tied && start > bestStart + JTOTAL_TIE_DISTAN"),
        place("Chords.kt", "ChordSheets$Letters", "key", 933, "val plain = if (letter in '！'..'～') letter - 0xFEE0 else let"),
        place("ClipboardTileService.kt", "ClipboardTileService", "onClick", 13, "super.onClick()"),
        place("CrosstuneScreen.kt", "ComposableSingletons$CrosstuneScreenKt", "lambda_1205451222$lambda$0", 2145, "AppIcon(R.drawable.ic_play, contentDescription = null, modif"),
        place("CrosstuneScreen.kt", "ComposableSingletons$CrosstuneScreenKt", "lambda_603765026$lambda$0", 1325, "AppIcon(R.drawable.ic_queue_music, contentDescription = null"),
        place("CrosstuneScreen.kt", "ComposableSingletons$CrosstuneScreenKt", "lambda__1712586204$lambda$0", 2233, "leadingIcon = { Box(Modifier.size(32.dp), contentAlignment ="),
        place("CrosstuneScreen.kt", "ComposableSingletons$CrosstuneScreenKt", "lambda__521640490$lambda$0", 1977, "leadingIcon = { AppIcon(R.drawable.ic_search, contentDescrip"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "DestinationPicker$lambda$1", 2316, "Box(Modifier.size(32.dp), contentAlignment = Alignment.Cente"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "ErrorCard$lambda$1", 1397, "AppIcon(R.drawable.ic_error, contentDescription = null, modi"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "Handoff$lambda$0$0$1", 1078, "AppLogo(size = 64.dp)"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "NoticeStrip$lambda$0", 1131, "AppIcon(R.drawable.ic_info, contentDescription = null, modif"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "ResultCard$lambda$2$2", 1538, "Box("),
        place("CrosstuneScreen.kt", "ScreenActions", "_init_$lambda$37", 242, "val onAddCustom: (String, String) -> Boolean = { _, _ -> fal"),
        place("CrosstuneScreen.kt", "ScreenActions", "_init_$lambda$39", 244, "val onFrontendInstanceChange: (Frontend, String) -> Boolean "),
        place("CrosstuneWidget.kt", "CrosstuneWidgetKt", "WidgetContent$lambda$0$0", 174, "Spacer(GlanceModifier.width(10.dp))"),
        place("CrosstuneWidget.kt", "CrosstuneWidgetKt", "WidgetContent$lambda$0$1$0", 204, 212, "Spacer(GlanceModifier.width(6.dp))", "Spacer(GlanceModifier.width(6.dp))"),
        place("CrosstuneWidget.kt", "CrosstuneWidgetKt", "WidgetContent$lambda$0$1$0$0", 187, "Spacer(GlanceModifier.width(10.dp))"),
        place("Destinations.kt", "DestinationStore", "_init_$lambda$1", 77, "private val isInstalled: (String) -> Boolean = { true }"),
        place("ExactMatcher.kt", "ExactMatcher", "beforeTrailingWord", 2125, "if (start < 1 || !isPatternSpace(this[start - 1]) || !endsWi"),
        place("ExactMatcher.kt", "ExactMatcher", "deezerNames", 2377, "val artistId = deezerArtistId(first) ?: return emptyList()"),
        place("ExactMatcher.kt", "ExactMatcher", "equivalentAlbumReleases", 1708, 1711, "if (live || !names.appleFound) return emptySet()", "if (primary != null && group.size > 1) {"),
        place("ExactMatcher.kt", "ExactMatcher", "isTheSongInAnotherScript", 2558, "if (row.name.none { it.isLetter() && it.code > 0x7f }) retur"),
        place("ExactMatcher.kt", "ExactMatcher", "knownVideoFitsSource", 1271, "if (videoNamesDifferentEdition(row.name, names)) return fals"),
        place("ExactMatcher.kt", "ExactMatcher", "pickedFrom", 2059, "val off = row.lengthMs?.let { length -> search.names.lengths"),
        place("ExactMatcher.kt", "ExactMatcher", "titleIn", 2749, "letters.any { it.code > 0x7f } -> letters in SongNames.norma"),
        place("Feedback.kt", "ComposableSingletons$FeedbackKt", "lambda__799765584$lambda$0", 409, "icon = { AppIcon(R.drawable.ic_feedback, contentDescription "),
        place("Feedback.kt", "FeedbackKt", "SendDialog$lambda$2$1", 529, 530, "else AppIcon(R.drawable.ic_send, contentDescription = null, ", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))"),
        place("Feedback.kt", "Report", "getComment", 80, "val comment: String = \"\","),
        place("Feedback.kt", "Report", "getLengthMs", 82, "val lengthMs: Long? = null,"),
        place("Feedback.kt", "Report", "getProblem", 84, "val problem: SongProblem? = null,"),
        place("Feedback.kt", "Report", "getSong", 75, "val song: MusicMetadata? = null,"),
        place("Feedback.kt", "Report", "getSung", 81, "val sung: Boolean = false,"),
        place("Feedback.kt", "Report", "getSynced", 77, "val synced: Boolean = false,"),
        place("Feedback.kt", "Report", "getTimed", 76, "val timed: Boolean = false,"),
        place("Feedback.kt", "Report", "getTiming", 83, "val timing: List<HandTiming> = emptyList(),"),
        place("Feedback.kt", "Report", "getVersion", 74, "val version: String,"),
        place("FixCenter.kt", "FixCenterKt", "FixAll$lambda$0$1", 321, 323, "AppIcon(icon, contentDescription = null, modifier = Modifier", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))"),
        place("FixCenter.kt", "FixCenterKt", "FixStepPage$lambda$5$1$0$0$1", 498, "NeedIcon(shown)"),
        place("FixCenter.kt", "FixCenterKt", "FloatingGuide$lambda$0", 763, 769, "AppIcon(R.drawable.ic_check, contentDescription = null, tint", "AppLogo(size = 18.dp)"),
        place("FixCenter.kt", "FixCenterKt", "NeedIcon-rAjV9yQ", 417, 421, "PackageIcon(need.app.packageName, size)", "AppIcon(need.icon(), contentDescription = null, tint = Mater"),
        place("FixCenter.kt", "FixCenterKt", "StepButtons$lambda$0$1", 551, 552, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))"),
        place("FixCenter.kt", "FixCenterKt", "bold", 580, "emphasizeWords(text, words)"),
        place("FixCenter.kt", "FixCenterKt", "emphasizeWords", 588, "if (at >= 0) addStyle(SpanStyle(fontWeight = FontWeight.Semi"),
        place("FixCenter.kt", "FixCenterKt", "fixSteps$lambda$2", 644, "PictureGap()"),
        place("FixCenter.kt", "FixCenterKt", "fixSteps$lambda$3", 654, "PictureGap()"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda_1975554855$lambda$0", 291, "IconButton(onClick = onSettings) { AppIcon(R.drawable.ic_tun"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda_21004624$lambda$0", 292, "IconButton(onClick = actions.onClose) { AppIcon(R.drawable.i"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda_750546797$lambda$0", 346, "AppIcon(R.drawable.ic_lock, contentDescription = null)"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda__1069953870$lambda$0", 323, "IconButton(onClick = { words = false }) { AppIcon(R.drawable"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda__1239393033$lambda$0", 356, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda__1490515018$lambda$0", 330, 332, "AppIcon(R.drawable.ic_translate, contentDescription = null)", "AppIcon(R.drawable.ic_chevron_right, contentDescription = nu"),
        place("FloatingLyrics.kt", "FloatingLyricsKt", "EmptyFloatingPanel", 249, "private fun EmptyFloatingPanel() = Box(Modifier.fillMaxWidth"),
        place("FloatingLyrics.kt", "FloatingLyricsKt", "FloatingOverApps$lambda$3$2", 230, "FloatingPanel.NONE -> EmptyFloatingPanel()"),
        place("FloatingLyrics.kt", "FloatingLyricsKt", "controlOutline", 254, "if (controls) border(2.dp, MaterialTheme.colorScheme.primary"),
        place("FloatingLyricsService.kt", "FloatingLyricsService", "onConfigurationChanged", 253, "super.onConfigurationChanged(newConfig)"),
        place("FloatingLyricsService.kt", "FloatingLyricsService", "onCreate", 167, "super.onCreate()"),
        place("FloatingLyricsService.kt", "FloatingLyricsService", "onDestroy", 564, "super.onDestroy()"),
        place("FloatingLyricsService.kt", "FloatingLyricsService$GestureFrame", "dispatchTouchEvent", 409, 411, "if (event.actionMasked != MotionEvent.ACTION_OUTSIDE) return", "return true"),
        place("FloatingLyricsService.kt", "FloatingLyricsService$GestureFrame", "onMeasure", 471, "val left = host.state.floating.top.takeIf { it >= 0 } ?: par"),
        place("Frontend.kt", "Frontend", "getColor", 18, "val color: Long? = null"),
        place("GuideActivity.kt", "GuideActivity", "onDestroy", 112, "super.onDestroy()"),
        place("LayerSwipe.kt", "LayerSwipe", "getDistance", 61, "var distance = 1f"),
        place("LayerSwipe.kt", "LayerSwipe", "getFlick", 62, "var flick = 1f"),
        place("LayerSwipe.kt", "LayerSwipe", "getUp", 56, "var up: Layer? = null"),
        place("LayerSwipe.kt", "LayerSwipeKt", "goingAway_L8ZKh_E$lambda$0", 246, 250, "alpha = 1f - gone", "}"),
        place("ListeningScreen.kt", "ComposableSingletons$ListeningScreenKt", "lambda_318421735$lambda$0", 84, "AppIcon(R.drawable.ic_recognize, contentDescription = null, "),
        place("ListeningScreen.kt", "ListeningScreenKt", "Waves", 57, 88, "private fun Waves() {", "}"),
        place("ListeningScreen.kt", "ListeningScreenKt", "Waves$lambda$1$0", 77, 79, "drawCircle(color.copy(alpha = 0.3f * (1 - grown)), radius = ", "},"),
        place("LyricsFinder.kt", "LyricsFinderKt", "inCaseOf", 405, "written.first().isUpperCase() -> replaceFirstChar(Char::uppe"),
        place("LyricsFinder.kt", "LyricsFinderKt", "isLostLetter", 390, "letter.code > 0x7F && letter.isLetter() && Character.Unicode"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda_2043844921$lambda$0", 1045, "AppIcon(R.drawable.ic_translate, contentDescription = null, "),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda__2031180022$lambda$0", 884, 885, "AppIcon(R.drawable.ic_download, contentDescription = null, m", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda__2089500128$lambda$0", 403, "LyricsMessage(Modifier.semantics { contentDescription = load"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda__2130154271$lambda$0", 848, 849, "AppIcon(R.drawable.ic_check, contentDescription = null, modi", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda__688929502$lambda$0", 2747, "AppIcon(R.drawable.ic_queue_music, contentDescription = null"),
        place("LyricsScreen.kt", "LyricsScreenKt", "BreathingButton$lambda$0", 1528, "val breath by transition.animateFloat(1f, 0.35f, infiniteRep"),
        place("LyricsScreen.kt", "LyricsScreenKt", "BreathingButton$lambda$2$0$0$0", 1531, "Icon(painterResource(icon), contentDescription = stringResou"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ChooseLinesSheet$lambda$13", 1245, "CoverArt(song.artworkUrl, loadArtwork, size = 40.dp)"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ChooseLinesSheet$lambda$13$0$1$0$0", 1252, "items(lines, key = { \"line|${it.index}\" }) { line ->"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ChooseLinesSheet$lambda$13$0$1$0$2", 1276, "items(others, key = { \"kept|${it.text}|${it.line}\" }) { save"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ChordedLine$lambda$14$0", 2235, 2246, "val places = layout?.let { chordPlaces(chords.over, labels.m", "}"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LineAction$lambda$1", 2563, "leadingIcon = { AppIcon(icon, contentDescription = null, mod"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ListenAlongButton$lambda$1", 1503, "val background by animateColorAsState(if (listening) Materia"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ListenAlongButton$lambda$3$0", 1508, 1511, "val beat = if (listening) pulse else 1f", "}"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LitButton$lambda$0", 1552, "val background by animateColorAsState(if (on) MaterialTheme."),
        place("LyricsScreen.kt", "LyricsScreenKt", "LitButton$lambda$1", 1553, "val tint by animateColorAsState(if (on) MaterialTheme.colorS"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LoadingLines", 1685, 1699, "private fun LoadingLines() {", "}"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LoadingLines$lambda$0", 1687, "val breath by transition.animateFloat(0.25f, 0.6f, infiniteR"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LyricLineText$lambda$3$0", 1993, 1996, "scaleY = scale", "compositingStrategy = CompositingStrategy.ModulateAlpha"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LyricsHeader$lambda$2", 588, "var skippedNext by remember { mutableStateOf<Boolean?>(null)"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LyricsHeader$lambda$8$0", 602, "skippedNext = next"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LyricsHeader$lambda$9$2$0", 664, "alpha = 1f - (abs(swiped.value) / size.width).coerceIn(0f, 1"),
        place("LyricsScreen.kt", "LyricsScreenKt", "MenuAction", 1647, "AppIcon(icon, contentDescription = null, modifier = Modifier"),
        place("LyricsScreen.kt", "LyricsScreenKt", "MenuSwitch", 1669, "if (icon != null) AppIcon(icon, contentDescription = null, m"),
        place("LyricsScreen.kt", "LyricsScreenKt", "RubyLine_jA1GFJw$lambda$7$0", 2351, "}"),
        place("LyricsScreen.kt", "LyricsScreenKt", "SingingModelOffer$lambda$0", 879, "Spacer(Modifier.width(12.dp))"),
        place("LyricsScreen.kt", "LyricsScreenKt", "SizeSlider", 1151, "AppIcon(icon, contentDescription = null, modifier = Modifier"),
        place("LyricsScreen.kt", "LyricsScreenKt", "SongsNamed", 2866, "AppIcon(R.drawable.ic_music_note, contentDescription = null,"),
        place("LyricsScreen.kt", "LyricsScreenKt", "StudyMenu$lambda$1", 1198, "HorizontalDivider(Modifier.padding(vertical = 4.dp))"),
        place("LyricsScreen.kt", "LyricsScreenKt", "VisualsMenu$lambda$1", 1575, 1604, "HorizontalDivider(Modifier.padding(vertical = 4.dp))", "HorizontalDivider(Modifier.padding(vertical = 4.dp))"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedAtEdges", 930, "}"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedAtEdges$lambda$0", 925, 930, "val item = info.visibleItemsInfo.firstOrNull { it.index == i", "}"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedEdges", 910, "}"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedEdges$lambda$0", 905, "private fun Modifier.fadedEdges(): Modifier = graphicsLayer "),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedEdges$lambda$1", 906, 910, "drawContent()", "}"),
        place("LyricsScreen.kt", "LyricsScreenKt", "layerChipPaint", 1122, 1123, "if (on) Modifier.background(colors.secondaryContainer) to co", "else Modifier.border(1.dp, colors.outlineVariant, shape) to "),
        place("LyricsScreen.kt", "LyricsScreenKt", "lineAlpha", 2022, "place < 0 -> 0.4f"),
        place("LyricsScreen.kt", "LyricsScreenKt$LyricsHeader$1$1", "invokeSuspend", 592, "skippedNext = null"),
        place("LyricsScreen.kt", "LyricsScreenKt$LyricsHeader$2$2$1", "invoke$lambda$3", 654, "change.consume()"),
        place("LyricsScreen.kt", "LyricsScreenKt$LyricsScreen$10$1$1$1$1", "invokeSuspend", 327, "if (awaitPointerEvent(PointerEventPass.Initial).changes.any "),
        place("LyricsScreen.kt", "LyricsScreenKt$LyricsScreen$10$1$2$1", "invoke-ZmokQxo", 333, "touches++"),
        place("LyricsTileService.kt", "LyricsTileService", "onClick", 12, "super.onClick()"),
        place("MainActivity.kt", "MainActivity", "onCreate", 619, "enableEdgeToEdge()"),
        place("MainActivity.kt", "MainActivity", "onDestroy", 1143, "super.onDestroy()"),
        place("MainActivity.kt", "MainActivity", "onNewIntent", 1185, "super.onNewIntent(intent)"),
        place("MainActivity.kt", "MainActivity", "onUserInteraction", 1337, "super.onUserInteraction()"),
        place("MainActivity.kt", "MainActivity", "onWindowFocusChanged", 1233, "super.onWindowFocusChanged(hasFocus)"),
        place("MainActivity.kt", "MainActivity$Companion", "getHearingFactory$app", 542, "internal var hearingFactory: (() -> SongHearing)? = null"),
        place("MainActivity.kt", "MainActivity$Companion", "getListenAlongPauseMs$app", 526, "internal var listenAlongPauseMs: Long = MainViewModel.LISTEN"),
        place("MainActivity.kt", "MainActivity$Companion", "getLookAheadLyrics$app", 510, "internal var lookAheadLyrics: Boolean = true"),
        place("MainActivity.kt", "MainActivity$Companion", "getLyricsBusyPauseMs$app", 518, "internal var lyricsBusyPauseMs: Long = LYRICS_BUSY_PAUSE_MS"),
        place("MainActivity.kt", "MainActivity$Companion", "getLyricsLanguageFactory$app", 599, "internal var lyricsLanguageFactory: (() -> LyricsLanguage)? "),
        place("MainActivity.kt", "MainActivity$Companion", "getLyricsMatchingDispatcher$app", 412, "internal var lyricsMatchingDispatcher: CoroutineDispatcher? "),
        place("MainActivity.kt", "MainActivity$Companion", "getMusicBrainzGapMs$app", 514, "internal var musicBrainzGapMs: Long = MusicBrainz.ASK_GAP_MS"),
        place("MainActivity.kt", "MainActivity$Companion", "getQuietPauseMs$app", 530, "internal var quietPauseMs: Long = MainViewModel.LISTEN_ALONG"),
        place("MainActivity.kt", "MainActivity$Companion", "getReportPaceMs$app", 522, "internal var reportPaceMs: Long = MainViewModel.REPORT_PACE_"),
        place("MainActivity.kt", "MainActivity$Companion", "setLyricsBusyPauseMs$app", 518, "internal var lyricsBusyPauseMs: Long = LYRICS_BUSY_PAUSE_MS"),
        place("MainViewModel.kt", "MainViewModel", "clearHistory", 5785, "historyUndoId = uiState.historyUndoId + 1"),
        place("MainViewModel.kt", "MainViewModel", "getUiState$delegate", 383, "var uiState by screen"),
        place("MainViewModel.kt", "MainViewModel", "removeHistoryEntry", 5796, "historyUndoId = uiState.historyUndoId + 1"),
        place("MainViewModel.kt", "MainViewModel$watchPlayingNow$2", "invokeSuspend", 1181, "launch { followUnnamed(source, previousUnnamed) }"),
        place("MetadataParsers.kt", "MetadataParsers", "beforeDescription", 441, "val at = spotifyPageSeparators.maxOf { page.lastIndexOf(it) "),
        place("MetadataParsers.kt", "MetadataParsers", "beforeItInJapanese", 663, 665, "val dash = artistSeparator(title).takeIf { it > 0 } ?: retur", "val artist = first.indexOfFirst(::japanese).takeIf { it > 0 "),
        place("Milkdrop.kt", "MilkdropBehind", "onVisibilityAggregated", 950, "super.onVisibilityAggregated(isVisible)"),
        place("Milkdrop.kt", "MilkdropBehind", "surfaceCreated$lambda$0", 931, "val drawing = GlThread(surface, renderer, frames = FrameSize"),
        place("Milkdrop.kt", "MilkdropKt", "milkdropTextures", 310, "context.assets.open(\"$TEXTURES/$name\").use { input -> File(dir, n"),
        place("Milkdrop.kt", "MilkdropView", "onVisibilityAggregated", 903, "super.onVisibilityAggregated(isVisible)"),
        place("Milkdrop.kt", "NativeMilkdrop", "close", 147, "nativeDestroy(instance)"),
        place("Milkdrop.kt", "NativeMilkdrop", "draw", 92, "override fun draw() = nativeDraw(instance)"),
        place("Milkdrop.kt", "NativeMilkdrop", "finish", 93, "override fun finish() = GLES20.glFinish()"),
        place("Milkdrop.kt", "NativeMilkdrop", "hear", 91, "override fun hear(samples: ByteArray, count: Int) = nativeHe"),
        place("Milkdrop.kt", "NativeMilkdrop", "open", 72, "override fun open(width: Int, height: Int) = if (loaded) sta"),
        place("Milkdrop.kt", "NativeMilkdrop", "show", 90, "override fun show(preset: String, smooth: Boolean) = nativeL"),
        place("Milkdrop.kt", "NativeMilkdrop", "size", 87, "nativeResize(instance, width, height)"),
        place("Milkdrop.kt", "NativeMilkdrop", "start", 80, 81, "instance = nativeCreate(width, height, milkdropTextures(cont", "return instance != 0L"),
        place("Milkdrop.kt", "NativeMilkdrop$Companion", "buffers", 175, "fun buffers(surface: Surface, width: Int, height: Int) = if "),
        place("Milkdrop.kt", "NativeMilkdrop$Companion", "nativeBuffers", 178, "private external fun nativeBuffers(surface: Surface, width: "),
        place("Motion.kt", "MotionKt", "fade$lambda$0", 111, "(fadeIn(Motion.fadeIn) togetherWith fadeOut(Motion.fadeOut))"),
        place("Motion.kt", "MotionKt", "flipWhen", 139, 141, "internal fun Modifier.flipWhen(open: Boolean): Modifier {", "return graphicsLayer { rotationZ = rotation }"),
        place("Motion.kt", "MotionKt", "flipWhen$lambda$0", 140, "val rotation by animateFloatAsState(if (open) 180f else 0f, "),
        place("Motion.kt", "MotionKt", "flipWhen$lambda$1$0", 141, "return graphicsLayer { rotationZ = rotation }"),
        place("Motion.kt", "MotionKt", "pressScale", 124, 131, "internal fun Modifier.pressScale(interactionSource: Interact", "return graphicsLayer {"),
        place("Motion.kt", "MotionKt", "pressScale$lambda$0", 125, "val pressed by interactionSource.collectIsPressedAsState()"),
        place("Motion.kt", "MotionKt", "pressScale$lambda$1", 126, "val scale by animateFloatAsState("),
        place("Motion.kt", "MotionKt", "pressScale$lambda$2$0", 132, 134, "scaleX = scale", "}"),
        place("Motion.kt", "MotionKt", "rise", 76, 80, "if (up) {", "(EnterTransition.None togetherWith slideOutVertically(RISE) "),
        place("Motion.kt", "MotionKt", "rise$lambda$0", 77, "slideInVertically(RISE) { height -> height } togetherWith Ex"),
        place("Motion.kt", "MotionKt", "rise$lambda$1", 80, "(EnterTransition.None togetherWith slideOutVertically(RISE) "),
        place("Motion.kt", "MotionKt", "slide", 66, "val direction = if (forward) 1 else -1"),
        place("Motion.kt", "MotionKt", "slide$lambda$0", 67, "return (slideInHorizontally(Motion.offset) { width -> direct"),
        place("Motion.kt", "MotionKt", "slide$lambda$1", 68, "(slideOutHorizontally(Motion.offset) { width -> -direction *"),
        place("Motion.kt", "MotionKt", "slideAlong", 90, "val direction = if (forward) 1 else -1"),
        place("Motion.kt", "MotionKt", "slideAlong$lambda$0", 91, "return (slideInHorizontally(RISE) { width -> direction * wid"),
        place("Motion.kt", "MotionKt", "slideAlong$lambda$1", 92, "(slideOutHorizontally(RISE) { width -> -direction * width / "),
        place("Motion.kt", "MotionKt", "slideAway", 100, "(slideInHorizontally(RISE) { width -> -width / 5 } togetherW"),
        place("Motion.kt", "MotionKt", "slideAway$lambda$0", 100, "(slideInHorizontally(RISE) { width -> -width / 5 } togetherW"),
        place("Motion.kt", "MotionKt", "slideAway$lambda$1", 100, "(slideInHorizontally(RISE) { width -> -width / 5 } togetherW"),
        place("Motion.kt", "MotionKt", "swap$lambda$0", 107, "(Motion.pop togetherWith fadeOut(Motion.fadeOut)) using Size"),
        place("NativeWhisper.kt", "NativeWhisper$Jni", "close", 33, "override fun close(whisper: NativeWhisper, handle: Long) = w"),
        place("NativeWhisper.kt", "NativeWhisper$Jni", "loadLibrary", 29, "override fun loadLibrary(name: String) = System.loadLibrary("),
        place("NativeWhisper.kt", "NativeWhisper$Jni", "open", 30, "override fun open(path: String) = nativeOpen(path)"),
        place("NativeWhisper.kt", "NativeWhisper$Jni", "words", 32, "whisper.nativeWords(handle, samples, language, threads)"),
        place("OpenSongActivity.kt", "OpenSongActivity", "onCreate", 16, "super.onCreate(savedInstanceState)"),
        place("Playback.kt", "MediaSessionPlayback", "scheduleQueueRefresh", 587, "}.filter { it > after }.minOrNull()"),
        place("PlayerScreen.kt", "PlayerScreenKt", "PlayerScreen$lambda$28", 212, "val tint by animateColorAsState("),
        place("PracticeList.kt", "ComposableSingletons$PracticeListKt", "lambda_1062934023$lambda$0", 83, "AppIcon(R.drawable.ic_school, contentDescription = null, tin"),
        place("PracticeList.kt", "PracticeListKt", "PracticeList$lambda$19", 85, "HorizontalDivider(modifier = Modifier.padding(vertical = 4.d"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Bars-kHDZbjc", 454, 455, "repeat(BARS) { index ->", "val level by beat.animateFloat(0.25f, 1f, infiniteRepeatable"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Bars_kHDZbjc$lambda$0$0$0", 455, "val level by beat.animateFloat(0.25f, 1f, infiniteRepeatable"),
        place("PracticeScreen.kt", "PracticeScreenKt", "CardFace", 276, "HorizontalDivider()"),
        place("PracticeScreen.kt", "PracticeScreenKt", "CaughtUp", 185, "Icon(painterResource(R.drawable.ic_check), contentDescriptio"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Done$lambda$0", 530, 541, "Spacer(Modifier.weight(1f))", "Spacer(Modifier.weight(1f))"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Done$lambda$1$1$0$0", 552, "AppIcon(R.drawable.ic_play, contentDescription = null, modif"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Grades$lambda$1", 296, "val dark = MaterialTheme.colorScheme.surface.luminance() < 0"),
        place("Readings.kt", "Readings", "classical", 1871, "return if (over.length > 1 && over.last() == 'れ' && after =="),
        place("Readings.kt", "Readings", "findKanji$lambda$1", 2128, "generateSequence(line.indexOf(kanji).takeIf { it >= 0 }) { l"),
        place("Readings.kt", "Readings", "isKana", 2731, "fun isKana(c: Char) = c in 'ぁ'..'ゟ' || c in '゠'..'ヿ'"),
        place("Readings.kt", "Readings", "knownToday", 833, "val token = tokens.first { at < it.position + it.surface.len"),
        place("Readings.kt", "Readings", "mixed", 1010, 1015, "while (i < ours.size && j < theirs.size) {", "while (a.last().end != b.last().end) if (a.last().end < b.la"),
        place("Readings.kt", "Readings", "modernPiece", 899, "start <= change && change < ends[i] && writtenToday(line, at"),
        place("Readings.kt", "Readings", "okurigana", 685, 688, "while (i < pieces.size && j < theirs.size) {", "while (a.last().end != b.last().end) if (a.last().end < b.la"),
        place("Readings.kt", "Readings", "said$lambda$3", 2873, "val start = if (starts[i] == 'ㄹ' && heard(ends.getOrElse(i -"),
        place("Readings.kt", "Readings", "spelled", 985, 988, "val there = spelling.getOrElse(at) { ' ' }", "kana == 'ー' && out.isNotEmpty() -> LONG[romaji(out.last().to"),
        place("Readings.kt", "Readings", "stemOfVerb", 1989, "private fun stemOfVerb(stem: Piece, next: Piece) = stem.kind"),
        place("Readings.kt", "Readings", "withGiven", 1137, 1142, "val cut = reading.end - at - (part.text.length - rest.text.l", "if (rest.text.isNotEmpty()) out += rest"),
        place("Readings.kt", "Readings", "writtenToday", 806, "return (maxOf(0, at - longest + 1)..at).any { from ->"),
        place("Readings.kt", "Readings$OldKana", "<init>", 855, "val longest = modern.maxOf { it.length }"),
        place("ReminderBell.kt", "ReminderBellKt", "ReminderBell$lambda$6", 77, 78, "AppIcon(icon, contentDescription = null, modifier = Modifier", "Spacer(Modifier.width(8.dp))"),
        place("RootShell.kt", "RootShell", "getRoot", 12, "override val root = true"),
        place("RootShell.kt", "RootShell$1", "invoke", 9, "private val fileExists: (File) -> Boolean = File::exists,"),
        place("RootShell.kt", "RootShell$2", "invoke", 10, "private val launch: (ProcessBuilder) -> Process = ProcessBui"),
        place("RootShell.kt", "RootShell$Companion", "getSU", 35, "val SU = listOf(\"/system/bin/su\", \"/system/xbin/su\", \"/sbin/"),
        place("SettingsScreen.kt", "ComposableSingletons$SettingsScreenKt", "lambda__1104828535$lambda$0", 526, "AppIcon(if (chatGpt) R.drawable.ic_translator_chatgpt else R"),
        place("SettingsScreen.kt", "ComposableSingletons$SettingsScreenKt", "lambda__754636508$lambda$0", 1187, "AppIcon(R.drawable.ic_add, contentDescription = null, modifi"),
        place("SettingsScreen.kt", "SettingsScreenKt", "ChatGptRow", 548, "if (email != null) AppIcon(R.drawable.ic_translator_chatgpt,"),
        place("SettingsScreen.kt", "SettingsScreenKt", "ChoiceRow_PfoAEA0$lambda$1$0", 1475, ") = MenuRow(label, shown, inset = inset, shownMark = mark?.l"),
        place("SettingsScreen.kt", "SettingsScreenKt", "ExactReminderRow$lambda$0$0", 252, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null"),
        place("SettingsScreen.kt", "SettingsScreenKt", "FrontendSiteRow", 490, "AppIcon(R.drawable.ic_edit, contentDescription = null, modif"),
        place("SettingsScreen.kt", "SettingsScreenKt", "LanguageMark", 535, "else AppIcon(R.drawable.ic_language, contentDescription = nu"),
        place("SettingsScreen.kt", "SettingsScreenKt", "LicensesPage$lambda$21$0", 841, "focusedKey = \"work:$closing\""),
        place("SettingsScreen.kt", "SettingsScreenKt", "LinkOwnerRow", 468, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null"),
        place("SettingsScreen.kt", "SettingsScreenKt", "ManageUsageRow", 607, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null"),
        place("SettingsScreen.kt", "SettingsScreenKt", "NoticeLink", 1000, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null"),
        place("SettingsScreen.kt", "SettingsScreenKt", "PageRow", 734, "AppIcon(R.drawable.ic_chevron_right, contentDescription = nu"),
        place("SettingsScreen.kt", "SettingsScreenKt", "PaletteRow", 1543, "val dark = MaterialTheme.colorScheme.surface.luminance() < 0"),
        place("SettingsScreen.kt", "SettingsScreenKt", "SettingsList$lambda$1", 282, 311, "Spacer(Modifier.height(16.dp))", "Spacer(Modifier.height(16.dp))"),
        place("SettingsScreen.kt", "SettingsScreenKt", "SourceSummaryRow", 1790, "DestinationIcon(item.icon, installed)"),
        place("SettingsScreen.kt", "SettingsScreenKt", "StepsRow-0vH8DBg", 695, "if (icon != null) AppIcon(icon, contentDescription = null, m"),
        place("SettingsScreen.kt", "SettingsScreenKt", "returnToLicenceRow$lambda$1", 903, "snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { i"),
        place("ShazamSignature.kt", "ShazamSignature", "peaks", 76, "if (processed >= DELAY) pickPeaks(spectra, spread, position,"),
        place("ShazamSignature.kt", "ShazamSignature", "pickPeaks", 90, "for (k in 10..1014) {"),
        place("ShizukuShell.kt", "ShizukuShell", "getRoot", 14, "override val root = false"),
        place("SongNames.kt", "SongNames", "titleWordsMatch", 889, "val (shorter, longer) = if (ours.size <= theirs.size) ours t"),
        place("SongRecognizers.kt", "RecognizeSongActivity", "onCreate", 60, "super.onCreate(savedInstanceState)"),
        place("SongRecognizers.kt", "SongRecognizer", "getPackageName", 13, "internal data class SongRecognizer(val packageName: String, "),
        place("SungTiming.kt", "SungTiming", "backed", 368, "val beside = listOfNotNull(chain.getOrNull(k - 1), chain.get"),
        place("SungTiming.kt", "SungTiming", "found", 453, "for (i in 1..n) for (j in 1..m) {"),
        place("SungTiming.kt", "SungTiming", "likeness", 589, 592, "for (i in 1..heard.length) {", "for (j in 1..written.length) {"),
        place("SungWords.kt", "SingingListener", "hear", 131, "val (file, heard) = recording.use {"),
        place("Tutoring.kt", "Tutoring", "explainSong", 123, "songExplanationJob?.cancel()")
    );

    static boolean ignore(MutationDetails mutation) {
        return matches(mutation) && PLACES.stream().anyMatch(place -> place.holds(mutation));
    }

    /** What the exclusions leave out, wherever it is: [ignore] holds it to its [PLACES]. */
    static boolean matches(MutationDetails mutation) {
        String method = mutation.getMethod();
        String change = mutation.getDescription();
        return switch (mutation.getFilename()) {
            // These are painted controls and brand marks in a drawing, not Android controls.
            // The row names, next step's ring and choice of which rows to show stay in scope.
            case "AndroidPictures.kt" -> method.equals("ControlFor") || method.equals("AndroidAppIcon") ||
                change.equals(CALL + "com/astrovm/crosstune/AndroidPicturesKt::AndroidAppIcon") ||
                change.startsWith(CALL + "com/astrovm/crosstune/ComponentsKt::AppLogo-") ||
                method.equals("PictureGap") && change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer");
            // The rings and central microphone glyph only decorate the listening status.
            case "ListeningScreen.kt" -> method.equals("Waves") || method.startsWith("Waves$lambda$") ||
                mutation.getClassName().asInternalName().endsWith("/ComposableSingletons$ListeningScreenKt") &&
                    change.startsWith(CALL + "com/astrovm/crosstune/ComponentsKt::AppIcon-");
            // The fallback tile letter's color has no effect on where links open or which frontend they use.
            case "Frontend.kt" -> method.equals("getColor");
            // Only tests omit the package lookup. MainViewModel always supplies Android's installation check.
            case "Destinations.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/DestinationStore") &&
                method.equals("_init_$lambda$1") && mutation.getId().getLocation().getMethodDesc().equals("(Ljava/lang/String;)Z") &&
                change.equals("replaced boolean return with false for com/astrovm/crosstune/DestinationStore::_init_$lambda$1");
            case "Feedback.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/Report") &&
                REPORT_UNUSED_GETTERS.contains(method) || feedbackDecoration(mutation.getClassName().asInternalName(), method, change);
            // These steps keep the same instructions and accessible controls without the decoration.
            case "FixCenter.kt" -> method.equals("emphasizeWords") ||
                method.equals("bold") && change.equals(CALL + "com/astrovm/crosstune/FixCenterKt::emphasizeWords") ||
                method.startsWith("StepButtons$lambda$") && (change.startsWith(CALL + "com/astrovm/crosstune/ComponentsKt::AppIcon-") ||
                    change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer")) ||
                method.startsWith("FloatingGuide$lambda$") && (change.startsWith(CALL + "com/astrovm/crosstune/ComponentsKt::AppLogo-") ||
                    change.startsWith(CALL + "com/astrovm/crosstune/ComponentsKt::AppIcon-")) ||
                method.startsWith("fixSteps$lambda$") && change.equals(CALL + "com/astrovm/crosstune/AndroidPicturesKt::PictureGap") ||
                // The icon beside Fix all's label only decorates words that say the same.
                method.equals("FixAll$lambda$0$1") && appIcon(change) ||
                method.equals("FixAll$lambda$0$1") && change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer") ||
                // A need's icon only pictures what its title already names, in the list and on its page.
                method.equals("NeedIcon-rAjV9yQ") && (change.equals("negated conditional") || appIcon(change) ||
                    change.equals(CALL + "com/astrovm/crosstune/ChoicesKt::PackageIcon-rAjV9yQ") ||
                    change.equals(CALL + "com/astrovm/crosstune/ComponentsKt::AppLogo-rAjV9yQ")) ||
                method.startsWith("FixStepPage$lambda$") && change.equals(CALL + "com/astrovm/crosstune/FixCenterKt::NeedIcon-rAjV9yQ");
            // The app writes the gesture's inputs and reads their fields directly. Nothing calls these getters.
            // The disappearing layer's transform only draws it while it goes away, after the gesture is decided.
            case "LayerSwipe.kt" -> method.equals("getUp") || method.equals("getDistance") || method.equals("getFlick") ||
                method.startsWith("goingAway_");
            case "GuideActivity.kt" -> change.equals(CALL + "androidx/activity/ComponentActivity::onDestroy");
            // The sign-in completion callback ignores Android's stop result. The stop request itself stays in scope.
            case "ChatGptSignInService.kt" -> ignoredSignInStopResult(mutation, method, change);
            // Only the border, the blank panel's space, and icons repeated by visible button labels.
            case "FloatingLyrics.kt" -> method.equals("controlOutline") ||
                method.equals("EmptyFloatingPanel") ||
                method.startsWith("FloatingOverApps$lambda$") && change.equals(CALL + "com/astrovm/crosstune/FloatingLyricsKt::EmptyFloatingPanel") ||
                mutation.getClassName().asInternalName().endsWith("/ComposableSingletons$FloatingLyricsKt") &&
                    change.startsWith(CALL + "com/astrovm/crosstune/ComponentsKt::AppIcon-");
            case "LyricsScreen.kt" -> lyricsDecoration(method, change) || songSwipeLook(mutation.getClassName().asInternalName(), method, change) ||
                lyricsWaitAndPlaceholders(mutation.getClassName().asInternalName(), method, change);
            // The cover's tint only colors the glow behind the player and its line of words. The cover, words and buttons stay in scope.
            case "PlayerScreen.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/PlayerScreenKt") &&
                method.startsWith("PlayerScreen$lambda$") && mutation.getId().getLocation().getMethodDesc().equals("(Landroidx/compose/runtime/State;)J") &&
                change.startsWith("replaced long return with 0 for com/astrovm/crosstune/PlayerScreenKt::PlayerScreen$lambda$");
            case "PracticeList.kt" -> practiceListDecoration(mutation, method, change);
            case "CardTypesPanel.kt" -> cardKindDecoration(mutation.getClassName().asInternalName(), method, change);
            case "PracticeScreen.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/PracticeScreenKt") && practiceDecoration(method, change);
            // These glyphs mark already-labelled settings and alerts. Their words and actions stay in scope.
            case "SettingsScreen.kt" -> LABELLED_SETTINGS_ICONS.contains(method) && appIcon(change) ||
                settingsDecoration(mutation.getClassName().asInternalName(), method, change);
            case "CrosstuneScreen.kt" -> (method.equals("NoticeStrip$lambda$0") || method.equals("ErrorCard$lambda$1")) && appIcon(change) ||
                // Loading has a progress bar and a screen reader status. The logo adds no information.
                method.equals("Handoff$lambda$0$0$1") && change.equals(CALL + "com/astrovm/crosstune/ComponentsKt::AppLogo-rAjV9yQ") ||
                mainScreenDecoration(mutation, method, change);
            // These transforms only draw transitions. The enterIn effect stays in scope because it makes new content visible.
            case "Motion.kt" -> transitionPaint(method);
            // The labelled button keeps its words and action. Do not exclude the icon that is the unlabelled button.
            case "ReminderBell.kt" -> method.startsWith("ReminderBell$lambda$") &&
                mutation.getId().getLocation().getMethodDesc().contains("Landroidx/compose/foundation/layout/RowScope;") &&
                (change.startsWith(CALL + "com/astrovm/crosstune/ComponentsKt::AppIcon-") ||
                    change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer"));
            case "MainActivity.kt" -> MAIN_LIFECYCLE.contains(change) ||
                // Android sets how our window draws behind system bars. The app's startup work is separate.
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MainActivity") &&
                    method.equals("onCreate") && mutation.getId().getLocation().getMethodDesc().equals("(Landroid/os/Bundle;)V") &&
                    change.equals(CALL + "androidx/activity/EdgeToEdge::enable$default") ||
                mutation.getClassName().asInternalName().endsWith("/MainActivity$Companion") && MAIN_TEST_ACCESSORS.contains(method);
            // Kotlin emits this helper for reflective access to the delegate. The app reads and writes the state itself.
            case "MainViewModel.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MainViewModel") &&
                method.equals("getUiState$delegate") && mutation.getId().getLocation().getMethodDesc().equals("(Lcom/astrovm/crosstune/MainViewModel;)Ljava/lang/Object;") &&
                change.equals("replaced return value with null for com/astrovm/crosstune/MainViewModel::getUiState$delegate") ||
                // The scope's block ends on its last launch, whose Job watchPlayingNow drops: it waits for the children, not the value.
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MainViewModel$watchPlayingNow$2") &&
                    method.equals("invokeSuspend") && mutation.getId().getLocation().getMethodDesc().equals("(Ljava/lang/Object;)Ljava/lang/Object;") &&
                    change.equals("replaced return value with null for com/astrovm/crosstune/MainViewModel$watchPlayingNow$2::invokeSuspend") ||
                // The undo id only has to differ from the last one for the screen to offer undo again, and a step down does too.
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MainViewModel") &&
                    (method.equals("clearHistory") && mutation.getId().getLocation().getMethodDesc().equals("()V") ||
                        method.equals("removeHistoryEntry") && mutation.getId().getLocation().getMethodDesc().equals("(Lcom/astrovm/crosstune/HistoryEntry;)V")) &&
                    change.equals("Replaced integer addition with subtraction");
            // The song is explained again only once its last explanation is over, so there's no ask left to stop.
            case "Tutoring.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/Tutoring") &&
                method.equals("explainSong") && mutation.getId().getLocation().getMethodDesc().equals("()V") &&
                change.equals(CALL + "kotlinx/coroutines/Job::cancel$default");
            // The words' window takes every touch in its own onTouchEvent, so Android is told it took one anyway. At a top of 0
            // the words are already at the top: only a drag moves them, and its end keeps where they are.
            case "FloatingLyricsService.kt" -> SERVICE_LIFECYCLE.contains(change) ||
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/FloatingLyricsService$GestureFrame") &&
                    (method.equals("dispatchTouchEvent") &&
                        change.equals("replaced boolean return with true for com/astrovm/crosstune/FloatingLyricsService$GestureFrame::dispatchTouchEvent") ||
                        method.equals("onMeasure") && change.equals("changed conditional boundary"));
            // These spacers only set the gaps between the widget's logo, name and buttons. Its words, pictures and actions stay in scope.
            case "CrosstuneWidget.kt" -> method.startsWith("WidgetContent$lambda$") && change.equals(CALL + "androidx/glance/layout/SpacerKt::Spacer");
            // A refresh ends every wait over by its time just before it schedules the next, so no deadline left equals that time.
            case "Playback.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MediaSessionPlayback") && method.equals("scheduleQueueRefresh") &&
                mutation.getId().getLocation().getMethodDesc().equals("(Ljava/util/List;Ljava/lang/Runnable;J)V") &&
                change.equals("changed conditional boundary");
            // Android's Activity callback is separate from how the song is opened, which stays in scope.
            case "OpenSongActivity.kt" -> method.equals("onCreate") && change.equals(CALL + "android/app/Activity::onCreate");
            case "RootShell.kt" -> rootShell(mutation, method, change);
            // The calls into the speech library itself. The machine that runs the tests has no such library, so each
            // test gives its own Engine; how the model is opened, used and closed around these calls stays in scope.
            case "NativeWhisper.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/NativeWhisper$Jni");
            // Shizuku never has the root flag. A true flag would choose the wrong setup path.
            case "ShizukuShell.kt" -> rootFlag(mutation, method, change, "com/astrovm/crosstune/ShizukuShell", false);
            case "SongRecognizers.kt" -> recognizerWiring(mutation, method, change);
            case "Milkdrop.kt" -> visualVisibilityWiring(mutation, method, change) || projectMCall(mutation, method, change) ||
                copyCutShort(mutation, method, change);
            // The framework's tile callback is empty. The calls that open lyrics or paste a link are tested.
            case "LyricsTileService.kt", "ClipboardTileService.kt" -> change.equals(CALL + "android/service/quicksettings/TileService::onClick");
            // At an anchor's own letter, the anchors on either side give that anchor's time; `after == 0` is checked first.
            case "BorrowedTimings.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/BorrowedTimings") &&
                method.equals("timeAt") && change.equals("changed conditional boundary");
            // Pass 0 sees one block at the window's far edge, which the next blocks always outweigh, so it never holds a peak.
            // Bin 1015 is near 7.9 kHz, above every band, so a peak there is dropped anyway.
            case "ShazamSignature.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/ShazamSignature") &&
                change.equals("changed conditional boundary") &&
                (method.equals("peaks") && mutation.getLineNumber() == 76 || method.equals("pickPeaks") && mutation.getLineNumber() == 90);
            // An app's own icon sits beside its name, which the row says. An empty saved name matches no package, so no row changes.
            case "Choices.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/ChoicesKt") &&
                (method.equals("PackageIcon-rAjV9yQ") || method.equals("appsToStop") && change.equals("changed conditional boundary"));
            // Word sets of one size that hold each other are equal, so which is called the shorter changes nothing.
            case "SongNames.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/SongNames") &&
                method.equals("titleWordsMatch") && change.equals("changed conditional boundary") && mutation.getLineNumber() == 889;
            // A chain has each line once, so two beside are never one line. With one word heard or written no two pairs line
            // up, and a line needs two, so found's loops may skip it. Words likeness compares have two letters at least.
            case "SungTiming.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/SungTiming") &&
                change.equals("changed conditional boundary") && (method.equals("backed") && mutation.getLineNumber() == 368 ||
                    method.equals("found") && mutation.getLineNumber() == 453 ||
                    method.equals("likeness") && (mutation.getLineNumber() == 589 || mutation.getLineNumber() == 592));
            // A page's title is trimmed, so a spaced dash never starts it, and of two dashes found at one place either is the last.
            // A dash or a Japanese letter at the very start leaves no song before it, which is none too.
            case "MetadataParsers.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MetadataParsers") &&
                change.equals("changed conditional boundary") && (method.equals("beforeDescription") && mutation.getLineNumber() == 441 ||
                    method.equals("beforeItInJapanese") && (mutation.getLineNumber() == 663 || mutation.getLineNumber() == 665));
            // No letters add 0.001 to 0.006 columns, as none is that narrow, so a start is never just that far past the best.
            // The offset at a letter's end is set again right after its loop. Only letters and digits are keyed, and both
            // ends of the full-width range are marks.
            case "Chords.kt" -> change.equals("changed conditional boundary") && (
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/ChordSheets") && (
                    method.equals("letterAt") && (mutation.getLineNumber() == 412 || mutation.getLineNumber() == 414) ||
                    method.equals("estimatedOffsets") && mutation.getLineNumber() == 883) ||
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/ChordSheets$Letters") &&
                    method.equals("key") && mutation.getLineNumber() == 933);
            // Both returns inside the recording's use already return null.
            case "SungWords.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/SingingListener") &&
                method.equals("hear") && change.startsWith("replaced return value with null") && mutation.getLineNumber() == 131;
            case "LyricsFinder.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/LyricsFinderKt") &&
                change.equals("changed conditional boundary") && (
                    // Code 0x7F is DEL, which is no letter, so a letter past plain ASCII is found the same from it or past it.
                    method.equals("isLostLetter") && mutation.getLineNumber() == 390 ||
                    // A spelling is a word the pattern matched, never empty, so its first letter is always there to capitalize.
                    method.equals("inCaseOf") && mutation.getLineNumber() == 405 && mutation.getId().getFirstIndex() == 184);
            case "Readings.kt" -> equivalentReadingsMutant(mutation.getClassName().asInternalName(), method, change,
                mutation.getLineNumber(), mutation.getId().getFirstIndex());
            // Equivalent mutants of the YouTube Music matcher. Each pair of lines is the line on main, then the line with
            // PR #1335's matcher, whose bodies of these methods are the same.
            case "ExactMatcher.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/ExactMatcher") &&
                equivalentMatcherMutant(method, change, mutation.getLineNumber());
            default -> false;
        };
    }

    private static boolean equivalentReadingsMutant(String owner, String method, String change, int line, int index) {
        String boundary = "changed conditional boundary";
        if (owner.equals("com/astrovm/crosstune/Readings$OldKana")) {
            // The longest word is as long whichever of two as long is kept.
            return method.equals("<init>") && change.equals(boundary) && line == 855;
        }
        if (!owner.equals("com/astrovm/crosstune/Readings")) return false;
        return switch (method) {
            // Both dictionaries' pieces cover the whole line and are walked to the same place, so neither list runs out
            // first, and two ends compared there are never equal.
            case "okurigana" -> change.equals(boundary) && (line == 685 || line == 688);
            case "mixed" -> change.equals(boundary) && (line == 1010 || line == 1015);
            // A start further back leaves no room for a spelling that reaches the kana.
            case "writtenToday" -> change.equals("Replaced integer addition with subtraction") && line == 806;
            // A changed kana never starts a word, as that is turned down above, so the word before never ends there.
            case "knownToday" -> change.equals(boundary) && line == 833;
            // These change only a word said starting with a long mark, or with a ず or じ spelled づ or ぢ, and no word is.
            case "spelled" -> change.equals(boundary) && (line == 985 && index == 57 || line == 988 && index == 110);
            // What is left after a reading's cut joins the brackets before it, written with no reading.
            // Each given reading ends a part, as the pieces are cut there, so the cut is the whole part either way: only the
            // first and last subtractions of the cut. The middle one, what is cut already, makes the cut too short.
            case "withGiven" -> change.equals(boundary) && line == 1142
                || change.equals("Replaced integer subtraction with addition") && line == 1137 && (index == 136 || index == 144);
            // A kanji found again is found past the one before, never at the start.
            case "findKanji$lambda$1" -> change.equals(boundary) && line == 2128;
            // A syllable has no syllable after the last one.
            case "said$lambda$3" -> change.equals(boundary) && line == 2873 && index == 23;
            // The first range of kana ends where the second starts, so the letter the first gains is kana already.
            case "isKana" -> change.equals(boundary) && line == 2731 && index == 8;
            // Each token starts and ends where a letter or a pair of the old spelling starts. A pair's change is at its
            // second letter, never there, and a changed ひ, ふ or へ that starts a token is turned down above.
            case "modernPiece" -> change.equals(boundary) && line == 899;
            // Kana over kanji that are only れ would be a kanji read as れ alone, and neither dictionary reads one so.
            case "classical" -> change.equals(boundary) && line == 1871;
            // No adjective in either dictionary, nor one the readings make, is a single letter.
            case "stemOfVerb" -> change.equals(boundary) && line == 1989;
            default -> false;
        };
    }

    private static final String MATCHER = "com/astrovm/crosstune/ExactMatcher::";

    private static boolean equivalentMatcherMutant(String method, String change, int line) {
        String boundary = "changed conditional boundary";
        return switch (method) {
            // U+007F is no letter, so a letter past 0x7f and one at 0x7f or past are the same letters.
            case "isTheSongInAnotherScript" -> change.equals(boundary) && (line == 2558 || line == 2407);
            // SongNames.normalize keeps only letters and digits, so U+007F is never among them.
            case "titleIn" -> change.equals(boundary) && (line == 2749 || line == 2599);
            // Of two equal offsets, either is the smallest.
            case "pickedFrom" -> change.equals(boundary) && (line == 2059 || line == 1905);
            // Java's empty set and Kotlin's are the same empty set to every caller.
            // A lone row at the primary edition is as live as it, as every row read here has a length: anotherScriptRows
            // only reads rows with one, and appleSongRow's chooseNamedRecording has already picked a lone row.
            case "equivalentAlbumReleases" -> change.equals("replaced return value with Collections.emptySet for " + MATCHER + method) && (line == 1708 || line == 1538) ||
                change.equals(boundary) && (line == 1711 || line == 1541);
            // Java's empty list and Kotlin's are the same empty list to every caller.
            case "deezerNames" -> change.equals("replaced return value with Collections.emptyList for " + MATCHER + method) && (line == 2377 || line == 2225);
            // The title is trimmed by SongNames.bareTitle first, so the word starts at 1 only after a space that isn't there.
            case "beforeTrailingWord" -> change.equals(boundary) && (line == 2125 || line == 1971);
            // Each reader of the videos this lets through checks videoNamesDifferentEdition again with the same titles.
            case "knownVideoFitsSource" -> change.equals("replaced boolean return with true for " + MATCHER + method) && (line == 1271 || line == 1111);
            default -> false;
        };
    }

    private static boolean ignoredSignInStopResult(MutationDetails mutation, String method, String change) {
        String owner = "com/astrovm/crosstune/ChatGptSignInService$Companion";
        return mutation.getClassName().asInternalName().equals(owner) && method.equals("stop") &&
            mutation.getId().getLocation().getMethodDesc().equals("(Landroid/content/Context;)Z") &&
            (change.equals("replaced boolean return with false for " + owner + "::stop") ||
                change.equals("replaced boolean return with true for " + owner + "::stop"));
    }

    private static boolean rootShell(MutationDetails mutation, String method, String change) {
        String owner = mutation.getClassName().asInternalName();
        String signature = mutation.getId().getLocation().getMethodDesc();
        // This adapter's root flag always starts true and cannot change. A false flag still matters to setup.
        if (owner.equals("com/astrovm/crosstune/RootShell")) {
            return rootFlag(mutation, method, change, owner, true);
        }
        // The real file system and the real start of su, used when a caller gives none. The machine that runs the
        // tests has no su at these paths, so each test gives its own; what ready and run make of them stays in scope.
        if (owner.equals("com/astrovm/crosstune/RootShell$1") || owner.equals("com/astrovm/crosstune/RootShell$2")) {
            return method.equals("invoke") &&
                (signature.equals("(Ljava/io/File;)Ljava/lang/Boolean;") || signature.equals("(Ljava/lang/ProcessBuilder;)Ljava/lang/Process;"));
        }
        // RootShell checks the actual paths by reading the field. No production call uses this generated getter.
        return owner.equals("com/astrovm/crosstune/RootShell$Companion") && method.equals("getSU") &&
            signature.equals("()Ljava/util/List;") && change.equals("replaced return value with Collections.emptyList for " + owner + "::getSU");
    }

    private static boolean rootFlag(MutationDetails mutation, String method, String change, String owner, boolean root) {
        return mutation.getClassName().asInternalName().equals(owner) && method.equals("getRoot") &&
            mutation.getId().getLocation().getMethodDesc().equals("()Z") &&
            change.equals("replaced boolean return with " + root + " for " + owner + "::getRoot");
    }

    private static boolean recognizerWiring(MutationDetails mutation, String method, String change) {
        String owner = mutation.getClassName().asInternalName();
        String descriptor = mutation.getId().getLocation().getMethodDesc();
        // No app code calls the package name getter. The same record's label, intent and local flag are used.
        if (owner.equals("com/astrovm/crosstune/SongRecognizer")) {
            return method.equals("getPackageName") && descriptor.equals("()Ljava/lang/String;") &&
                change.equals("replaced return value with \"\" for com/astrovm/crosstune/SongRecognizer::getPackageName");
        }
        // Android's creation callback has no recognizer logic. Starting listening and closing stay in scope.
        return owner.equals("com/astrovm/crosstune/RecognizeSongActivity") && method.equals("onCreate") &&
            descriptor.equals("(Landroid/os/Bundle;)V") && change.equals(CALL + "android/app/Activity::onCreate");
    }

    private static boolean visualVisibilityWiring(MutationDetails mutation, String method, String change) {
        if (!method.equals("onVisibilityAggregated") || !mutation.getId().getLocation().getMethodDesc().equals("(Z)V")) return false;
        // The base classes handle Android's visibility callback. The app's buffer resize and pause stay in scope.
        return switch (mutation.getClassName().asInternalName()) {
            case "com/astrovm/crosstune/MilkdropView" -> change.equals(CALL + "android/view/TextureView::onVisibilityAggregated");
            case "com/astrovm/crosstune/MilkdropBehind" -> change.equals(CALL + "android/view/SurfaceView::onVisibilityAggregated");
            default -> false;
        };
    }

    private static boolean copyCutShort(MutationDetails mutation, String method, String change) {
        // The texture file's close when a copy into it fails midway, as a full disk does on a phone. On the computer the
        // tests run on, no file the app may make fails a write once it's open: a test that can't make the file never
        // gets here, and one that can always writes it whole. The close on a copy that ends, and the asset's close
        // either way, stay in scope, and MilkdropTest sees them.
        return mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MilkdropKt") && method.equals("milkdropTextures") &&
            mutation.getLineNumber() == 310 && mutation.getFirstIndex() == 194 && change.equals(CALL + "kotlin/io/CloseableKt::closeFinally");
    }

    private static boolean projectMCall(MutationDetails mutation, String method, String change) {
        // projectM is built for phones, not for the computer the tests run on, so these calls can't run there.
        String owner = mutation.getClassName().asInternalName();
        // Whether projectM took the frames' size is its answer alone, and it's never loaded there.
        if (owner.equals("com/astrovm/crosstune/NativeMilkdrop$Companion")) {
            return method.equals("nativeBuffers") || method.equals("buffers") && change.startsWith("replaced boolean return with ") &&
                change.endsWith(" for com/astrovm/crosstune/NativeMilkdrop$Companion::buffers");
        }
        if (owner.equals("com/astrovm/crosstune/MilkdropBehind")) {
            return method.equals("surfaceCreated$lambda$0") &&
                change.startsWith("replaced boolean return with ") && change.endsWith(" for com/astrovm/crosstune/MilkdropBehind::surfaceCreated$lambda$0");
        }
        if (!owner.equals("com/astrovm/crosstune/NativeMilkdrop")) return false;
        return switch (method) {
            case "start" -> true;
            case "open" -> change.equals("replaced boolean return with false for com/astrovm/crosstune/NativeMilkdrop::open");
            case "size" -> change.equals(CALL + "com/astrovm/crosstune/NativeMilkdrop::nativeResize");
            case "hear" -> change.equals(CALL + "com/astrovm/crosstune/NativeMilkdrop::nativeHear");
            case "draw" -> change.equals(CALL + "com/astrovm/crosstune/NativeMilkdrop::nativeDraw");
            case "finish" -> change.equals(CALL + "android/opengl/GLES20::glFinish");
            case "close" -> change.equals(CALL + "com/astrovm/crosstune/NativeMilkdrop::nativeDestroy");
            case "show" -> change.equals("replaced boolean return with false for com/astrovm/crosstune/NativeMilkdrop::show") ||
                change.equals("replaced boolean return with true for com/astrovm/crosstune/NativeMilkdrop::show");
            default -> false;
        };
    }

    private static boolean lyricsDecoration(String method, String change) {
        // These effects draw fades at the edges of the words and their menus, not which words show.
        if (method.equals("fadedEdges") || method.startsWith("fadedEdges$lambda$") ||
            method.equals("fadedAtEdges") || method.startsWith("fadedAtEdges$lambda$")) return true;
        // The loading message exposes status separately from the animated placeholders.
        if (method.equals("LoadingLines") || method.startsWith("LoadingLines$lambda$")) return true;
        // These calls place blank space or draw rules. They contain no controls or content.
        if (change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer") ||
            change.equals(CALL + "androidx/compose/material3/DividerKt::HorizontalDivider-9IZ8Weo")) return true;
        // These glyphs repeat visible labels. The words, sliders, switches and actions remain in scope.
        if (LABELLED_LYRIC_ICONS.contains(method) && appIcon(change)) return true;
        // A line not sung is drawn a little shorter, and dimmed a word at a time. How bright it is and its width stay in scope.
        if (method.equals("LyricLineText$lambda$3$0") && (change.equals(CALL + "androidx/compose/ui/graphics/GraphicsLayerScope::setScaleY") ||
            change.equals(CALL + "androidx/compose/ui/graphics/GraphicsLayerScope::setCompositingStrategy-aDBOjCE"))) return true;
        // Once the line sung is picked out, a line before it is dimmed the same as one at it: there is none at it.
        if (method.equals("lineAlpha") && change.equals("changed conditional boundary")) return true;
        // The least room between chords on a row. Which chords show, over which words, stays in scope.
        if (method.equals("ChordedLine$lambda$14$0") && change.equals("Replaced float division with multiplication")) return true;
        // What drawWithCache's block returns is dropped: Compose draws what its onDrawBehind or onDrawWithContent set.
        if ((method.equals("ChordedLine$lambda$14$0") || method.equals("RubyLine_jA1GFJw$lambda$7$0")) &&
            change.equals("replaced return value with null for com/astrovm/crosstune/LyricsScreenKt::" + method)) return true;
        // The bar's tools: the microphone beating and its lit ground, a tool breathing while what it brings is on its way, and the
        // colors of a lit tool or a menu row's value. Each tool's selected state, description and action stay in scope.
        if (BAR_TOOL_LOOKS.contains(method)) return true;
        if ((method.equals("LitButton") || method.equals("BreathingButton$lambda$2") || method.equals("MenuAction$lambda$0$1")) &&
            change.equals("negated conditional")) return true;
        // The cover beside the song's name over the lines to choose. The name and the lines stay in scope.
        if (method.equals("ChooseLinesSheet$lambda$13") && change.equals(CALL + "com/astrovm/crosstune/ComponentsKt::CoverArt-942rkJo")) return true;
        // The lines' rows keep nothing of their own, as the sheet holds what's checked, so their keys change nothing.
        if ((method.equals("ChooseLinesSheet$lambda$13$0$1$0$0") || method.equals("ChooseLinesSheet$lambda$13$0$1$0$2")) &&
            change.equals("replaced return value with null for com/astrovm/crosstune/LyricsScreenKt::" + method)) return true;
        // These two color choices draw the chip. Its selected semantics and action stay in scope.
        return method.equals("layerChipPaint");
    }

    private static boolean songSwipeLook(String owner, String method, String change) {
        String screen = "com/astrovm/crosstune/LyricsScreenKt";
        String drag = screen + "$LyricsHeader$2$2$1";
        // Which way the next song slides in: the side the last went out to, or in place when it wasn't swiped.
        if (owner.equals(screen) && (method.equals("LyricsHeader$lambda$2") && (change.equals("replaced Boolean return with False for " + screen + "::" + method) ||
                change.equals("replaced Boolean return with True for " + screen + "::" + method)) ||
            method.equals("LyricsHeader$lambda$8$0") && change.equals(CALL + screen + "::LyricsHeader$lambda$3") ||
            method.equals("LyricsHeader$lambda$9$3$0") && change.equals("negated conditional"))) return true;
        if (owner.equals(screen + "$LyricsHeader$1$1") && method.equals("invokeSuspend") && change.equals(CALL + screen + "::access$LyricsHeader$lambda$3")) return true;
        // How faint the song gets as it's swiped. Where it moves, and what's skipped, stay in scope.
        if (owner.equals(screen) && method.equals("LyricsHeader$lambda$9$2$0") && (change.equals("Replaced float division with multiplication") ||
            change.equals("Replaced float subtraction with addition") || change.equals(CALL + "androidx/compose/ui/graphics/GraphicsLayerScope::setAlpha"))) return true;
        // Nothing around the song takes a sideways drag it leaves, while its own tap is already called off once the drag starts.
        return owner.equals(drag) && method.equals("invoke$lambda$3") && change.equals(CALL + "androidx/compose/ui/input/pointer/PointerInputChange::consume");
    }

    private static boolean lyricsWaitAndPlaceholders(String owner, String method, String change) {
        String screen = "com/astrovm/crosstune/LyricsScreenKt$LyricsScreen$10$1";
        // A touch or a key only has to change the count to start the tools' wait again, and one counted down changes it all the same.
        return change.equals("Replaced integer addition with subtraction") && (owner.equals(screen + "$1$1$1") && method.equals("invokeSuspend") ||
                owner.equals(screen + "$2$1") && method.equals("invoke-ZmokQxo")) ||
            // The grey lines drawn while the words load. What a screen reader is told of it stays in scope.
            owner.equals("com/astrovm/crosstune/ComposableSingletons$LyricsScreenKt") && method.equals("lambda__2089500128$lambda$0") &&
                change.equals(CALL + "com/astrovm/crosstune/LyricsScreenKt::access$LoadingLines");
    }

    private static boolean practiceListDecoration(MutationDetails mutation, String method, String change) {
        String owner = mutation.getClassName().asInternalName();
        // The glyph beside the all songs row's words, and the rule under that row. The rows and their taps stay in scope.
        return owner.equals("com/astrovm/crosstune/ComposableSingletons$PracticeListKt") && method.equals("lambda_1062934023$lambda$0") && appIcon(change) ||
            owner.equals("com/astrovm/crosstune/PracticeListKt") && method.startsWith("PracticeList$lambda$") &&
                change.equals(CALL + "androidx/compose/material3/DividerKt::HorizontalDivider-9IZ8Weo");
    }

    private static boolean mainScreenDecoration(MutationDetails mutation, String method, String change) {
        String owner = mutation.getClassName().asInternalName();
        // Stand-ins for a screen drawn without the app, as MainActivity always passes its own.
        if (owner.equals("com/astrovm/crosstune/ScreenActions")) {
            return (method.equals("_init_$lambda$37") || method.equals("_init_$lambda$39")) &&
                change.equals("replaced boolean return with true for com/astrovm/crosstune/ScreenActions::" + method);
        }
        // The glyphs beside Make a playlist, in the Recent search, beside an album's Play all and beside More. Their words stay in scope.
        if (owner.equals("com/astrovm/crosstune/ComposableSingletons$CrosstuneScreenKt")) {
            return MAIN_SCREEN_GLYPHS.contains(method) && appIcon(change);
        }
        // The glyph beside More in the picker.
        return owner.equals("com/astrovm/crosstune/CrosstuneScreenKt") && (method.equals("DestinationPicker$lambda$1") && appIcon(change) ||
            // The line across the icon of an app a song is missing from. The icon and the words that say so stay in scope.
            method.equals("ResultCard$lambda$2$2") && change.equals(CALL + "androidx/compose/foundation/layout/BoxKt::Box"));
    }

    private static boolean cardKindDecoration(String owner, String method, String change) {
        // The glyphs beside Fix reading and New kind, and the space after the first. Their words and taps stay in scope.
        return owner.equals("com/astrovm/crosstune/ComposableSingletons$CardTypesPanelKt") &&
            (method.equals("lambda__367918779$lambda$0") || method.equals("lambda_1897824761$lambda$0")) &&
            (appIcon(change) || change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer"));
    }

    private static boolean practiceDecoration(String method, String change) {
        String icon = CALL + "androidx/compose/material3/IconKt::Icon-ww6aTOc";
        // The checks beside All caught up and the count done, and the play glyph beside the song to go back to. Their words and taps stay in scope.
        return (method.equals("CaughtUp") || method.equals("Done$lambda$0")) && change.equals(icon) || method.equals("Done$lambda$1$1$0$0") && appIcon(change) ||
            // The rule between a card's sides, and the space that centers the count done.
            method.equals("CardFace") && change.equals(CALL + "androidx/compose/material3/DividerKt::HorizontalDivider-9IZ8Weo") ||
            method.equals("Done$lambda$0") && change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer") ||
            // How high each moving bar is at a moment, and one bar more. Whether the bars show at all stays in scope.
            method.equals("Bars-kHDZbjc") && (change.equals("changed conditional boundary") || change.equals("Replaced integer multiplication with division")) ||
            method.equals("Bars_kHDZbjc$lambda$0$0$0") && change.equals("replaced float return with 0.0f for com/astrovm/crosstune/PracticeScreenKt::Bars_kHDZbjc$lambda$0$0$0") ||
            // No theme's surface is exactly halfway between dark and light, so dark or light there are both right.
            method.equals("Grades$lambda$1") && change.equals("changed conditional boundary");
    }

    private static boolean appIcon(String change) {
        return change.startsWith(CALL + "com/astrovm/crosstune/ComponentsKt::AppIcon-");
    }

    private static boolean feedbackDecoration(String owner, String method, String change) {
        // These are the unlabelled dialog icon and the decoration beside Send, not a title, status or action.
        return owner.equals("com/astrovm/crosstune/ComposableSingletons$FeedbackKt") &&
            method.equals("lambda__799765584$lambda$0") && appIcon(change) ||
            owner.equals("com/astrovm/crosstune/FeedbackKt") && method.equals("SendDialog$lambda$2$1") &&
                (appIcon(change) || change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer"));
    }

    private static boolean settingsDecoration(String owner, String method, String change) {
        String file = "com/astrovm/crosstune/SettingsScreenKt::";
        // Blank space between the list's groups, and glyphs beside a name or label that says the same.
        return method.equals("SettingsList$lambda$1") && change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer") ||
            method.equals("SourceSummaryRow") && change.startsWith(CALL + "com/astrovm/crosstune/CrosstuneScreenKt::DestinationIcon-") ||
            owner.endsWith("/ComposableSingletons$SettingsScreenKt") &&
                (method.equals("lambda__754636508$lambda$0") || method.equals("lambda__1104828535$lambda$0")) && appIcon(change) ||
            // Compose's own record of which arguments changed. The menu's choices and picks stay in scope.
            method.equals("ChoiceRow_PfoAEA0$lambda$1$0") && (change.equals("Replaced bitwise AND with OR") ||
                change.equals("Replaced bitwise OR with AND") || change.equals("Replaced Shift Right with Shift Left")) ||
            // No surface is exactly half bright, so < and <= pick the same look.
            method.equals("PaletteRow") && change.equals("changed conditional boundary") ||
            // scrollToItem has measured the list before the flow first looks, so the row is already in it.
            method.equals("returnToLicenceRow$lambda$1") && change.equals("replaced boolean return with true for " + file + "returnToLicenceRow$lambda$1") ||
            // The row then takes focus, which records the same key. Back and the page made again read it the same way.
            method.equals("LicensesPage$lambda$21$0") && change.equals(CALL + file + "LicensesPage$lambda$5");
    }

    private static boolean transitionPaint(String method) {
        String root = method.split("\\$", 2)[0];
        return switch (root) {
            case "slide", "rise", "slideAlong", "slideAway", "swap", "fade", "pressScale", "flipWhen" -> true;
            default -> false;
        };
    }
}
