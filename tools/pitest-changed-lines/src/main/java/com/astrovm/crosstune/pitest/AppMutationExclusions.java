package com.astrovm.crosstune.pitest;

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

    static boolean ignore(MutationDetails mutation) {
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
                closedAsset(mutation, method, change);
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

    private static boolean closedAsset(MutationDetails mutation, String method, String change) {
        // Each asset's read whole before it's closed; an unclosed one gives the same text, image and files.
        return mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MilkdropKt") &&
            (method.equals("milkdropPreset") || method.equals("milkdropThumb") || method.equals("milkdropTextures")) &&
            change.equals(CALL + "kotlin/io/CloseableKt::closeFinally");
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
        // A drag of exactly nothing, or of exactly a quarter of the width, to the float; and nothing around the song takes a sideways drag
        // it leaves, while its own tap is already called off once the drag starts.
        return owner.equals(drag) && method.equals("invoke$next") && change.equals("changed conditional boundary") ||
            owner.equals(drag + "$2$1") && method.equals("invokeSuspend") && change.equals("changed conditional boundary") ||
            owner.equals(drag) && method.equals("invoke$lambda$3") && change.equals(CALL + "androidx/compose/ui/input/pointer/PointerInputChange::consume");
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
