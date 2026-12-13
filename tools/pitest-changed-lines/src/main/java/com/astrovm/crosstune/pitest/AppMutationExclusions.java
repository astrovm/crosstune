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
        "lambda_456252034$lambda$0", "lambda__2130154271$lambda$0", "lambda__157414285$lambda$0",
        // The translation chip's glyph, over its label.
        "lambda__2020745791$lambda$0");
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
     * [to], which start with the code [first] and end with [last], and whose text, every line of it, has the SHA-256
     * starting [hash]. Kotlin names lambdas and Compose's singletons by number and hash, so an edit above can give a name
     * to other code: the lines keep a rule to the code it was written for. ExcludedLinesTest fails when a rule matches a
     * mutant of the app outside them, when any of their text changes, and when what they leave out is other than
     * excluded-mutants.tsv lists, so code added inside a place is never left out unseen.
     */
    record Place(String file, String owner, String method, int from, int to, String first, String last, String hash) {
        boolean holds(MutationDetails mutation) {
            int line = mutation.getLineNumber();
            return mutation.getFilename().equals(file) && mutation.getClassName().asInternalName().equals(APP + owner) &&
                mutation.getMethod().equals(method) && from <= line && line <= to;
        }
    }

    private static final String APP = "com/astrovm/crosstune/";

    private static Place place(String file, String owner, String method, int line, String code, String hash) {
        return new Place(file, owner, method, line, line, code, code, hash);
    }

    private static Place place(String file, String owner, String method, int from, int to, String first, String last, String hash) {
        return new Place(file, owner, method, from, to, first, last, hash);
    }

    /** Each method and lines an exclusion is for, made from the mutants it leaves out of the app as built. */
    static final List<Place> PLACES = List.of(
        place("AndroidPictures.kt", "AndroidPicturesKt", "AndroidAppIcon", 170, 174, "internal fun AndroidAppIcon() {", "}", "055ab206e2fa"),
        place("AndroidPictures.kt", "AndroidPicturesKt", "ControlFor", 113, 132, "private fun ControlFor(control: Control) {", "}", "554ee7a14a50"),
        place("AndroidPictures.kt", "AndroidPicturesKt", "PictureGap", 290, "internal fun PictureGap() = Spacer(Modifier.size(10.dp))", "3f4d6ae44562"),
        place("AndroidPictures.kt", "ComposableSingletons$AndroidPicturesKt", "lambda_1444673093$lambda$0", 224, "AndroidRow(stringResource(R.string.app_name), Control.SWITCH", "9f9923f0925a"),
        place("AndroidPictures.kt", "ComposableSingletons$AndroidPicturesKt", "lambda__1093355589$lambda$0", 172, "Box(contentAlignment = Alignment.Center) { AppLogo(size = 20", "7e23ff3a2ca4"),
        place("AndroidPictures.kt", "ComposableSingletons$AndroidPicturesKt", "lambda__1704756082$lambda$0", 277, "leading = { AndroidAppIcon() }", "8b007b019ac9"),
        place("BorrowedTimings.kt", "BorrowedTimings", "timeAt", 110, 113, "val after = anchors.indexOfFirst { it.first > at }", "after < 0 -> (lastTime + (at - lastAt) * perLetter).toLong()", "377194ee4b69"),
        place("CardTypesPanel.kt", "ComposableSingletons$CardTypesPanelKt", "lambda__1103628281$lambda$0", 156, "Box(Modifier.size(40.dp), contentAlignment = Alignment.Cente", "e71a9802bfff"),
        place("CardTypesPanel.kt", "ComposableSingletons$CardTypesPanelKt", "lambda__1685599661$lambda$0", 146, 147, "AppIcon(R.drawable.ic_edit, contentDescription = null, modif", "Spacer(Modifier.width(8.dp))", "79c26755ff03"),
        place("ChatGptSignInService.kt", "ChatGptSignInService$Companion", "stop", 39, "fun stop(context: Context) = context.stopService(Intent(cont", "4e7587410019"),
        place("Choices.kt", "ChoicesKt", "PackageIcon-rAjV9yQ", 53, 59, "internal fun PackageIcon(packageName: String, size: Dp = 32.", "}", "81d44c90d973"),
        place("Choices.kt", "ChoicesKt", "appsToStop", 72, "val known = seen.split(',').filter { it.isNotEmpty() }", "3b060e8b48d1"),
        place("Chords.kt", "ChordSheets", "estimatedOffsets", 883, "for (at in start + 1 until end) offsets[at] = offsets[start]", "86ed35008675"),
        place("Chords.kt", "ChordSheets", "letterAt", 412, 414, "val nearer = distance < bestDistance - JTOTAL_TIE_DISTANCE", "if (nearer || (tied && start > bestStart + JTOTAL_TIE_DISTAN", "02ecc0e686d2"),
        place("Chords.kt", "ChordSheets$Letters", "key", 933, "val plain = if (letter in '！'..'～') letter - 0xFEE0 else let", "6fc981bec7f8"),
        place("ClipboardTileService.kt", "ClipboardTileService", "onClick", 19, "super.onClick()", "0cb1f1d49072"),
        place("CrosstuneScreen.kt", "ComposableSingletons$CrosstuneScreenKt", "lambda_1205451222$lambda$0", 2627, "AppIcon(R.drawable.ic_play, contentDescription = null, modif", "49395f6a016f"),
        place("CrosstuneScreen.kt", "ComposableSingletons$CrosstuneScreenKt", "lambda_603765026$lambda$0", 1716, "AppIcon(R.drawable.ic_queue_music, contentDescription = null", "60223f21cd85"),
        place("CrosstuneScreen.kt", "ComposableSingletons$CrosstuneScreenKt", "lambda__1712586204$lambda$0", 2715, "leadingIcon = { Box(Modifier.size(32.dp), contentAlignment =", "8029f0bd81e5"),
        place("CrosstuneScreen.kt", "ComposableSingletons$CrosstuneScreenKt", "lambda__521640490$lambda$0", 2466, "leadingIcon = { AppIcon(R.drawable.ic_search, contentDescrip", "8ac88ee9f4a0"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "DestinationPicker$lambda$1", 2796, "Box(Modifier.size(32.dp), contentAlignment = Alignment.Cente", "c5a37278832b"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "ErrorCard$lambda$1", 1788, "AppIcon(R.drawable.ic_error, contentDescription = null, modi", "7a80dacbfa4c"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "Handoff$lambda$0$0$1", 1439, "AppLogo(size = 64.dp)", "bec43148a84a"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "NoticeStrip$lambda$0", 1492, "AppIcon(R.drawable.ic_info, contentDescription = null, modif", "b902f27b39b3"),
        place("CrosstuneScreen.kt", "CrosstuneScreenKt", "ResultMissingBanner$lambda$0", 1979, "Box(", "3b60ef5c0eae"),
        place("CrosstuneScreen.kt", "ScreenActions", "_init_$lambda$37", 260, "val onAddCustom: (String, String) -> Boolean = { _, _ -> fal", "47499b9ded38"),
        place("CrosstuneScreen.kt", "ScreenActions", "_init_$lambda$39", 262, "val onFrontendInstanceChange: (Frontend, String) -> Boolean ", "f9f239a99d90"),
        place("CrosstuneWidget.kt", "CrosstuneWidgetKt", "WidgetContent$lambda$0$0", 310, "Spacer(GlanceModifier.width(10.dp))", "59cfdb06984c"),
        place("CrosstuneWidget.kt", "CrosstuneWidgetKt", "WidgetContent$lambda$0$1$0", 340, 348, "Spacer(GlanceModifier.width(6.dp))", "Spacer(GlanceModifier.width(6.dp))", "56364e69ce0d"),
        place("CrosstuneWidget.kt", "CrosstuneWidgetKt", "WidgetContent$lambda$0$1$0$0", 323, "Spacer(GlanceModifier.width(10.dp))", "7327ce4842a0"),
        place("Destinations.kt", "DestinationStore", "_init_$lambda$1", 89, "private val isInstalled: (String) -> Boolean = { true }", "b9debf6c6cf1"),
        place("ExactMatcher.kt", "ExactMatcher", "beforeTrailingWord", 2726, "if (start < 1 || !isPatternSpace(this[start - 1]) || !endsWi", "7644b9f900ca"),
        place("ExactMatcher.kt", "ExactMatcher", "deezerNames", 3013, "val artistId = deezerArtistId(first) ?: return emptyList()", "8459e35a3ae5"),
        place("ExactMatcher.kt", "ExactMatcher", "deezerSongRow", 2235, "val credited = maxOf(eligible.minOfOrNull { SongNames.artist", "0e05299756a3"),
        place("ExactMatcher.kt", "ExactMatcher", "equivalentAlbumReleases", 2303, 2306, "if (live || !names.appleFound) return emptySet()", "if (primary != null && group.size > 1) {", "0def2fb07959"),
        place("ExactMatcher.kt", "ExactMatcher", "anotherScriptSong", 3261, "if (row.name.none { it.isLetter() && it.code > 0x7f }) retur", "e61c493eb8e2"),
        place("ExactMatcher.kt", "ExactMatcher", "knownVideoFitsSource", 1864, "if (videoNamesDifferentEdition(row.name, names)) return fals", "3decf0d8e206"),
        place("ExactMatcher.kt", "ExactMatcher", "pickedFrom", 2661, "val off = row.lengthMs?.let { length -> search.names.lengths", "12178e5a0917"),
        place("ExactMatcher.kt", "ExactMatcher", "titleIn", 3475, "letters.any { it.code > 0x7f } -> letters in SongNames.norma", "3a91acb7472c"),
        place("ExactMatcher.kt", "ExactMatcher", "withoutLatinCredit", 3324, 3327, "if (open < 1 || !title.endsWith(')')) return title", "if (')' in credit) return title", "d1fb5e6de38c"),
        place("Feedback.kt", "ComposableSingletons$FeedbackKt", "lambda_1839583395$lambda$0", 410, "icon = { AppIcon(R.drawable.ic_feedback, contentDescription ", "272452b6a07a"),
        place("Feedback.kt", "FeedbackKt", "SendDialog$lambda$2$1", 534, 535, "else AppIcon(R.drawable.ic_send, contentDescription = null, ", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))", "6c4be8956ddf"),
        place("Feedback.kt", "Report", "getComment", 81, "val comment: String = \"\",", "836aaa691467"),
        place("Feedback.kt", "Report", "getLengthMs", 83, "val lengthMs: Long? = null,", "578bac993950"),
        place("Feedback.kt", "Report", "getProblem", 85, "val problem: SongProblem? = null,", "e43b004da496"),
        place("Feedback.kt", "Report", "getSong", 76, "val song: MusicMetadata? = null,", "309c5385d59e"),
        place("Feedback.kt", "Report", "getSung", 82, "val sung: Boolean = false,", "76726e18deb8"),
        place("Feedback.kt", "Report", "getSynced", 78, "val synced: Boolean = false,", "143604a4d4e1"),
        place("Feedback.kt", "Report", "getTimed", 77, "val timed: Boolean = false,", "a8cde30a0575"),
        place("Feedback.kt", "Report", "getTiming", 84, "val timing: List<HandTiming> = emptyList(),", "e36e22cde488"),
        place("Feedback.kt", "Report", "getVersion", 75, "val version: String,", "477f4fb0b2a2"),
        place("FixCenter.kt", "FixCenterKt", "FixAll$lambda$0$1", 502, 504, "AppIcon(icon, contentDescription = null, modifier = Modifier", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))", "9749588eabc4"),
        place("FixCenter.kt", "FixCenterKt", "FixStepPage$lambda$5$1$0$0$1", 679, "NeedIcon(shown)", "79f33c2f3ffd"),
        place("FixCenter.kt", "FixCenterKt", "FloatingGuide$lambda$0", 956, 962, "AppIcon(R.drawable.ic_check, contentDescription = null, tint", "AppLogo(size = 18.dp)", "a559890fe7db"),
        place("FixCenter.kt", "FixCenterKt", "NeedIcon-rAjV9yQ", 598, 602, "PackageIcon(need.app.packageName, size)", "AppIcon(need.icon(), contentDescription = null, tint = Mater", "c37d2efbcaa3"),
        place("FixCenter.kt", "FixCenterKt", "StepButtons$lambda$0$1", 732, 733, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))", "c0e62d2c0caa"),
        place("FixCenter.kt", "FixCenterKt", "bold", 761, "emphasizeWords(text, words)", "47b5f8c31910"),
        place("FixCenter.kt", "FixCenterKt", "emphasizeWords", 769, "if (at >= 0) addStyle(SpanStyle(fontWeight = FontWeight.Semi", "6773e20bff0f"),
        place("FixCenter.kt", "FixCenterKt", "followSteps$lambda$1", 831, "PictureGap()", "2c9ee1fc9290"),
        place("FixCenter.kt", "FixCenterKt", "followSteps$lambda$2", 841, "PictureGap()", "2c9ee1fc9290"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda_1975554855$lambda$0", 307, "IconButton(onClick = onSettings) { AppIcon(R.drawable.ic_tun", "2ed7d167bb81"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda_21004624$lambda$0", 308, "IconButton(onClick = actions.onClose) { AppIcon(R.drawable.i", "9bd5ed4ff41c"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda_750546797$lambda$0", 362, "AppIcon(R.drawable.ic_lock, contentDescription = null)", "4d23b7e8b22e"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda__1239393033$lambda$0", 372, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null", "4fb0267512d9"),
        place("FloatingLyrics.kt", "ComposableSingletons$FloatingLyricsKt", "lambda__1490515018$lambda$0", 346, 348, "AppIcon(R.drawable.ic_translate, contentDescription = null)", "AppIcon(R.drawable.ic_chevron_right, contentDescription = nu", "7d70fdbfcd9f"),
        place("FloatingLyrics.kt", "FloatingLyricsKt", "EmptyFloatingPanel", 265, "private fun EmptyFloatingPanel() = Box(Modifier.fillMaxWidth", "3c7d3a427476"),
        place("FloatingLyrics.kt", "FloatingLyricsKt", "FloatingOverApps$lambda$3$2", 246, "FloatingPanel.NONE -> EmptyFloatingPanel()", "d587c6d1efc1"),
        place("FloatingLyrics.kt", "FloatingLyricsKt", "controlOutline", 270, "if (controls) border(2.dp, MaterialTheme.colorScheme.primary", "6c14e7c8db97"),
        place("FloatingLyricsService.kt", "FloatingLyricsService", "onConfigurationChanged", 262, "super.onConfigurationChanged(newConfig)", "dc322643b4c7"),
        place("FloatingLyricsService.kt", "FloatingLyricsService", "onCreate", 175, "super.onCreate()", "58ff30838b54"),
        place("FloatingLyricsService.kt", "FloatingLyricsService", "onDestroy", 592, "super.onDestroy()", "6d1be117b1b4"),
        place("FloatingLyricsService.kt", "FloatingLyricsService$GestureFrame", "dispatchTouchEvent", 449, 451, "if (event.actionMasked != MotionEvent.ACTION_OUTSIDE) return", "return true", "6f1e9f074e94"),
        place("FloatingLyricsService.kt", "FloatingLyricsService$GestureFrame", "onMeasure", 511, "val left = host.state.floating.top.takeIf { it >= 0 } ?: par", "2b7fba44d8d6"),
        place("Frontend.kt", "Frontend", "getColor", 18, "val color: Long? = null", "a2866fc26b1a"),
        place("GuideActivity.kt", "GuideActivity", "onDestroy", 116, "super.onDestroy()", "6d1be117b1b4"),
        place("LayerSwipe.kt", "LayerSwipe", "getDistance", 61, "var distance = 1f", "b20b6bc54111"),
        place("LayerSwipe.kt", "LayerSwipe", "getFlick", 62, "var flick = 1f", "9463f5d46681"),
        place("LayerSwipe.kt", "LayerSwipe", "getUp", 56, "var up: Layer? = null", "ab128280da4e"),
        place("LayerSwipe.kt", "LayerSwipeKt", "goingAway_L8ZKh_E$lambda$0", 246, 250, "alpha = 1f - gone", "}", "b775cee164bc"),
        place("ListeningScreen.kt", "ComposableSingletons$ListeningScreenKt", "lambda_318421735$lambda$0", 84, "AppIcon(R.drawable.ic_recognize, contentDescription = null, ", "9b808b77fe21"),
        place("ListeningScreen.kt", "ListeningScreenKt", "Waves", 57, 88, "private fun Waves() {", "}", "2120a6ceb422"),
        place("ListeningScreen.kt", "ListeningScreenKt", "Waves$lambda$1$0", 77, 79, "drawCircle(color.copy(alpha = 0.3f * (1 - grown)), radius = ", "},", "a2dcc0e73ae1"),
        place("LyricsFinder.kt", "LyricsFinderKt", "inCaseOf", 563, "written.first().isUpperCase() -> replaceFirstChar(Char::uppe", "a5bc277de6ff"),
        place("LyricsFinder.kt", "LyricsFinderKt", "isLostLetter", 548, "letter.code > 0x7F && letter.isLetter() && Character.Unicode", "5728dc484129"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda__2020745791$lambda$0", 1479, "AppIcon(R.drawable.ic_translate, contentDescription = null, ", "070d44032e96"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda__157414285$lambda$0", 1309, 1310, "AppIcon(R.drawable.ic_download, contentDescription = null, m", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))", "dc39e185ba16"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda__2089500128$lambda$0", 529, "LyricsMessage(Modifier.semantics { contentDescription = load", "ac16c7d9ea57"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda__2130154271$lambda$0", 1263, 1264, "AppIcon(R.drawable.ic_check, contentDescription = null, modi", "Spacer(Modifier.size(ButtonDefaults.IconSpacing))", "919b973ddae5"),
        place("LyricsScreen.kt", "ComposableSingletons$LyricsScreenKt", "lambda_456252034$lambda$0", 3776, "AppIcon(R.drawable.ic_queue_music, contentDescription = null", "729a5b909474"),
        place("LyricsScreen.kt", "LyricsScreenKt", "BreathingButton$lambda$0", 2128, "val breath by transition.animateFloat(1f, 0.35f, infiniteRep", "c3ef9e2795db"),
        place("LyricsScreen.kt", "LyricsScreenKt", "BreathingButton$lambda$2$0$0$0", 2131, "Icon(painterResource(icon), contentDescription = stringResou", "d3be53198c32"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ChooseLinesSheet$lambda$17$0$1$0$0", 1787, "items(lines, key = { \"line|${it.text}\" }) { line ->", "225758778e56"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ChooseLinesSheet$lambda$17$0$1$0$2", 1807, "items(others, key = { \"kept|${it.text}|${it.line}\" }) { save", "9d179e8c41a5"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ChordedLine$lambda$14$0", 2965, 2973, "val places = layout?.let { chordPlaces(chords.over, labels.m", "}", "87c68657a311"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LineAction$lambda$1", 3566, "leadingIcon = { AppIcon(icon, contentDescription = null, mod", "faa9939688da"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ListenAlongButton$lambda$1", 2103, "val background by animateColorAsState(if (listening) Materia", "87c936f58f4b"),
        place("LyricsScreen.kt", "LyricsScreenKt", "ListenAlongButton$lambda$3$0", 2108, 2111, "val beat = if (listening) pulse else 1f", "}", "3e2c95fdc139"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LitButton$lambda$0", 2152, "val background by animateColorAsState(if (on) MaterialTheme.", "a6b3318ec55d"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LitButton$lambda$1", 2153, "val tint by animateColorAsState(if (on) MaterialTheme.colorS", "cfb9654fee95"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LoadingLines", 2286, 2300, "private fun LoadingLines() {", "}", "7e5bfa404441"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LoadingLines$lambda$0", 2288, "val breath by transition.animateFloat(0.25f, 0.6f, infiniteR", "f65edd216754"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LyricLineText$lambda$4$0", 2684, 2687, "scaleY = scale", "compositingStrategy = CompositingStrategy.ModulateAlpha", "4f51afa36615"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LyricsHeader$lambda$2", 737, "var skippedNext by remember { mutableStateOf<Boolean?>(null)", "c86b40d75b2d"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LyricsHeader$lambda$8$0", 751, "skippedNext = next", "ed1c48309354"),
        place("LyricsScreen.kt", "LyricsScreenKt", "LyricsHeader$lambda$9$2$0", 813, "alpha = 1f - (abs(swiped.value) / size.width).coerceIn(0f, 1", "c9193817e17d"),
        place("LyricsScreen.kt", "LyricsScreenKt", "MenuAction", 2248, "AppIcon(icon, contentDescription = null, modifier = Modifier", "66b97905e439"),
        place("LyricsScreen.kt", "LyricsScreenKt", "MenuSwitch", 2270, "if (icon != null) AppIcon(icon, contentDescription = null, m", "cd5af5e86248"),
        place("LyricsScreen.kt", "LyricsScreenKt", "RubyLine_jA1GFJw$lambda$7$0", 3093, "}", "0bf0a088a649"),
        place("LyricsScreen.kt", "LyricsScreenKt", "SingingModelOffer$lambda$6", 1297, "Spacer(Modifier.width(12.dp))", "385c240ebdc8"),
        place("LyricsScreen.kt", "LyricsScreenKt", "SizeSlider", 1676, "AppIcon(icon, contentDescription = null, modifier = Modifier", "8e91be6ebc3d"),
        place("LyricsScreen.kt", "LyricsScreenKt", "SongsNamed", 4034, "AppIcon(R.drawable.ic_music_note, contentDescription = null,", "4c6d7d7f0573"),
        place("LyricsScreen.kt", "LyricsScreenKt", "StudyMenu$lambda$1", 1724, "HorizontalDivider(Modifier.padding(vertical = 4.dp))", "95e3581ce781"),
        place("LyricsScreen.kt", "LyricsScreenKt", "VisualsMenu$lambda$1", 2175, 2204, "HorizontalDivider(Modifier.padding(vertical = 4.dp))", "HorizontalDivider(Modifier.padding(vertical = 4.dp))", "6d656a2bbbd7"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedAtEdges", 1359, "}", "d10b36aa74a5"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedAtEdges$lambda$0", 1354, 1359, "val item = info.visibleItemsInfo.firstOrNull { it.index == i", "}", "7cbcb4735010"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedEdges", 1339, "}", "d10b36aa74a5"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedEdges$lambda$0", 1334, "private fun Modifier.fadedEdges(): Modifier = graphicsLayer ", "b19b3a605293"),
        place("LyricsScreen.kt", "LyricsScreenKt", "fadedEdges$lambda$1", 1335, 1339, "drawContent()", "}", "b0ad8c80d8b6"),
        place("LyricsScreen.kt", "LyricsScreenKt", "lineAlpha", 2741, "place < 0 -> 0.4f", "801caa5f4ac1"),
        place("LyricsScreen.kt", "LyricsScreenKt$LyricsHeader$1$1", "invokeSuspend", 741, "skippedNext = null", "ad3acaa67fd5"),
        place("LyricsScreen.kt", "LyricsScreenKt$LyricsHeader$2$2$1", "invoke$lambda$3", 803, "change.consume()", "69b4ec2b4702"),
        place("LyricsScreen.kt", "LyricsScreenKt$LyricsScreen$12$1$2$1$1", "invokeSuspend", 452, "if (awaitPointerEvent(PointerEventPass.Initial).changes.any ", "450f37caec30"),
        place("LyricsScreen.kt", "LyricsScreenKt$LyricsScreen$12$1$3$1", "invoke-ZmokQxo", 458, "touches++", "ab105ecdb502"),
        place("LyricsTileService.kt", "LyricsTileService", "onClick", 17, "super.onClick()", "0cb1f1d49072"),
        place("MainActivity.kt", "MainActivity", "onCreate", 702, "enableEdgeToEdge()", "38726d145d08"),
        place("MainActivity.kt", "MainActivity", "onDestroy", 1252, "super.onDestroy()", "6d1be117b1b4"),
        place("MainActivity.kt", "MainActivity", "onNewIntent", 1294, "super.onNewIntent(intent)", "72079d03ba24"),
        place("MainActivity.kt", "MainActivity", "onUserInteraction", 1449, "super.onUserInteraction()", "b8c822525bac"),
        place("MainActivity.kt", "MainActivity", "onWindowFocusChanged", 1342, "super.onWindowFocusChanged(hasFocus)", "71b156f9299a"),
        place("MainActivity.kt", "MainActivity$Companion", "getHearingFactory$app", 594, "internal var hearingFactory: (() -> SongHearing)? = null", "b50ef50cddbf"),
        place("MainActivity.kt", "MainActivity$Companion", "getListenAlongPauseMs$app", 578, "internal var listenAlongPauseMs: Long = MainViewModel.LISTEN", "be26870641f6"),
        place("MainActivity.kt", "MainActivity$Companion", "getLookAheadLyrics$app", 562, "internal var lookAheadLyrics: Boolean = true", "1d71d7b0074f"),
        place("MainActivity.kt", "MainActivity$Companion", "getLyricsBusyPauseMs$app", 570, "internal var lyricsBusyPauseMs: Long = LYRICS_BUSY_PAUSE_MS", "b5266f46ab10"),
        place("MainActivity.kt", "MainActivity$Companion", "getLyricsLanguageFactory$app", 681, "internal var lyricsLanguageFactory: (() -> LyricsLanguage)? ", "01123d4f9101"),
        place("MainActivity.kt", "MainActivity$Companion", "getLyricsMatchingDispatcher$app", 444, "internal var lyricsMatchingDispatcher: CoroutineDispatcher? ", "edc6466a6948"),
        place("MainActivity.kt", "MainActivity$Companion", "getMusicBrainzGapMs$app", 566, "internal var musicBrainzGapMs: Long = MusicBrainz.ASK_GAP_MS", "0825f237e0ad"),
        place("MainActivity.kt", "MainActivity$Companion", "getQuietPauseMs$app", 582, "internal var quietPauseMs: Long = MainViewModel.LISTEN_ALONG", "33c37af0efd9"),
        place("MainActivity.kt", "MainActivity$Companion", "getReportPaceMs$app", 574, "internal var reportPaceMs: Long = MainViewModel.REPORT_PACE_", "0e5f0e42b502"),
        place("MainActivity.kt", "MainActivity$Companion", "setLyricsBusyPauseMs$app", 570, "internal var lyricsBusyPauseMs: Long = LYRICS_BUSY_PAUSE_MS", "b5266f46ab10"),
        place("MainViewModel.kt", "MainViewModel", "getUiState$delegate", 373, "var uiState by screen", "8520981b0128"),
        place("MainViewModel.kt", "MainViewModel$watchPlayingNow$2", "invokeSuspend", 1243, "launch { followUnnamed(source, previousUnnamed) }", "ef5dd26ba560"),
        place("MetadataParsers.kt", "MetadataParsers", "beforeDescription", 517, "val at = spotifyPageSeparators.maxOf { page.lastIndexOf(it) ", "7deb40d22b42"),
        place("MetadataParsers.kt", "MetadataParsers", "beforeItInJapanese", 744, 746, "val dash = artistSeparator(title).takeIf { it > 0 } ?: retur", "val artist = first.indexOfFirst(::japanese).takeIf { it > 0 ", "c2567293ade3"),
        place("Milkdrop.kt", "MilkdropBehind", "onVisibilityAggregated", 950, "super.onVisibilityAggregated(isVisible)", "e98483c5e9ee"),
        place("Milkdrop.kt", "MilkdropBehind", "surfaceCreated$lambda$0", 931, "val drawing = GlThread(surface, renderer, frames = FrameSize", "9f3672d5b12d"),
        place("Milkdrop.kt", "MilkdropView", "onVisibilityAggregated", 903, "super.onVisibilityAggregated(isVisible)", "e98483c5e9ee"),
        place("Milkdrop.kt", "NativeMilkdrop", "close", 147, "nativeDestroy(instance)", "bacf416ad621"),
        place("Milkdrop.kt", "NativeMilkdrop", "draw", 92, "override fun draw() = nativeDraw(instance)", "26371afd233b"),
        place("Milkdrop.kt", "NativeMilkdrop", "finish", 93, "override fun finish() = GLES20.glFinish()", "f2af294b726a"),
        place("Milkdrop.kt", "NativeMilkdrop", "hear", 91, "override fun hear(samples: ByteArray, count: Int) = nativeHe", "c54e267501f6"),
        place("Milkdrop.kt", "NativeMilkdrop", "open", 72, "override fun open(width: Int, height: Int) = if (loaded) sta", "ca23d0b33706"),
        place("Milkdrop.kt", "NativeMilkdrop", "show", 90, "override fun show(preset: String, smooth: Boolean) = nativeL", "be9e66e69e23"),
        place("Milkdrop.kt", "NativeMilkdrop", "size", 87, "nativeResize(instance, width, height)", "c8284f1372b6"),
        place("Milkdrop.kt", "NativeMilkdrop", "start", 80, 81, "instance = nativeCreate(width, height, milkdropTextures(cont", "return instance != 0L", "40a9cd35447b"),
        place("Milkdrop.kt", "NativeMilkdrop$Companion", "buffers", 175, "fun buffers(surface: Surface, width: Int, height: Int) = if ", "85fc8d9db72f"),
        place("Milkdrop.kt", "NativeMilkdrop$Companion", "nativeBuffers", 178, "private external fun nativeBuffers(surface: Surface, width: ", "fdc2a3da95af"),
        place("Motion.kt", "MotionKt", "fade$lambda$0", 111, "(fadeIn(Motion.fadeIn) togetherWith fadeOut(Motion.fadeOut))", "77f22a4c5d0d"),
        place("Motion.kt", "MotionKt", "flipWhen", 139, 141, "internal fun Modifier.flipWhen(open: Boolean): Modifier {", "return graphicsLayer { rotationZ = rotation }", "b1cefe24217d"),
        place("Motion.kt", "MotionKt", "flipWhen$lambda$0", 140, "val rotation by animateFloatAsState(if (open) 180f else 0f, ", "401c496998a2"),
        place("Motion.kt", "MotionKt", "flipWhen$lambda$1$0", 141, "return graphicsLayer { rotationZ = rotation }", "40eea617cc88"),
        place("Motion.kt", "MotionKt", "pressScale", 124, 131, "internal fun Modifier.pressScale(interactionSource: Interact", "return graphicsLayer {", "d2d21a9ca8e1"),
        place("Motion.kt", "MotionKt", "pressScale$lambda$0", 125, "val pressed by interactionSource.collectIsPressedAsState()", "c36c2f94f876"),
        place("Motion.kt", "MotionKt", "pressScale$lambda$1", 126, "val scale by animateFloatAsState(", "a7dcc711dd82"),
        place("Motion.kt", "MotionKt", "pressScale$lambda$2$0", 132, 134, "scaleX = scale", "}", "456f3abcf763"),
        place("Motion.kt", "MotionKt", "rise", 76, 80, "if (up) {", "(EnterTransition.None togetherWith slideOutVertically(RISE) ", "7b5a8495d7c7"),
        place("Motion.kt", "MotionKt", "rise$lambda$0", 77, "slideInVertically(RISE) { height -> height } togetherWith Ex", "28e2dd0770b5"),
        place("Motion.kt", "MotionKt", "rise$lambda$1", 80, "(EnterTransition.None togetherWith slideOutVertically(RISE) ", "72285998e400"),
        place("Motion.kt", "MotionKt", "slide", 66, "val direction = if (forward) 1 else -1", "597488002c51"),
        place("Motion.kt", "MotionKt", "slide$lambda$0", 67, "return (slideInHorizontally(Motion.offset) { width -> direct", "78f477db2fc2"),
        place("Motion.kt", "MotionKt", "slide$lambda$1", 68, "(slideOutHorizontally(Motion.offset) { width -> -direction *", "c18d8af0899c"),
        place("Motion.kt", "MotionKt", "slideAlong", 90, "val direction = if (forward) 1 else -1", "597488002c51"),
        place("Motion.kt", "MotionKt", "slideAlong$lambda$0", 91, "return (slideInHorizontally(RISE) { width -> direction * wid", "06e01ef6f2d1"),
        place("Motion.kt", "MotionKt", "slideAlong$lambda$1", 92, "(slideOutHorizontally(RISE) { width -> -direction * width / ", "c2db015b424e"),
        place("Motion.kt", "MotionKt", "slideAway", 100, "(slideInHorizontally(RISE) { width -> -width / 5 } togetherW", "cf44d411e840"),
        place("Motion.kt", "MotionKt", "slideAway$lambda$0", 100, "(slideInHorizontally(RISE) { width -> -width / 5 } togetherW", "cf44d411e840"),
        place("Motion.kt", "MotionKt", "slideAway$lambda$1", 100, "(slideInHorizontally(RISE) { width -> -width / 5 } togetherW", "cf44d411e840"),
        place("Motion.kt", "MotionKt", "swap$lambda$0", 107, "(Motion.pop togetherWith fadeOut(Motion.fadeOut)) using Size", "c0f9cb56147a"),
        place("NativeWhisper.kt", "NativeWhisper$Jni", "close", 48, "override fun close(whisper: NativeWhisper, handle: Long) = w", "19fccffecb37"),
        place("NativeWhisper.kt", "NativeWhisper$Jni", "loadLibrary", 44, "override fun loadLibrary(name: String) = System.loadLibrary(", "e476bd79432c"),
        place("NativeWhisper.kt", "NativeWhisper$Jni", "open", 45, "override fun open(path: String) = nativeOpen(path)", "d6dc0296d2b8"),
        place("NativeWhisper.kt", "NativeWhisper$Jni", "words", 47, "whisper.nativeWords(handle, samples, language, threads)", "f3aaa0559cdd"),
        place("OpenSongActivity.kt", "OpenSongActivity", "onCreate", 16, "super.onCreate(savedInstanceState)", "eb4f52b99eca"),
        place("Playback.kt", "MediaSessionPlayback", "scheduleQueueRefresh", 660, "}.filter { it > after }.minOrNull()", "afec12a433a5"),
        place("PlayerScreen.kt", "PlayerScreenKt", "PlayerScreen$lambda$16", 167, "val tint by animateColorAsState(", "507741bda656"),
        place("PracticeList.kt", "ComposableSingletons$PracticeListKt", "lambda_1726700978$lambda$0", 74, "AppIcon(R.drawable.ic_school, contentDescription = null, tin", "2f8375c7aac7"),
        place("PracticeList.kt", "PracticeListKt", "PracticeList$lambda$19", 76, "HorizontalDivider(modifier = Modifier.padding(vertical = 4.d", "73c8b1f535c0"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Bars-kHDZbjc", 459, 460, "repeat(BARS) { index ->", "val level by beat.animateFloat(0.25f, 1f, infiniteRepeatable", "5c7d44e39552"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Bars_kHDZbjc$lambda$0$0$0", 460, "val level by beat.animateFloat(0.25f, 1f, infiniteRepeatable", "8a066b73d256"),
        place("PracticeScreen.kt", "PracticeScreenKt", "CardFace", 290, "HorizontalDivider()", "2af1995ea573"),
        place("PracticeScreen.kt", "PracticeScreenKt", "CaughtUp", 199, "Icon(painterResource(R.drawable.ic_check), contentDescriptio", "caf2c353714e"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Done$lambda$0", 535, 546, "Spacer(Modifier.weight(1f))", "Spacer(Modifier.weight(1f))", "78fb7fc988b7"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Done$lambda$1$1$0$0", 557, "AppIcon(R.drawable.ic_play, contentDescription = null, modif", "c60366b41754"),
        place("PracticeScreen.kt", "PracticeScreenKt", "Grades$lambda$1", 310, "val dark = MaterialTheme.colorScheme.surface.luminance() < 0", "45d324228924"),
        place("RadioGarden.kt", "RadioGarden", "isKana", 181, "code <= Char.MAX_VALUE.code && Character.isLetter(code) && R", "22f4737f629a"),
        place("Readings.kt", "Readings", "classical", 2603, "return if (over.length > 1 && over.last() == 'れ' && after ==", "99cc1b45c03a"),
        place("Readings.kt", "Readings", "drawnAuxiliaryHead", 766, "if (kana.any { it !in 'ぁ'..'ゖ' }) return null", "5bfb3931e7c3"),
        place("Readings.kt", "Readings", "ipadicPieces", 697, "while (a.last().end != b.last().end) if (a.last().end < b.la", "fee7796478a3"),
        place("Readings.kt", "Readings", "isKana", 3518, "fun isKana(c: Char) = c in 'ぁ'..'ゟ' || c in '゠'..'ヿ'", "bb975e134821"),
        place("Readings.kt", "Readings", "knownToday", 1060, "val token = tokens.first { at < it.position + it.surface.len", "cd2bbd0eea43"),
        place("Readings.kt", "Readings", "longMarkLookup", 810, "val katakana = spelling.map { if (it in 'ぁ'..'ゖ') it + KATAK", "2942fd83796d"),
        place("Readings.kt", "Readings", "mixed", 1238, 1243, "while (i < ours.size && j < theirs.size) {", "while (a.last().end != b.last().end) if (a.last().end < b.la", "697ab2f9b115"),
        place("Readings.kt", "Readings", "modernPiece", 1126, "start <= change && change < ends[i] && writtenToday(line, at", "00a690e155da"),
        place("Readings.kt", "Readings", "okurigana", 912, 915, "while (i < pieces.size && j < theirs.size) {", "while (a.last().end != b.last().end) if (a.last().end < b.la", "f5fc80ff8324"),
        place("Readings.kt", "Readings", "romaji", 3561, "val end = maxOf(afterLongMarks(hira, i + 1), i + 1)", "d8647a6f6060"),
        place("Readings.kt", "Readings", "said$lambda$3", 3688, "val start = if (starts[i] == 'ㄹ' && heard(ends.getOrElse(i -", "1e11e0ed67cb"),
        place("Readings.kt", "Readings", "shiftedRead", 1981, "at = maxOf(match.end, at + 1)", "99ab39c4ef0d"),
        place("Readings.kt", "Readings", "spelled", 1213, 1216, "val there = spelling.getOrElse(at) { ' ' }", "kana == 'ー' && out.isNotEmpty() -> LONG[romaji(out.last().to", "3773b29c6ab1"),
        place("Readings.kt", "Readings", "stemOfVerb", 2727, "private fun stemOfVerb(stem: Piece, next: Piece) = stem.kind", "f139c521de2e"),
        place("Readings.kt", "Readings", "voicedTariStem", 2277, 2290, "val suffix = pieces.takeLastWhile { piece -> piece.kind != \"", "val lowest = candidates.minOfOrNull { it.second } ?: continu", "bff52759567f"),
        place("Readings.kt", "Readings", "withGiven", 1379, 1384, "val cut = reading.end - at - (part.text.length - rest.text.l", "if (rest.text.isNotEmpty()) out += rest", "16c939286639"),
        place("Readings.kt", "Readings", "writtenToday", 1033, "return (maxOf(0, at - longest + 1)..at).any { from ->", "368651e6beba"),
        place("ReminderBell.kt", "ReminderBellKt", "ReminderBell$lambda$6", 77, 78, "AppIcon(icon, contentDescription = null, modifier = Modifier", "Spacer(Modifier.width(8.dp))", "384f9f44cd59"),
        place("RootShell.kt", "RootShell", "getRoot", 18, "override val root = true", "3d9a5a215633"),
        place("RootShell.kt", "RootShell$1", "invoke", 13, "private val fileExists: (File) -> Boolean = File::exists,", "ec783a143f0d"),
        place("SettingsScreen.kt", "ComposableSingletons$SettingsScreenKt", "lambda__1104828535$lambda$0", 533, "AppIcon(if (chatGpt) R.drawable.ic_translator_chatgpt else R", "37c41901ef11"),
        place("SettingsScreen.kt", "ComposableSingletons$SettingsScreenKt", "lambda__631025737$lambda$0", 1289, "AppIcon(R.drawable.ic_add, contentDescription = null, modifi", "6940ae76d5d5"),
        place("SettingsScreen.kt", "SettingsScreenKt", "ChatGptRow", 555, "if (email != null) AppIcon(R.drawable.ic_translator_chatgpt,", "ed370b1714f7"),
        place("SettingsScreen.kt", "SettingsScreenKt", "ChoiceRow_PfoAEA0$lambda$1$0", 1569, ") = MenuRow(label, shown, inset = inset, shownMark = mark?.l", "638cb7a59e02"),
        place("SettingsScreen.kt", "SettingsScreenKt", "ExactReminderRow$lambda$0$0", 259, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null", "21eb2bf48956"),
        place("SettingsScreen.kt", "SettingsScreenKt", "FrontendSiteRow", 497, "AppIcon(R.drawable.ic_edit, contentDescription = null, modif", "1b82d53feec2"),
        place("SettingsScreen.kt", "SettingsScreenKt", "LanguageMark", 542, "else AppIcon(R.drawable.ic_language, contentDescription = nu", "ada490af062f"),
        place("SettingsScreen.kt", "SettingsScreenKt", "LicensesPage$lambda$21$0", 852, "focusedKey = \"work:$closing\"", "72212b372613"),
        place("SettingsScreen.kt", "SettingsScreenKt", "LinkOwnerRow", 475, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null", "620ec224d4cd"),
        place("SettingsScreen.kt", "SettingsScreenKt", "ManageUsageRow", 614, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null", "4cc92e0fd0fa"),
        place("SettingsScreen.kt", "SettingsScreenKt", "NoticeLink", 1042, "AppIcon(R.drawable.ic_open_in_new, contentDescription = null", "01a400168579"),
        place("SettingsScreen.kt", "SettingsScreenKt", "PageRow", 742, "AppIcon(R.drawable.ic_chevron_right, contentDescription = nu", "4191065abdc8"),
        place("SettingsScreen.kt", "SettingsScreenKt", "PaletteRow", 1659, "val dark = MaterialTheme.colorScheme.surface.luminance() < 0", "abfb7004cf99"),
        place("SettingsScreen.kt", "SettingsScreenKt", "SettingsList$lambda$1", 289, 318, "Spacer(Modifier.height(16.dp))", "Spacer(Modifier.height(16.dp))", "53627c7a2a7d"),
        place("SettingsScreen.kt", "SettingsScreenKt", "SourceSummaryRow", 1890, "DestinationIcon(item.icon, installed)", "d551f835a60a"),
        place("SettingsScreen.kt", "SettingsScreenKt", "StepsRow-0vH8DBg", 698, "if (icon != null) AppIcon(icon, contentDescription = null, m", "89ed00a4425a"),
        place("SettingsScreen.kt", "SettingsScreenKt", "returnToLicenceRow$lambda$1", 945, "snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { i", "cb421f467059"),
        place("ShazamSignature.kt", "ShazamSignature", "peaks", 76, "if (processed >= DELAY) pickPeaks(spectra, spread, position,", "46c6e79137cf"),
        place("ShazamSignature.kt", "ShazamSignature", "pickPeaks", 90, "for (k in 10..1014) {", "4febc4ea2542"),
        place("ShizukuShell.kt", "ShizukuShell", "getRoot", 18, "override val root = false", "9ceff5833344"),
        place("SmallKanaTokenizer.kt", "SmallKanaTokenizer", "adjectiveCrossing", 326, "val first = maxOf(0, at - known.longestSearch + 1)", "b91ea617a91a"),
        place("SmallKanaTokenizer.kt", "SmallKanaTokenizer", "crossingWord", 310, 312, "val limit = maxOf(0, at - known.longestSearch + 1)", "while (first > limit && Readings.isKana(text[first - 1])) f", "f5a557027443"),
        place("SongNames.kt", "SongNames", "addNote", 1272, "while (notes.isNotEmpty() && notes.last().first >= from) not", "770e6784ecba"),
        place("SongNames.kt", "SongNames", "beginsWith", 139, "private fun CutTitle.beginsWith(at: Int, letter: Char) = at ", "b9615d8ecdff"),
        place("SongNames.kt", "SongNames", "bracketedGuestEnd", 1719, "if (close < 0) return null", "49b9244aab4e"),
        place("SongNames.kt", "SongNames", "firstBeforeJoiner", 1751, "for (at in 1 until read.length) {", "2a5613fe3fcb"),
        place("SongNames.kt", "SongNames", "firstListArtist", 1739, "for (at in (firstContent + 1) until lastContent) {", "1b4da2f5d6ec"),
        place("SongNames.kt", "SongNames", "isSign", 322, "if (code < ASCII_END || Character.isWhitespace(code) || isLe", "f27f02d00f4f"),
        place("SongNames.kt", "SongNames", "mayNameEdition", 247, 251, "if (letter.code > 127) return true", "return false", "8e935ecc4a46"),
        place("SongNames.kt", "SongNames", "titleWordsMatch", 1222, "val (shorter, longer) = if (ours.size <= theirs.size) ours t", "8d7d221b31e6"),
        place("SongNames.kt", "SongNames", "wordsMatch", 1196, "val (shorter, longer) = if (ours.size <= theirs.size) ours t", "8d7d221b31e6"),
        place("SongNames.kt", "SongNames$RecordingNotes", "<init>", 1326, 1340, "private val lastWord = IntArray(tokens.size + 1) { -1 }", "for (at in 0..text.length) {", "5e08543ea89e"),
        place("SongNames.kt", "SongNames$RecordingNotes", "<init>", 1351, "unknown[i + 1] = unknown[i] + if (known(i)) 0 else 1", "d4c6d512ca85"),
        place("SongNames.kt", "SongNames$RecordingNotes", "descriptor", 1401, "if (ending <= first || tokens[ending].letters !in NOTE_ENDS)", "0684a4c42a0a"),
        place("SongNames.kt", "SongNames$RecordingNotes", "language", 1415, "return version > first && versionLabels[version] && language", "c2074310e8b3"),
        place("SongNames.kt", "SongNames$RecordingNotes", "languageUnknown_delegate$lambda$0", 1332, "for (i in tokens.indices) counts[i + 1] = counts[i] + if (kn", "b67e80608a5f"),
        place("SongNames.kt", "SongNames$RecordingNotes", "location", 1396, "private fun location(lead: Int, end: Int) = lead + 2 < end &", "d09fbd883bae"),
        place("SongNames.kt", "SongNames$TrailingMarks", "<init>", 1023, "for (at in text.indices.reversed()) stop[at] = if (text[at] ", "c8e5d523f5c2"),
        place("SongRecognizers.kt", "RecognizeSongActivity", "onCreate", 60, "super.onCreate(savedInstanceState)", "eb4f52b99eca"),
        place("SongRecognizers.kt", "SongRecognizer", "getPackageName", 13, "internal data class SongRecognizer(val packageName: String, ", "37be369d7295"),
        place("SungTiming.kt", "SpokenWords", "plain", 65, "if (letter < '\\u0250') Normalizer.normalize(letter.toString(", "78f00648ca05"),
        place("SungTiming.kt", "SungTiming", "backed", 368, "val beside = listOfNotNull(chain.getOrNull(k - 1), chain.get", "ebe059baa0e8"),
        place("SungTiming.kt", "SungTiming", "distinctWordStarts$app", 440, "pieces.filter { it.text == word.text && it.text.length > 1 &", "c648af6c954a"),
        place("SungTiming.kt", "SungTiming", "found", 454, "for (i in 1..n) for (j in 1..m) {", "46d29b2ff7a9"),
        place("SungTiming.kt", "SungTiming", "foundAgainInstead", 213, "other.heardAgain && if (other.line == placed.line) elsewhere", "0fc2e05dd2fe"),
        place("SungTiming.kt", "SungTiming", "likeness", 591, 594, "for (i in 1..heard.length) {", "for (j in 1..written.length) {", "5dfff7bfd99c"),
        place("SungTiming.kt", "SungTiming", "starting", 257, 262, "for (line in lines - 2 downTo 0) {", "if (sorted[k].line >= line) continue", "ab3dbbede3e5"),
        place("SungTiming.kt", "SungTiming", "traced", 482, 483, "abs(best[i][j] - best[i - 1][j - 1] - score[i - 1][j - 1]) <", "abs(best[i][j] - best[i - 1][j] + SKIP_HEARD) < 1e-9 -> i--", "653121cdf818"),
        place("SungTiming.kt", "SungTiming$ChainScores", "better", 359, "a >= 0 && (b < 0 || weights[a] > weights[b] || weights[a] ==", "be347e516493"),
        place("SungWords.kt", "SingingListener", "hear", 183, "val (file, heard) = recording.use {", "194007e43981"),
        place("Tutoring.kt", "Tutoring", "explainSong", 186, "songExplanationJob?.cancel()", "9770e5b9ad11")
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
                method.startsWith("followSteps$lambda$") && change.equals(CALL + "com/astrovm/crosstune/AndroidPicturesKt::PictureGap") ||
                // The icon beside Fix all's label only decorates words that say the same.
                method.equals("FixAll$lambda$0$1") && appIcon(change) ||
                method.equals("FixAll$lambda$0$1") && change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer") ||
                // A need's icon only pictures what its title already names, in the list and on its page.
                method.equals("NeedIcon-rAjV9yQ") && (change.equals("negated conditional") && mutation.getLineNumber() == 599 || appIcon(change) ||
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
                    change.equals("replaced return value with null for com/astrovm/crosstune/MainViewModel$watchPlayingNow$2::invokeSuspend");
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
            case "Milkdrop.kt" -> visualVisibilityWiring(mutation, method, change) || projectMCall(mutation, method, change);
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
            case "SongNames.kt" -> equivalentNamesMutant(mutation.getClassName().asInternalName(), method, change,
                mutation.getLineNumber(), mutation.getId().getFirstIndex());
            case "SungTiming.kt" -> equivalentTimingMutant(mutation.getClassName().asInternalName(), method, change,
                mutation.getLineNumber(), mutation.getId().getFirstIndex());
            // U+FFFF is no letter, so it's no kana whether it's looked at or not.
            case "RadioGarden.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/RadioGarden") &&
                method.equals("isKana") && change.equals("changed conditional boundary") && mutation.getLineNumber() == 181;
            // A page's title is trimmed, so a spaced dash never starts it, and of two dashes found at one place either is the last.
            // A dash or a Japanese letter at the very start leaves no song before it, which is none too.
            case "MetadataParsers.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MetadataParsers") &&
                change.equals("changed conditional boundary") && (method.equals("beforeDescription") && mutation.getLineNumber() == 517 ||
                    method.equals("beforeItInJapanese") && (mutation.getLineNumber() == 744 || mutation.getLineNumber() == 746));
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
                method.equals("hear") && change.startsWith("replaced return value with null") && mutation.getLineNumber() == 183;
            case "LyricsFinder.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/LyricsFinderKt") &&
                change.equals("changed conditional boundary") && (
                    // Code 0x7F is DEL, which is no letter, so a letter past plain ASCII is found the same from it or past it.
                    method.equals("isLostLetter") && mutation.getLineNumber() == 548 ||
                    // A spelling is a word the pattern matched, never empty, so its first letter is always there to capitalize.
                    method.equals("inCaseOf") && mutation.getLineNumber() == 563 && mutation.getId().getFirstIndex() == 184);
            case "SmallKanaTokenizer.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/SmallKanaTokenizer") &&
                equivalentTokenizerMutant(method, change, mutation.getLineNumber());
            case "Readings.kt" -> equivalentReadingsMutant(mutation.getClassName().asInternalName(), method, change,
                mutation.getLineNumber(), mutation.getId().getFirstIndex());
            // Equivalent mutants of the YouTube Music matcher.
            case "ExactMatcher.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/ExactMatcher") &&
                equivalentMatcherMutant(method, change, mutation.getLineNumber());
            default -> false;
        };
    }

    private static boolean equivalentReadingsMutant(String owner, String method, String change, int line, int index) {
        String boundary = "changed conditional boundary";
        if (!owner.equals("com/astrovm/crosstune/Readings")) return false;
        return switch (method) {
            // Both dictionaries' pieces cover the whole line and are walked to the same place, so neither list runs out
            // first, and two ends compared there are never equal.
            case "okurigana" -> change.equals(boundary) && (line == 912 || line == 915);
            case "ipadicPieces" -> change.equals(boundary) && line == 697;
            case "mixed" -> change.equals(boundary) && (line == 1238 || line == 1243);
            // No kana of one or two letters with ぁ or ゖ, a vowel after, is a word IPADIC knows: of all 1,720, none is one
            // known word. So the word looked up after this is never found for them either.
            case "drawnAuxiliaryHead" -> change.equals(boundary) && line == 766;
            // The upper end also turns U+3097, which is no letter, into ヷ: no IPADIC reading holds ヷ, so no noun is found.
            case "longMarkLookup" -> change.equals(boundary) && line == 810 && index == 200;
            // A piece with ぁ or ゔ only adds stems that hold them, and no IPADIC verb whose reading ends in ム, ブ or ヌ holds
            // ァ or ヴ: of all 104 such spellings in its readings, none is one known verb. And of costs as low, either is.
            // The loop also run from suffix.size takes a stem of no pieces, which is shorter than 2 and skipped.
            case "voicedTariStem" -> change.equals(boundary) && (line == 2277 || line == 2290 || line == 2278 && index == 261);
            // A walk's step is one at least, so a change that stops it ends in a wrong reading rather than a loop. A shifted
            // word ends past where it starts, a whole one at its last piece + 1 and one with particles at its last piece +
            // the pieces they take, at least 1, so one less than the start is never the larger.
            case "shiftedRead" -> change.equals("Replaced integer addition with subtraction") && line == 1981 && index == 64;
            // The long marks after a っ are looked for from the next kana on, so where they end is never before it.
            case "romaji" -> change.equals("Replaced integer addition with subtraction") && line == 3561 && index == 187;
            // A start further back leaves no room for a spelling that reaches the kana.
            case "writtenToday" -> change.equals("Replaced integer addition with subtraction") && line == 1033;
            // A changed kana never starts a word, as that is turned down above, so the word before never ends there.
            case "knownToday" -> change.equals(boundary) && line == 1060;
            // These change only a word said starting with a long mark, or with a ず or じ spelled づ or ぢ, and no word is.
            case "spelled" -> change.equals(boundary) && (line == 1213 && index == 57 || line == 1216 && index == 110);
            // What is left after a reading's cut joins the brackets before it, written with no reading.
            // Each given reading ends a part, as the pieces are cut there, so the cut is the whole part either way: only the
            // first and last subtractions of the cut. The middle one, what is cut already, makes the cut too short.
            case "withGiven" -> change.equals(boundary) && line == 1384
                || change.equals("Replaced integer subtraction with addition") && line == 1379 && (index == 136 || index == 144);
            // A syllable has no syllable after the last one.
            case "said$lambda$3" -> change.equals(boundary) && line == 3688 && index == 23;
            // The first range of kana ends where the second starts, so the letter the first gains is kana already.
            case "isKana" -> change.equals(boundary) && line == 3518 && index == 8;
            // Each token starts and ends where a letter or a pair of the old spelling starts. A pair's change is at its
            // second letter, never there, and a changed ひ, ふ or へ that starts a token is turned down above.
            case "modernPiece" -> change.equals(boundary) && line == 1126;
            // Kana over kanji that are only れ would be a kanji read as れ alone, and neither dictionary reads one so.
            case "classical" -> change.equals(boundary) && line == 2603;
            // No adjective in either dictionary, nor one the readings make, is a single letter.
            case "stemOfVerb" -> change.equals(boundary) && line == 2727;
            default -> false;
        };
    }

    private static boolean equivalentNamesMutant(String owner, String method, String change, int line, int index) {
        String boundary = "changed conditional boundary";
        if (owner.equals("com/astrovm/crosstune/SongNames$RecordingNotes")) {
            return switch (method) {
                // A lead, and the marks and years before it, are known words, and so is a place. With one word after the
                // lead or none, as many words are unknown at the note's end as at its start, which is asked before this.
                // Only `lead + 2 < end`: which word is read as a place, at lead + 1, does tell.
                case "location" -> line == 1396 && (change.equals(boundary) && index == 7 || change.equals("Replaced integer addition with subtraction") && index == 5);
                // A note's last word that's also its first is one of NOTE_ENDS, which holds no word of NOTE_DESCRIPTORS,
                // and a possessive's owner comes before it.
                case "descriptor" -> change.equals(boundary) && line == 1401;
                // No language is named "version" or "ver", so a note's one word is never both.
                case "language" -> change.equals(boundary) && line == 1415;
                // lastWord and possessive keep -1 at 0 only for a place before the first word. Left 0 instead, it's still
                // at or before any first word, `ending <= first` and `version > first` read the same, and `owner ==
                // first + 1` holds for neither. And a word lastWord gives as 0 when `ending >= first` is a number, never
                // a recording's end. Only an empty text skips the loop over its places, and it has no word whose start
                // reads nonspace at 0.
                case "<init>" -> change.equals("negated conditional") && (line == 1326 && index == 376 || line == 1327 && index == 409)
                    || change.equals(boundary) && line == 1340 && index == 473
                    // The unknown words' counts too are only compared for being equal, as languageUnknown's below.
                    || change.equals("Replaced integer addition with subtraction") && line == 1351 && index == 595;
                // Its counts are only compared for being equal: counted down, two places' counts are equal just when no
                // unknown word is between them, as counted up.
                case "languageUnknown_delegate$lambda$0" -> change.equals("Replaced integer addition with subtraction") && line == 1332 && index == 55;
                default -> false;
            };
        }
        // Where what follows each place stops is read only past an em dash, at 1 or later. The loop's last pass, and a
        // one-letter text's only one, set it at 0 alone.
        if (owner.equals("com/astrovm/crosstune/SongNames$TrailingMarks")) return method.equals("<init>") && change.equals(boundary) && line == 1023;
        if (!owner.equals("com/astrovm/crosstune/SongNames")) return false;
        return switch (method) {
            // Word sets of one size that hold each other are equal, so which is called the shorter changes nothing.
            case "titleWordsMatch" -> change.equals(boundary) && line == 1222;
            case "wordsMatch" -> change.equals(boundary) && line == 1196;
            // U+0080 is a control: no letter, digit or space, and dropped by normalize read either way, so it's no sign.
            case "isSign" -> change.equals(boundary) && line == 322;
            // Each bracket that opens starts one note at most, so no note starts where the one before it did.
            case "addNote" -> change.equals(boundary) && line == 1272;
            // It only saves work: each caller then matches a pattern, or letters, that needs that letter first at that place.
            case "beginsWith" -> change.startsWith("replaced boolean return with true") && line == 139;
            // A quick look that only rules a tag out, as the full pattern decides: looking on more often finds the same.
            // U+007F is no letter, a range that loses its first letter makes more word starts, and a tag's text always
            // has a space, a bracket or a dash that starts a word and isn't one of "amorst".
            case "mayNameEdition" -> change.equals(boundary) && (line == 247 || line == 249 && (index == 53 || index == 71 || index == 89))
                || change.equals("negated conditional") && line == 248 && index == 45
                // Never ruling a tag out leaves every title to the full pattern.
                || change.startsWith("replaced boolean return with true") && line == 251;
            // A closing bracket is looked for past the marker, so it's never at 0.
            case "bracketedGuestEnd" -> change.equals(boundary) && line == 1719;
            // The last letter that's no space or separator is no separator, so looking at it too finds none.
            case "firstListArtist" -> change.equals(boundary) && line == 1739;
            // No joining word starts at the credit's end.
            case "firstBeforeJoiner" -> change.equals(boundary) && line == 1751;
            default -> false;
        };
    }

    private static boolean equivalentTimingMutant(String owner, String method, String change, int line, int index) {
        if (!change.equals("changed conditional boundary")) return false;
        return switch (owner) {
            // NFKD leaves U+0250 as it is, so it's the same letter split or not.
            case "com/astrovm/crosstune/SpokenWords" -> method.equals("plain") && line == 65;
            // A best that's the one found already is put there again, which changes nothing.
            case "com/astrovm/crosstune/SungTiming$ChainScores" -> method.equals("better") && line == 359 && index == 37;
            case "com/astrovm/crosstune/SungTiming" -> switch (method) {
                // A chain has each line once, so two beside are never one line.
                case "backed" -> line == 368;
                // With one word heard or written no two pairs line up, and a line needs two, so found's loops may skip it.
                case "found" -> line == 454;
                // Words likeness compares have two letters at least.
                case "likeness" -> line == 591 || line == 594;
                // Another line than this one is before it or after it, never at it.
                case "foundAgainInstead" -> line == 213 && index == 84;
                // A pass at line -1 finds nothing there, and every candidate is past it. A candidate's place at its own
                // line is never read: only places at lines past its own are.
                case "starting" -> line == 257 || line == 262;
                // The same word's score is 2 / sqrt(n) + 0.2 for a whole count n of lines, never 1 exactly.
                case "distinctWordStarts$app" -> line == 440 && index == 294;
                // Each score is -1 or at least 0.2, and a skip is 0.5, so a difference near 1e-9 is of two doubles of at
                // least 0.125, which is a multiple of 2^-55. 1e-9 as a double isn't, so it's never exactly the limit.
                case "traced" -> line == 482 || line == 483;
                default -> false;
            };
            default -> false;
        };
    }

    private static boolean equivalentTokenizerMutant(String method, String change, int line) {
        String addition = "Replaced integer addition with subtraction";
        String subtraction = "Replaced integer subtraction with addition";
        return switch (method) {
            // No listed word is longer than longestSearch, so one that starts further back ends at [at] or before it,
            // and crosses nothing there.
            case "adjectiveCrossing" -> change.equals(addition) && line == 326;
            // The same for crossingWord's limit. The search back starts on the kana at [at] and the one before it, both
            // kana as checked above, so starting it two later comes back to at - 1. Starting the run two letters early,
            // on letters that aren't kana, finds no word: old-kana.txt lists small-kana words in hiragana alone.
            case "crossingWord" -> change.equals(addition) && line == 310 || change.equals(subtraction) && (line == 311 || line == 312);
            default -> false;
        };
    }

    private static final String MATCHER = "com/astrovm/crosstune/ExactMatcher::";

    private static boolean equivalentMatcherMutant(String method, String change, int line) {
        String boundary = "changed conditional boundary";
        return switch (method) {
            // U+007F is no letter, so a letter past 0x7f and one at 0x7f or past are the same letters.
            case "anotherScriptSong" -> change.equals(boundary) && line == 3261;
            // SongNames.normalize keeps only letters and digits, so U+007F is never among them.
            case "titleIn" -> change.equals(boundary) && line == 3475;
            // Of two equal offsets, either is the smallest.
            case "pickedFrom" -> change.equals(boundary) && line == 2661;
            // Java's empty set and Kotlin's are the same empty set to every caller.
            // A lone row at the primary edition is as live as it, as every row read here has a length: anotherScriptRows
            // only reads rows with one, and appleSongRow's chooseNamedRecording has already picked a lone row.
            case "equivalentAlbumReleases" -> change.equals("replaced return value with Collections.emptySet for " + MATCHER + method) && line == 2303 ||
                change.equals(boundary) && line == 2306;
            // Of two rows that credit as few artists, either credits the fewest.
            case "deezerSongRow" -> change.equals(boundary) && line == 2235;
            // Java's empty list and Kotlin's are the same empty list to every caller.
            case "deezerNames" -> change.equals("replaced return value with Collections.emptyList for " + MATCHER + method) && line == 3013;
            // The title is trimmed by SongNames.bareTitle first, so the word starts at 1 only after a space that isn't there.
            case "beforeTrailingWord" -> change.equals(boundary) && line == 2726;
            // Each reader of the videos this lets through checks videoNamesDifferentEdition again with the same titles.
            case "knownVideoFitsSource" -> change.equals("replaced boolean return with true for " + MATCHER + method) && line == 1864;
            // Each spelling is listed whole beside its cut, and blank ones are dropped. So the title left whole, a blank cut in
            // its place, and the lone space before a credit at 1 add nothing.
            case "withoutLatinCredit" -> (change.equals(boundary) || change.equals("replaced return value with \"\" for " + MATCHER + method)) &&
                line == 3324 || change.equals("replaced return value with \"\" for " + MATCHER + method) && (line == 3325 || line == 3327);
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
        // The real file system check, used when a caller gives none. The machine that runs the tests
        // has no su at these paths, so each test gives its own; what ready makes of it stays in scope.
        return owner.equals("com/astrovm/crosstune/RootShell$1") && method.equals("invoke") &&
            signature.equals("(Ljava/io/File;)Ljava/lang/Boolean;");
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
        // These calls place blank space or draw menu rules. They contain no controls or content.
        if (change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer") ||
            (method.equals("StudyMenu$lambda$1") || method.equals("VisualsMenu$lambda$1")) &&
                change.equals(CALL + "androidx/compose/material3/DividerKt::HorizontalDivider-9IZ8Weo")) return true;
        // These glyphs repeat visible labels. The words, sliders, switches and actions remain in scope.
        if (LABELLED_LYRIC_ICONS.contains(method) && appIcon(change)) return true;
        // A line not sung is drawn a little shorter, and dimmed a word at a time. How bright it is and its width stay in scope.
        if (method.equals("LyricLineText$lambda$4$0") && (change.equals(CALL + "androidx/compose/ui/graphics/GraphicsLayerScope::setScaleY") ||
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
        // The lines' rows keep nothing of their own, as the sheet holds what's checked, so their keys change nothing.
        return (method.equals("ChooseLinesSheet$lambda$17$0$1$0$0") || method.equals("ChooseLinesSheet$lambda$17$0$1$0$2")) &&
            change.equals("replaced return value with null for com/astrovm/crosstune/LyricsScreenKt::" + method);
    }

    private static boolean songSwipeLook(String owner, String method, String change) {
        String screen = "com/astrovm/crosstune/LyricsScreenKt";
        String drag = screen + "$LyricsHeader$2$2$1";
        // Which way the next song slides in: the side the last went out to, or in place when it wasn't swiped.
        if (owner.equals(screen) && (method.equals("LyricsHeader$lambda$2") && (change.equals("replaced Boolean return with False for " + screen + "::" + method) ||
                change.equals("replaced Boolean return with True for " + screen + "::" + method)) ||
            method.equals("LyricsHeader$lambda$8$0") && change.equals(CALL + screen + "::LyricsHeader$lambda$3"))) return true;
        if (owner.equals(screen + "$LyricsHeader$1$1") && method.equals("invokeSuspend") && change.equals(CALL + screen + "::access$LyricsHeader$lambda$3")) return true;
        // How faint the song gets as it's swiped. Where it moves, and what's skipped, stay in scope.
        if (owner.equals(screen) && method.equals("LyricsHeader$lambda$9$2$0") && (change.equals("Replaced float division with multiplication") ||
            change.equals("Replaced float subtraction with addition") || change.equals(CALL + "androidx/compose/ui/graphics/GraphicsLayerScope::setAlpha"))) return true;
        // Nothing around the song takes a sideways drag it leaves, while its own tap is already called off once the drag starts.
        return owner.equals(drag) && method.equals("invoke$lambda$3") && change.equals(CALL + "androidx/compose/ui/input/pointer/PointerInputChange::consume");
    }

    private static boolean lyricsWaitAndPlaceholders(String owner, String method, String change) {
        String screen = "com/astrovm/crosstune/LyricsScreenKt$LyricsScreen$12$1";
        // A touch or a key only has to change the count to start the tools' wait again, and one counted down changes it all the same.
        return change.equals("Replaced integer addition with subtraction") && (owner.equals(screen + "$2$1$1") && method.equals("invokeSuspend") ||
                owner.equals(screen + "$3$1") && method.equals("invoke-ZmokQxo")) ||
            // The grey lines drawn while the words load. What a screen reader is told of it stays in scope.
            owner.equals("com/astrovm/crosstune/ComposableSingletons$LyricsScreenKt") && method.equals("lambda__2089500128$lambda$0") &&
                change.equals(CALL + "com/astrovm/crosstune/LyricsScreenKt::access$LoadingLines");
    }

    private static boolean practiceListDecoration(MutationDetails mutation, String method, String change) {
        String owner = mutation.getClassName().asInternalName();
        // The glyph beside the all songs row's words, and the rule under that row. The rows and their taps stay in scope.
        return owner.equals("com/astrovm/crosstune/ComposableSingletons$PracticeListKt") && method.equals("lambda_1726700978$lambda$0") && appIcon(change) ||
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
            method.equals("ResultMissingBanner$lambda$0") && change.equals(CALL + "androidx/compose/foundation/layout/BoxKt::Box"));
    }

    private static boolean cardKindDecoration(String owner, String method, String change) {
        // The glyphs beside Fix reading and New kind, and the space after the first. Their words and taps stay in scope.
        return owner.equals("com/astrovm/crosstune/ComposableSingletons$CardTypesPanelKt") &&
            (method.equals("lambda__1685599661$lambda$0") || method.equals("lambda__1103628281$lambda$0")) &&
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
            method.equals("lambda_1839583395$lambda$0") && appIcon(change) ||
            owner.equals("com/astrovm/crosstune/FeedbackKt") && method.equals("SendDialog$lambda$2$1") &&
                (appIcon(change) || change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer"));
    }

    private static boolean settingsDecoration(String owner, String method, String change) {
        String file = "com/astrovm/crosstune/SettingsScreenKt::";
        // Blank space between the list's groups, and glyphs beside a name or label that says the same.
        return method.equals("SettingsList$lambda$1") && change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer") ||
            method.equals("SourceSummaryRow") && change.startsWith(CALL + "com/astrovm/crosstune/CrosstuneScreenKt::DestinationIcon-") ||
            owner.endsWith("/ComposableSingletons$SettingsScreenKt") &&
                (method.equals("lambda__631025737$lambda$0") || method.equals("lambda__1104828535$lambda$0")) && appIcon(change) ||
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
