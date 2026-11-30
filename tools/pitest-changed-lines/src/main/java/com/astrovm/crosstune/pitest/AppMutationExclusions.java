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
        "SizeSlider", "VisualsMenu$lambda$1", "MenuAction", "MenuSwitch", "LineAction$lambda$1", "SongsNamed");
    private static final Set<String> LABELLED_SETTINGS_ICONS = Set.of(
        "LinkOwnerRow", "FrontendSiteRow", "LanguageMark", "ChatGptRow", "ManageUsageRow", "StepsRow-0vH8DBg", "PageRow", "NoticeLink",
        "ExactReminderRow$lambda$0$0");
    private static final Set<String> MAIN_SCREEN_GLYPHS = Set.of(
        "lambda_603765026$lambda$0", "lambda__521640490$lambda$0", "lambda_1205451222$lambda$0", "lambda__1712586204$lambda$0");
    private static final Set<String> LABELLED_MAIN_ICONS = Set.of("HistoryRow$lambda$2$3$3", "DestinationPicker$lambda$1");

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
            case "LyricsScreen.kt" -> lyricsDecoration(method, change);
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
                change.equals("replaced return value with null for com/astrovm/crosstune/MainViewModel::getUiState$delegate");
            // The words' window takes every touch in its own onTouchEvent, so Android is told it took one anyway. At a top of 0
            // the words are already at the top: only a drag moves them, and its end keeps where they are.
            case "FloatingLyricsService.kt" -> SERVICE_LIFECYCLE.contains(change) ||
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/FloatingLyricsService$GestureFrame") &&
                    (method.equals("dispatchTouchEvent") &&
                        change.equals("replaced boolean return with true for com/astrovm/crosstune/FloatingLyricsService$GestureFrame::dispatchTouchEvent") ||
                        method.equals("onMeasure") && change.equals("changed conditional boundary"));
            // These spacers only set the gaps between the widget's logo, name and buttons. Its words, pictures and actions stay in scope.
            case "CrosstuneWidget.kt" -> method.startsWith("WidgetContent$lambda$") && change.equals(CALL + "androidx/glance/layout/SpacerKt::Spacer");
            // Nothing reads a like's action but its equality, which reads the field: the like is pressed by the session's own action.
            case "Playback.kt" -> mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/AppAction") && method.equals("getAction") &&
                change.equals("replaced return value with \"\" for com/astrovm/crosstune/AppAction::getAction");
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
        // These two color choices draw the chip. Its selected semantics and action stay in scope.
        return method.equals("layerChipPaint") ||
            method.startsWith("ReportOffer$") &&
                change.equals(CALL + "androidx/compose/ui/graphics/GraphicsLayerScope::setAlpha");
    }

    private static boolean practiceListDecoration(MutationDetails mutation, String method, String change) {
        String owner = mutation.getClassName().asInternalName();
        // The glyph beside the all songs row's words, and the rule under that row. The rows and their taps stay in scope.
        return owner.equals("com/astrovm/crosstune/ComposableSingletons$PracticeListKt") && method.equals("lambda_1062934023$lambda$0") && appIcon(change) ||
            owner.equals("com/astrovm/crosstune/PracticeListKt") && method.startsWith("PracticeList$lambda$") &&
                change.equals(CALL + "androidx/compose/material3/DividerKt::HorizontalDivider-9IZ8Weo") ||
            swipedRowBackground(mutation, change);
    }

    private static boolean swipedRowBackground(MutationDetails mutation, String change) {
        // What shows under a row only while it's swiped away. The removal, its undo and the screen reader action stay in scope.
        return mutation.getId().getLocation().getMethodDesc().startsWith(
            "(Landroidx/compose/material3/SwipeToDismissBoxState;Landroidx/compose/foundation/layout/RowScope;") &&
            (change.equals("negated conditional") || change.equals(CALL + "com/astrovm/crosstune/CrosstuneScreenKt::RemoveBackground"));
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
        // The play glyph on a Recent row's button, which says what it opens, and the glyph beside More in the picker.
        return owner.equals("com/astrovm/crosstune/CrosstuneScreenKt") && (LABELLED_MAIN_ICONS.contains(method) && appIcon(change) ||
            // The line across the icon of an app a song is missing from. The icon and the words that say so stay in scope.
            method.equals("ResultCard$lambda$2$2") && change.equals(CALL + "androidx/compose/foundation/layout/BoxKt::Box") ||
            // What shows under a row while it's swiped away. The removal stays in scope.
            method.equals("RemoveBackground") && (change.equals("negated conditional") || appIcon(change)) ||
            swipedRowBackground(mutation, change));
    }

    private static boolean cardKindDecoration(String owner, String method, String change) {
        // The glyphs beside Fix reading and New kind, and the space after the first. Their words and taps stay in scope.
        if (owner.equals("com/astrovm/crosstune/ComposableSingletons$CardTypesPanelKt")) {
            return (method.equals("lambda__367918779$lambda$0") || method.equals("lambda_1897824761$lambda$0")) &&
                (appIcon(change) || change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer"));
        }
        // The fill and outline of a kind that's on. Its switch state stays in scope.
        return owner.equals("com/astrovm/crosstune/CardTypesPanelKt") && method.equals("KindFrame") && change.equals("negated conditional");
    }

    private static boolean practiceDecoration(String method, String change) {
        String icon = CALL + "androidx/compose/material3/IconKt::Icon-ww6aTOc";
        // The checks beside All caught up and the count done, and the play glyph beside the song to go back to. Their words and taps stay in scope.
        return (method.equals("CaughtUp") || method.equals("Done$lambda$0")) && change.equals(icon) || method.equals("Done$lambda$1$1$0$0") && appIcon(change) ||
            // The rule between a card's sides, and the space that centers the count done.
            method.equals("CardFace") && change.equals(CALL + "androidx/compose/material3/DividerKt::HorizontalDivider-9IZ8Weo") ||
            method.equals("Done$lambda$0") && change.equals(CALL + "androidx/compose/foundation/layout/SpacerKt::Spacer") ||
            // The bars that move while a line plays. Its label and its stop tap are on their row, and stay in scope.
            method.equals("Bars-kHDZbjc") && (change.equals("changed conditional boundary") || change.equals("negated conditional") ||
                change.equals("Replaced integer multiplication with division") || change.equals(CALL + "androidx/compose/foundation/layout/BoxKt::Box")) ||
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
