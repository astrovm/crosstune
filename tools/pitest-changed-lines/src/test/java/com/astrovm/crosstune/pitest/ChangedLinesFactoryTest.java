package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.pitest.bytecode.analysis.ClassTree;
import org.pitest.classinfo.ClassByteArraySource;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.MutationInterceptor;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;
import org.pitest.plugin.FeatureSetting;
import org.pitest.plugin.ToggleStatus;

/** The CHANGED filter as PIT runs it: on a class shaped like Kotlin's CharSequence of its own, and on a composable, on a changed line. */
public class ChangedLinesFactoryTest {

    private static final String WORDS = "com/astrovm/crosstune/Words";
    private static final int LINE = 7;
    private static final String SCREEN = "com/astrovm/crosstune/Screen";
    private static final String SCREEN_DESC = "(Ljava/lang/String;ILandroidx/compose/runtime/Composer;I)V";

    @Test
    public void decoratingALineDoesNotExcludeItsAppAction() {
        String screen = "com/astrovm/crosstune/LyricsScreenKt";
        String draw = "removed call to androidx/compose/foundation/layout/SpacerKt::Spacer";
        String click = "removed call to androidx/compose/material3/IconButtonKt::IconButton";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, "LyricsScreen.kt", "SyncStrip$lambda$0", draw)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, "LyricsScreen.kt", "SyncStrip$lambda$0", click)));

        String fix = "com/astrovm/crosstune/FixCenterKt";
        String emphasis = "removed call to com/astrovm/crosstune/FixCenterKt::emphasizeWords";
        String words = "removed call to androidx/compose/ui/text/AnnotatedString$Builder::append";
        assertTrue(AppMutationExclusions.matches(changedCall(fix, "FixCenter.kt", "bold", emphasis)));
        assertFalse(AppMutationExclusions.matches(changedCall(fix, "FixCenter.kt", "bold", words)));

        String widget = "com/astrovm/crosstune/CrosstuneWidgetKt";
        String gap = "removed call to androidx/glance/layout/SpacerKt::Spacer";
        String logo = "removed call to com/astrovm/crosstune/CrosstuneWidgetKt::Logo";
        assertTrue(AppMutationExclusions.matches(changedCall(widget, "CrosstuneWidget.kt", "WidgetContent$lambda$0$0", gap)));
        assertFalse(AppMutationExclusions.matches(changedCall(widget, "CrosstuneWidget.kt", "WidgetContent$lambda$0$0", logo)));
        assertFalse(AppMutationExclusions.matches(changedCall(widget, "CrosstuneWidget.kt", "Logo", gap)));

        String frame = "com/astrovm/crosstune/FloatingLyricsService$GestureFrame";
        String floating = "FloatingLyricsService.kt";
        String took = "replaced boolean return with true for " + frame + "::dispatchTouchEvent";
        String boundary = "changed conditional boundary";
        assertTrue(AppMutationExclusions.matches(changedCall(frame, floating, "dispatchTouchEvent", took)));
        assertFalse(AppMutationExclusions.matches(changedCall(frame, floating, "dispatchTouchEvent",
            "replaced boolean return with false for " + frame + "::dispatchTouchEvent")));
        assertTrue(AppMutationExclusions.matches(changedCall(frame, floating, "onMeasure", boundary)));
        assertFalse(AppMutationExclusions.matches(changedCall(frame, floating, "drag", boundary)));
        assertFalse(AppMutationExclusions.matches(changedCall("com/astrovm/crosstune/FloatingLyricsService", floating, "onMeasure", boundary)));

        String like = "com/astrovm/crosstune/AppAction";
        assertFalse(AppMutationExclusions.matches(changedCall(like, "Playback.kt", "getName", "replaced return value with \"\" for " + like + "::getName")));

        String sessions = "com/astrovm/crosstune/MediaSessionPlayback";
        String after = "(Ljava/util/List;Ljava/lang/Runnable;J)V";
        assertTrue(AppMutationExclusions.matches(changedCall(sessions, "Playback.kt", "scheduleQueueRefresh", after, boundary)));
        assertFalse(AppMutationExclusions.matches(changedCall(sessions, "Playback.kt", "scheduleQueueRefresh", after, "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(sessions, "Playback.kt", "scheduleQueueRefresh", "(Ljava/util/List;Ljava/lang/Runnable;)V", boundary)));
        assertFalse(AppMutationExclusions.matches(changedCall(sessions, "Playback.kt", "expireQueueWaits", after, boundary)));
    }

    private static MutationDetails changedCall(String owner, String file, String method, String change) {
        return changedCall(owner, file, method, "()V", change);
    }

    private static MutationDetails changedCall(String owner, String file, String method, String signature, String change) {
        Location location = Location.location(ClassName.fromString(owner), method, signature);
        return new MutationDetails(new MutationIdentifier(location, 1, "VOID_METHOD_CALLS"), file, change, LINE, 0);
    }

    @Test
    public void decorationsDoNotHideAButtonOrAnInstruction() {
        String pictures = "com/astrovm/crosstune/AndroidPicturesKt";
        String picture = "AndroidPictures.kt";
        String icon = "removed call to com/astrovm/crosstune/AndroidPicturesKt::AndroidAppIcon";
        String row = "removed call to com/astrovm/crosstune/AndroidPicturesKt::AndroidRow";
        assertTrue(AppMutationExclusions.matches(changedCall(pictures, picture, "AccessSwitch$lambda$0", icon)));
        assertFalse(AppMutationExclusions.matches(changedCall(pictures, picture, "AccessSwitch$lambda$0", row)));

        String bell = "com/astrovm/crosstune/ReminderBellKt";
        String file = "ReminderBell.kt";
        String glyph = "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc";
        String labelled = "(ILjava/lang/String;Landroidx/compose/foundation/layout/RowScope;Landroidx/compose/runtime/Composer;I)Lkotlin/Unit;";
        String unlabelled = "(ILjava/lang/String;Landroidx/compose/runtime/Composer;I)Lkotlin/Unit;";
        assertTrue(AppMutationExclusions.matches(changedCall(bell, file, "ReminderBell$lambda$6", labelled, glyph)));
        assertFalse(AppMutationExclusions.matches(changedCall(bell, file, "ReminderBell$lambda$7", unlabelled, glyph)));
    }

    @Test
    public void aGlyphBesideALabelIsNotTheSameAsTheSwitchOrTheOnlyIconOnAButton() {
        String screen = "com/astrovm/crosstune/LyricsScreenKt";
        String file = "LyricsScreen.kt";
        String icon = "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc";
        String toggle = "removed call to androidx/compose/material3/SwitchKt::Switch";
        String label = "removed call to com/astrovm/crosstune/ComponentsKt::LabelText";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "MenuSwitch", icon)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "MenuSwitch", toggle)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "MenuSwitch", label)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "FollowOffer$lambda$0", icon)));
    }

    @Test
    public void theLinesToChooseKeepTheirWordsAndTheSongsName() {
        String screen = "com/astrovm/crosstune/LyricsScreenKt";
        String file = "LyricsScreen.kt";
        String sheet = "ChooseLinesSheet$lambda$16";
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, sheet, "removed call to com/astrovm/crosstune/ComponentsKt::CoverArt-942rkJo")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, sheet, "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, sheet, "Replaced integer subtraction with addition")));

        String key = sheet + "$0$1$0$0";
        String keyed = "(Lcom/astrovm/crosstune/SongLine;)Ljava/lang/Object;";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, key, keyed, "replaced return value with null for " + screen + "::" + key)));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, sheet + "$0$1$0$2", "(Lcom/astrovm/crosstune/SavedLine;)Ljava/lang/Object;",
            "replaced return value with null for " + screen + "::" + sheet + "$0$1$0$2")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, sheet + "$0$1$0$1", keyed, "replaced return value with null for " + screen + "::" + sheet + "$0$1$0$1")));
    }

    @Test
    public void howABarToolLooksDoesNotExcludeItsStateOrAction() {
        String screen = "com/astrovm/crosstune/LyricsScreenKt";
        String file = "LyricsScreen.kt";
        String selected = "removed call to androidx/compose/ui/semantics/SemanticsPropertiesKt::setSelected";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "ListenAlongButton$lambda$3$0", "removed call to androidx/compose/ui/graphics/GraphicsLayerScope::setScaleX")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "BreathingButton$lambda$2$0$0$0", "removed call to androidx/compose/ui/graphics/GraphicsLayerScope::setAlpha")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "LitButton$lambda$0", "(Landroidx/compose/runtime/State;)J",
            "replaced long return with 0 for com/astrovm/crosstune/LyricsScreenKt::LitButton$lambda$0")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "LitButton$lambda$2$0", selected)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "BreathingButton$lambda$1$0", selected)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "ListenAlongButton$lambda$2", "(Landroidx/compose/runtime/State;)J",
            "replaced long return with 0 for com/astrovm/crosstune/LyricsScreenKt::ListenAlongButton$lambda$2")));

        // A button's own conditions are left in, as its selected state is one of them: only how it's colored is left out.
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "LitButton", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "BreathingButton$lambda$2", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "LitButton", "removed call to androidx/compose/material3/IconButtonKt::IconButton")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "BreathingButton$lambda$2", "removed call to androidx/compose/material3/IconKt::Icon-ww6aTOc")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "MenuAction$lambda$0$1", "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "VisualsButton", "negated conditional")));
    }

    @Test
    public void howTheSongSwipedLooksDoesNotExcludeWhereItGoesOrWhatItSkips() {
        String screen = "com/astrovm/crosstune/LyricsScreenKt";
        String drag = screen + "$LyricsHeader$2$2$1";
        String file = "LyricsScreen.kt";
        String layer = "LyricsHeader$lambda$9$2$0";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "LyricsHeader$lambda$2",
            "replaced Boolean return with True for com/astrovm/crosstune/LyricsScreenKt::LyricsHeader$lambda$2")));
        // Only its two answers: a change to how it's worked out stays in scope.
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "LyricsHeader$lambda$2", "negated conditional")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen + "$LyricsHeader$1$1", file, "invokeSuspend",
            "removed call to com/astrovm/crosstune/LyricsScreenKt::access$LyricsHeader$lambda$3")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, layer, "removed call to androidx/compose/ui/graphics/GraphicsLayerScope::setAlpha")));
        // A drag back to nothing, and one of just a quarter of the width, are caught: LyricsKeepScreenTest makes both.
        assertFalse(AppMutationExclusions.matches(changedCall(drag, file, "invoke$next", "changed conditional boundary")));
        assertFalse(AppMutationExclusions.matches(changedCall(drag + "$2$1", file, "invokeSuspend", "changed conditional boundary")));
        assertTrue(AppMutationExclusions.matches(changedCall(drag, file, "invoke$lambda$3", "removed call to androidx/compose/ui/input/pointer/PointerInputChange::consume")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, layer, "removed call to androidx/compose/ui/graphics/GraphicsLayerScope::setTranslationX")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "LyricsHeader$lambda$5",
            "replaced boolean return with true for com/astrovm/crosstune/LyricsScreenKt::LyricsHeader$lambda$5")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen + "$LyricsHeader$1$1", file, "invokeSuspend", "removed call to androidx/compose/animation/core/Animatable::snapTo")));
        assertFalse(AppMutationExclusions.matches(changedCall(drag, file, "invoke$lambda$3", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(drag, file, "invoke$lambda$3", "Replaced float division with multiplication")));
        assertFalse(AppMutationExclusions.matches(changedCall(drag + "$2$1", file, "invokeSuspend", "Replaced float multiplication with division")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "invokeSuspend", "changed conditional boundary")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "ReportOffer$lambda$5$0", "removed call to androidx/compose/ui/graphics/GraphicsLayerScope::setAlpha")));
        assertTrue(AppMutationExclusions.matches(changedCall("com/astrovm/crosstune/ComposableSingletons$LyricsScreenKt", file, "lambda__2130154271$lambda$0",
            "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc")));
    }

    @Test
    public void theLyricsWaitsCountAndLoadingLinesDoNotExcludeWhatStartsTheWaitOrWhatsSaid() {
        String screen = "com/astrovm/crosstune/LyricsScreenKt$LyricsScreen$12$1";
        String singletons = "com/astrovm/crosstune/ComposableSingletons$LyricsScreenKt";
        String file = "LyricsScreen.kt";
        String add = "Replaced integer addition with subtraction";
        assertTrue(AppMutationExclusions.matches(changedCall(screen + "$2$1$1", file, "invokeSuspend", add)));
        assertTrue(AppMutationExclusions.matches(changedCall(screen + "$3$1", file, "invoke-ZmokQxo", add)));
        assertTrue(AppMutationExclusions.matches(changedCall(singletons, file, "lambda__2089500128$lambda$0",
            "removed call to com/astrovm/crosstune/LyricsScreenKt::access$LoadingLines")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen + "$2$1$1", file, "invokeSuspend", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen + "$3$1", file, "invoke-ZmokQxo", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen + "$3$1", file, "invoke", add)));
        assertFalse(AppMutationExclusions.matches(changedCall("com/astrovm/crosstune/LyricsScreenKt", file, "invokeSuspend", add)));
        assertFalse(AppMutationExclusions.matches(changedCall(singletons, file, "lambda__2089500128$lambda$0",
            "removed call to com/astrovm/crosstune/LyricsScreenKt::access$LyricsMessage")));
        assertFalse(AppMutationExclusions.matches(changedCall("com/astrovm/crosstune/LyricsScreenKt$LyricsScreen$9", file,
            "invoke_ek8zF_U$lambda$0$2$0$8$1$0$0", "removed call to androidx/compose/ui/semantics/SemanticsPropertiesKt::setContentDescription")));
    }

    @Test
    public void howALineIsDrawnDoesNotExcludeHowBrightItIsOrItsChords() {
        String screen = "com/astrovm/crosstune/LyricsScreenKt";
        String file = "LyricsScreen.kt";
        String layer = "LyricLineText$lambda$4$0";
        String scaled = "removed call to androidx/compose/ui/graphics/GraphicsLayerScope::setScale";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, layer, scaled + "Y")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, layer, "removed call to androidx/compose/ui/graphics/GraphicsLayerScope::setCompositingStrategy-aDBOjCE")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, layer, scaled + "X")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, layer, "removed call to androidx/compose/ui/graphics/GraphicsLayerScope::setAlpha")));

        String bright = "(Ljava/lang/Integer;ZZ)F";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "lineAlpha", bright, "changed conditional boundary")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "lineAlpha", bright, "negated conditional")));

        String chords = "ChordedLine$lambda$14$0";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, chords, "Replaced float division with multiplication")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, chords, "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "ChordedLine$lambda$14$0$4", "Replaced float division with multiplication")));
        String cached = "(Landroidx/compose/ui/draw/CacheDrawScope;)Landroidx/compose/ui/draw/DrawResult;";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, chords, cached, "replaced return value with null for " + screen + "::" + chords)));
        String ruby = "RubyLine_jA1GFJw$lambda$7$0";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, ruby, cached, "replaced return value with null for " + screen + "::" + ruby)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, ruby, cached, "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "RubyLine_jA1GFJw$lambda$7$0$2", "replaced return value with null for " + screen + "::RubyLine_jA1GFJw$lambda$7$0$2")));

        String singletons = "com/astrovm/crosstune/ComposableSingletons$LyricsScreenKt";
        String songsLike = "lambda__584632552$lambda$0";
        assertTrue(AppMutationExclusions.matches(changedCall(singletons, file, songsLike, "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc")));
        assertFalse(AppMutationExclusions.matches(changedCall(singletons, file, songsLike, "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk")));
        String translation = "lambda__2020745791$lambda$0";
        assertTrue(AppMutationExclusions.matches(changedCall(singletons, file, translation, "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc")));
        assertFalse(AppMutationExclusions.matches(changedCall(singletons, file, "lambda__304170741$lambda$0", "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk")));
    }

    @Test
    public void settingsAndAlertGlyphsDoNotExcludeLabelsOrStateIndicators() {
        String settings = "com/astrovm/crosstune/SettingsScreenKt";
        String file = "SettingsScreen.kt";
        String icon = "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc";
        String text = "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk";
        assertTrue(AppMutationExclusions.matches(changedCall(settings, file, "PageRow", icon)));
        assertFalse(AppMutationExclusions.matches(changedCall(settings, file, "PageRow", text)));
        assertFalse(AppMutationExclusions.matches(changedCall(settings, file, "NoticeRow", icon)));
        assertTrue(AppMutationExclusions.matches(changedCall(settings, file, "ExactReminderRow$lambda$0$0", icon)));
        assertFalse(AppMutationExclusions.matches(changedCall(settings, file, "ExactReminderRow$lambda$0$0",
            "removed call to com/astrovm/crosstune/FixCenterKt::OneTapButton")));
        assertFalse(AppMutationExclusions.matches(changedCall(settings, file, "ChoiceRow", icon)));

        String screen = "com/astrovm/crosstune/CrosstuneScreenKt";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, "CrosstuneScreen.kt", "ErrorCard$lambda$1", icon)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, "CrosstuneScreen.kt", "ErrorCard$lambda$1", text)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, "CrosstuneScreen.kt", "PlaylistSongs$lambda$2", icon)));
    }

    @Test
    public void theHandoffLogoIsDecorativeButTheCoverAndStatusRemain() {
        String screen = "com/astrovm/crosstune/CrosstuneScreenKt";
        String file = "CrosstuneScreen.kt";
        String handoff = "Handoff$lambda$0$0$1";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, handoff, "removed call to com/astrovm/crosstune/ComponentsKt::AppLogo-rAjV9yQ")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, handoff, "removed call to com/astrovm/crosstune/ComponentsKt::CoverArt-942rkJo")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "Handoff$lambda$0", "removed call to androidx/compose/material3/ProgressIndicatorKt::LinearProgressIndicator-rIrjwxo")));
    }

    @Test
    public void thePlayersTintIsDecorativeButItsOtherStatesRemain() {
        String screen = "com/astrovm/crosstune/PlayerScreenKt";
        String file = "PlayerScreen.kt";
        String color = "(Landroidx/compose/runtime/State;)J";
        String zero = "replaced long return with 0 for " + screen + "::PlayerScreen$lambda$16";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "PlayerScreen$lambda$16", color, zero)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "PlayerScreen$lambda$20", "(Landroidx/compose/runtime/MutableState;)Ljava/lang/Boolean;",
            "replaced Boolean return with True for " + screen + "::PlayerScreen$lambda$20")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "PlayerProgress$lambda$1", color,
            "replaced long return with 0 for " + screen + "::PlayerProgress$lambda$1")));
    }

    @Test
    public void theMainScreensLabelledGlyphsAndStandInsAreLeftOutButItsWordsIconsAndSwipeAreNot() {
        String screen = "com/astrovm/crosstune/CrosstuneScreenKt";
        String file = "CrosstuneScreen.kt";
        String glyph = "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc";
        String text = "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "DestinationPicker$lambda$1", glyph)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "DestinationPicker$lambda$1", text)));
        // The Recent row's play glyph is all its button shows, and the bin is what a swipe shows it does: both in scope.
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "HistoryRow$lambda$2$3$3", glyph)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "RemoveBackground", glyph)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "SongSearchSheet$lambda$2", glyph)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "PlaylistSongs$lambda$2", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "RemoveBackground", "negated conditional")));
        String box = "removed call to androidx/compose/foundation/layout/BoxKt::Box";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "ResultMissingBanner$lambda$0", box)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "ResultMissingBanner$lambda$0", "removed call to com/astrovm/crosstune/CrosstuneScreenKt::DestinationIcon-6a0pyJM")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "ResultMissingBanner", box)));
        String singletons = "com/astrovm/crosstune/ComposableSingletons$CrosstuneScreenKt";
        assertTrue(AppMutationExclusions.matches(changedCall(singletons, file, "lambda_603765026$lambda$0", glyph)));
        assertTrue(AppMutationExclusions.matches(changedCall(singletons, file, "lambda__1712586204$lambda$0", glyph)));
        assertFalse(AppMutationExclusions.matches(changedCall(singletons, file, "lambda__809978783$lambda$0", text)));
        assertFalse(AppMutationExclusions.matches(changedCall(singletons, file, "lambda_603765026$lambda$0", text)));
        // A stand-in's answer is left out only for the two that answer false, and only that way.
        String actions = "com/astrovm/crosstune/ScreenActions";
        assertTrue(AppMutationExclusions.matches(changedCall(actions, file, "_init_$lambda$37", "replaced boolean return with true for com/astrovm/crosstune/ScreenActions::_init_$lambda$37")));
        assertTrue(AppMutationExclusions.matches(changedCall(actions, file, "_init_$lambda$39", "replaced boolean return with true for com/astrovm/crosstune/ScreenActions::_init_$lambda$39")));
        assertFalse(AppMutationExclusions.matches(changedCall(actions, file, "_init_$lambda$38", "replaced boolean return with true for com/astrovm/crosstune/ScreenActions::_init_$lambda$38")));
        assertFalse(AppMutationExclusions.matches(changedCall(actions, file, "_init_$lambda$37", "replaced boolean return with false for com/astrovm/crosstune/ScreenActions::_init_$lambda$37")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "_init_$lambda$37", "replaced boolean return with true for com/astrovm/crosstune/ScreenActions::_init_$lambda$37")));
        // A swiped Recent row's background is in scope, as the row is.
        String swiped = "(Landroidx/compose/material3/SwipeToDismissBoxState;Landroidx/compose/foundation/layout/RowScope;Landroidx/compose/runtime/Composer;I)Lkotlin/Unit;";
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "HistoryRow$lambda$0", swiped, "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "HistoryRow$lambda$0", swiped, "removed call to com/astrovm/crosstune/CrosstuneScreenKt::RemoveBackground")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "HistoryRow$lambda$2", "negated conditional")));
    }

    @Test
    public void theAllSongsRowsRuleAndGlyphAreDecorationButASwipedRowsBackgroundIsNot() {
        String list = "com/astrovm/crosstune/PracticeListKt";
        String file = "PracticeList.kt";
        String swiped = "(Landroidx/compose/material3/SwipeToDismissBoxState;Landroidx/compose/foundation/layout/RowScope;Landroidx/compose/runtime/Composer;I)Lkotlin/Unit;";
        String row = "(Lcom/astrovm/crosstune/PracticeSong;Lcom/astrovm/crosstune/ScreenActions;Landroidx/compose/runtime/Composer;I)Lkotlin/Unit;";
        String under = "removed call to com/astrovm/crosstune/CrosstuneScreenKt::RemoveBackground";
        // The error color and the bin are the only sign of what the swipe does before it's done.
        assertFalse(AppMutationExclusions.matches(changedCall(list, file, "PracticeList$lambda$19$1$1", swiped, under)));
        assertFalse(AppMutationExclusions.matches(changedCall(list, file, "PracticeList$lambda$19$1$1", swiped, "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(list, file, "PracticeList$lambda$19$1$3$3", row, "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(list, file, "PracticeList$lambda$19$1$3$3", row, "removed call to com/astrovm/crosstune/ComponentsKt::CoverArt-942rkJo")));
        String rule = "removed call to androidx/compose/material3/DividerKt::HorizontalDivider-9IZ8Weo";
        assertTrue(AppMutationExclusions.matches(changedCall(list, file, "PracticeList$lambda$19", rule)));
        assertFalse(AppMutationExclusions.matches(changedCall(list, file, "PracticeRow", rule)));
        String singletons = "com/astrovm/crosstune/ComposableSingletons$PracticeListKt";
        String glyph = "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc";
        assertTrue(AppMutationExclusions.matches(changedCall(singletons, file, "lambda_1726700978$lambda$0", glyph)));
        assertFalse(AppMutationExclusions.matches(changedCall(singletons, file, "lambda_1062934024$lambda$0", glyph)));
    }

    @Test
    public void theGlyphsBesideTheKindsButtonsAreDecorationButAKindsLitLookAndSwitchAreNot() {
        String glyph = "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc";
        String kinds = "com/astrovm/crosstune/CardTypesPanelKt";
        String panel = "CardTypesPanel.kt";
        // Lit and outlined is how a kind shows it's on, without a word.
        assertFalse(AppMutationExclusions.matches(changedCall(kinds, panel, "KindFrame", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(kinds, panel, "KindRow$lambda$0", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(kinds, panel, "KindFrame", "removed call to androidx/compose/material3/SurfaceKt::Surface-T9BRK9s")));
        String beside = "com/astrovm/crosstune/ComposableSingletons$CardTypesPanelKt";
        String space = "removed call to androidx/compose/foundation/layout/SpacerKt::Spacer";
        assertTrue(AppMutationExclusions.matches(changedCall(beside, panel, "lambda__1234963824$lambda$0", glyph)));
        assertTrue(AppMutationExclusions.matches(changedCall(beside, panel, "lambda__1234963824$lambda$0", space)));
        assertTrue(AppMutationExclusions.matches(changedCall(beside, panel, "lambda_1469252700$lambda$0", glyph)));
        assertFalse(AppMutationExclusions.matches(changedCall(beside, panel, "lambda_1469252700$lambda$0", "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk")));
        assertFalse(AppMutationExclusions.matches(changedCall(beside, panel, "lambda__1103628282$lambda$0", glyph)));
    }

    @Test
    public void thePracticeScreensGlyphsRuleAndBarHeightsAreDecorationButItsBarsGradesAndWordsAreNot() {
        String screen = "com/astrovm/crosstune/PracticeScreenKt";
        String file = "PracticeScreen.kt";
        String icon = "removed call to androidx/compose/material3/IconKt::Icon-ww6aTOc";
        String text = "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk";
        String space = "removed call to androidx/compose/foundation/layout/SpacerKt::Spacer";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "CaughtUp", icon)));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "Done$lambda$0", icon)));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "Done$lambda$0", space)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "Done$lambda$0", text)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "PracticeScreen$lambda$11", space)));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "Done$lambda$1$1$0$0", "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "Done$lambda$1$1$0$0", "removed call to com/astrovm/crosstune/ComponentsKt::CoverArt-942rkJo")));
        String rule = "removed call to androidx/compose/material3/DividerKt::HorizontalDivider-9IZ8Weo";
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "CardFace", rule)));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "CardFace", "negated conditional")));
        // The bars are what shows a line plays, so a change that leaves none is in scope; how high one is at a moment isn't.
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "Bars-kHDZbjc", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "Bars-kHDZbjc", "removed call to androidx/compose/foundation/layout/BoxKt::Box")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "Bars-kHDZbjc", "changed conditional boundary")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "Bars-kHDZbjc", "Replaced integer multiplication with division")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "Bars_kHDZbjc$lambda$0$0$0", "replaced float return with 0.0f for com/astrovm/crosstune/PracticeScreenKt::Bars_kHDZbjc$lambda$0$0$0")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "SoundButton", "negated conditional")));
        assertTrue(AppMutationExclusions.matches(changedCall(screen, file, "Grades$lambda$1", "changed conditional boundary")));
        assertFalse(AppMutationExclusions.matches(changedCall(screen, file, "Grades$lambda$1", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall("com/astrovm/crosstune/OtherKt", file, "CaughtUp", icon)));
    }

    @Test
    public void aTestAccessorDoesNotExcludeTheAppsAccessToTheSameValue() {
        String activity = "com/astrovm/crosstune/MainActivity";
        String file = "MainActivity.kt";
        String zero = "replaced long return with 0";
        assertTrue(AppMutationExclusions.matches(changedCall(activity + "$Companion", file, "getLyricsBusyPauseMs$app", "()J", zero)));
        assertFalse(AppMutationExclusions.matches(changedCall(activity, file, "access$getLyricsBusyPauseMs$cp", "()J", zero)));
    }

    @Test
    public void androidDrawingBehindSystemBarsDoesNotHideActivityStartupWork() {
        String activity = "com/astrovm/crosstune/MainActivity";
        String file = "MainActivity.kt";
        String signature = "(Landroid/os/Bundle;)V";
        String bars = "removed call to androidx/activity/EdgeToEdge::enable$default";
        String open = "removed call to com/astrovm/crosstune/MainViewModel::resolveIncoming";
        assertTrue(AppMutationExclusions.matches(changedCall(activity, file, "onCreate", signature, bars)));
        assertFalse(AppMutationExclusions.matches(changedCall(activity, file, "onCreate", signature, open)));
        assertFalse(AppMutationExclusions.matches(changedCall(activity, file, "onStart", "()V", bars)));
    }

    @Test
    public void aTestOnlyPackageLookupDoesNotHideTheLookupUsedByTheApp() {
        String owner = "com/astrovm/crosstune/DestinationStore";
        String file = "Destinations.kt";
        String signature = "(Ljava/lang/String;)Z";
        String returnsFalse = "replaced boolean return with false for " + owner + "::";
        assertTrue(AppMutationExclusions.matches(changedCall(owner, file, "_init_$lambda$1", signature, returnsFalse + "_init_$lambda$1")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "offered$lambda$0", signature, returnsFalse + "offered$lambda$0")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "_init_$lambda$0", signature, returnsFalse + "_init_$lambda$0")));
    }

    @Test
    public void unusedReportGettersDoNotExcludeTheWireFormatOrLiveGetters() {
        String file = "Feedback.kt";
        String report = "com/astrovm/crosstune/Report";
        String text = "()Ljava/lang/String;";
        String empty = "replaced return value with \"\"";
        assertTrue(AppMutationExclusions.matches(changedCall(report, file, "getVersion", text, empty)));
        assertTrue(AppMutationExclusions.matches(changedCall(report, file, "getTimed", "()Z", "replaced Boolean return with False")));
        assertFalse(AppMutationExclusions.matches(changedCall(report, file, "getAndroid", text, empty)));
        assertFalse(AppMutationExclusions.matches(changedCall(report, file, "getApp", text, empty)));
        assertFalse(AppMutationExclusions.matches(changedCall(report, file, "json", text, empty)));
        assertFalse(AppMutationExclusions.matches(changedCall(report + "Sender", file, "getVersion", text, empty)));
    }

    @Test
    public void feedbackDecorationDoesNotHideTheDialogWordsOrSendingProgress() {
        String file = "Feedback.kt";
        String owner = "com/astrovm/crosstune/FeedbackKt";
        String singleton = "com/astrovm/crosstune/ComposableSingletons$FeedbackKt";
        String icon = "removed call to com/astrovm/crosstune/ComponentsKt::AppIcon-ww6aTOc";
        String label = "removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk";
        String progress = "removed call to androidx/compose/material3/ProgressIndicatorKt::CircularProgressIndicator";
        assertTrue(AppMutationExclusions.matches(changedCall(singleton, file, "lambda_1839583395$lambda$0", "()V", icon)));
        assertFalse(AppMutationExclusions.matches(changedCall(singleton, file, "lambda__1982783119$lambda$0", "()V", label)));
        assertTrue(AppMutationExclusions.matches(changedCall(owner, file, "SendDialog$lambda$2$1", "()V", icon)));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "SendDialog$lambda$2$1", "()V", label)));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "SendDialog$lambda$2$1", "()V", progress)));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "SendDialog$lambda$0", "()V", icon)));
    }

    @Test
    public void theUnusedDelegateHelperDoesNotExcludeReadingOrWritingScreenState() {
        String model = "com/astrovm/crosstune/MainViewModel";
        String file = "MainViewModel.kt";
        String uiState = "Lcom/astrovm/crosstune/UiState;";
        String reflection = "(L" + model + ";)Ljava/lang/Object;";
        String nullReturn = "replaced return value with null for " + model + "::";
        assertTrue(AppMutationExclusions.matches(changedCall(model, file, "getUiState$delegate", reflection, nullReturn + "getUiState$delegate")));
        assertFalse(AppMutationExclusions.matches(changedCall(model, file, "getUiState", "()" + uiState, nullReturn + "getUiState")));
        assertFalse(AppMutationExclusions.matches(changedCall(model, file, "setUiState", "(" + uiState + ")V", "removed call to androidx/compose/runtime/MutableState::setValue")));
    }

    @Test
    public void equivalentBoundariesDoNotHideTheRestOfTheirMethod() {
        String timings = "com/astrovm/crosstune/BorrowedTimings";
        String timeAt = "(ILjava/util/List;)J";
        String boundary = "changed conditional boundary";
        assertTrue(AppMutationExclusions.matches(changedCall(timings, "BorrowedTimings.kt", "timeAt", timeAt, boundary)));
        assertFalse(AppMutationExclusions.matches(changedCall(timings, "BorrowedTimings.kt", "timeAt", timeAt, "Replaced integer subtraction with addition")));
        assertFalse(AppMutationExclusions.matches(changedCall(timings, "BorrowedTimings.kt", "lineUp", "(Ljava/lang/String;Ljava/lang/String;)[I", boundary)));
        String shazam = "com/astrovm/crosstune/ShazamSignature";
        String peaks = "([[D[[DIILjava/util/Map;)V";
        assertTrue(AppMutationExclusions.matches(at(changedCall(shazam, "ShazamSignature.kt", "pickPeaks", peaks, boundary), 90)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(shazam, "ShazamSignature.kt", "pickPeaks", peaks, boundary), 92)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(shazam, "ShazamSignature.kt", "pickPeaks", peaks, "negated conditional"), 90)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(shazam, "ShazamSignature.kt", "peaks", "([S)Ljava/util/Map;", boundary), 76)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(shazam, "ShazamSignature.kt", "peaks", "([S)Ljava/util/Map;", boundary), 90)));
        String choices = "com/astrovm/crosstune/ChoicesKt";
        String apps = "(Lcom/astrovm/crosstune/UiState;Landroidx/compose/runtime/Composer;I)Ljava/util/List;";
        assertTrue(AppMutationExclusions.matches(changedCall(choices, "Choices.kt", "appsToStop", apps, boundary)));
        assertFalse(AppMutationExclusions.matches(changedCall(choices, "Choices.kt", "appsToStop", apps, "negated conditional")));
        String icon = "(Ljava/lang/String;FLandroidx/compose/runtime/Composer;II)V";
        assertTrue(AppMutationExclusions.matches(changedCall(choices, "Choices.kt", "PackageIcon-rAjV9yQ", icon, "removed call to androidx/compose/foundation/ImageKt::Image-5h-nEew")));
        assertFalse(AppMutationExclusions.matches(changedCall(choices, "Choices.kt", "StepProgress", "(IILandroidx/compose/runtime/Composer;I)V",
            "removed call to androidx/compose/material3/ProgressIndicatorKt::LinearProgressIndicator-GJbTh5U")));
        String names = "com/astrovm/crosstune/SongNames";
        String words = "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z";
        assertTrue(AppMutationExclusions.matches(at(changedCall(names, "SongNames.kt", "titleWordsMatch", words, boundary), 1278)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(names, "SongNames.kt", "titleWordsMatch", words, boundary), 1144)));
        // The loop must stop before the end. A one-letter lead still reads a character when the boundary changes.
        assertFalse(AppMutationExclusions.matches(at(changedCall(names, "SongNames.kt", "firstBeforeJoiner", "(Ljava/lang/String;)Ljava/lang/String;", boundary), 1807)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(names, "SongNames.kt", "wordsMatch", "(Ljava/lang/String;Ljava/lang/String;)Z", boundary), 1278)));
        String timing = "com/astrovm/crosstune/SungTiming";
        String chain = "(Ljava/util/List;Ljava/util/Map;)Ljava/util/List;";
        String found = "(Ljava/util/List;Ljava/util/List;)Ljava/util/List;";
        String alike = "(Ljava/lang/String;Ljava/lang/String;)D";
        assertTrue(AppMutationExclusions.matches(at(changedCall(timing, "SungTiming.kt", "backed", chain, boundary), 380)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(timing, "SungTiming.kt", "found", found, boundary), 466)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(timing, "SungTiming.kt", "likeness", alike, boundary), 684)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(timing, "SungTiming.kt", "likeness", alike, boundary), 687)));
        // Their other boundaries, and other changes on those lines, are still listed.
        assertFalse(AppMutationExclusions.matches(at(changedCall(timing, "SungTiming.kt", "backed", chain, boundary), 383)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(timing, "SungTiming.kt", "found", found, boundary), 475)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(timing, "SungTiming.kt", "likeness", alike, boundary), 680)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(timing, "SungTiming.kt", "found", found, "negated conditional"), 466)));
        String parsers = "com/astrovm/crosstune/MetadataParsers";
        String text = "(Ljava/lang/String;)Ljava/lang/String;";
        assertTrue(AppMutationExclusions.matches(at(changedCall(parsers, "MetadataParsers.kt", "beforeDescription", text, boundary), 522)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(parsers, "MetadataParsers.kt", "beforeItInJapanese", text, boundary), 753)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(parsers, "MetadataParsers.kt", "beforeItInJapanese", text, boundary), 755)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(parsers, "MetadataParsers.kt", "beforeDescription", text, boundary), 520)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(parsers, "MetadataParsers.kt", "beforeDescription", text, boundary), 523)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(parsers, "MetadataParsers.kt", "beforeItInJapanese", text, "negated conditional"), 753)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(parsers, "MetadataParsers.kt", "splitBy", text, boundary), 522)));
        String sheets = "com/astrovm/crosstune/ChordSheets";
        String letterAt = "(Ljava/lang/String;IZ)I";
        String offsets = "(Ljava/lang/String;)[J";
        assertTrue(AppMutationExclusions.matches(at(changedCall(sheets, "Chords.kt", "letterAt", letterAt, boundary), 412)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(sheets, "Chords.kt", "letterAt", letterAt, boundary), 414)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(sheets, "Chords.kt", "estimatedOffsets", offsets, boundary), 883)));
        assertTrue(AppMutationExclusions.matches(at(changedCall(sheets + "$Letters", "Chords.kt", "key", "(C)C", boundary), 933)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(sheets, "Chords.kt", "letterAt", letterAt, boundary), 413)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(sheets, "Chords.kt", "letterAt", letterAt, "negated conditional"), 412)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(sheets, "Chords.kt", "key", "(C)C", boundary), 933)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(sheets + "$Letters", "Chords.kt", "firstOf", "(I)I", boundary), 933)));
        String listener = "com/astrovm/crosstune/SingingListener";
        String hear = "(Ljava/lang/String;Lkotlin/jvm/functions/Function2;Lkotlin/coroutines/Continuation;)Ljava/lang/Object;";
        String nullHear = "replaced return value with null for com/astrovm/crosstune/SingingListener::hear";
        assertTrue(AppMutationExclusions.matches(at(changedCall(listener, "SungWords.kt", "hear", hear, nullHear), 182)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(listener, "SungWords.kt", "hear", hear, nullHear), 150)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(listener, "SungWords.kt", "hear", hear, "negated conditional"), 182)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(listener, "SungWords.kt", "hearAgain", hear, nullHear), 182)));
    }

    /** A mutant at [index] of [line] in [method] of [owner], in [file]. */
    private static MutationDetails indexed(String owner, String file, String method, String change, int line, int index) {
        Location location = Location.location(ClassName.fromString(owner), method, "()V");
        return new MutationDetails(new MutationIdentifier(location, index, "CONDITIONALS_BOUNDARY"), file, change, line, 0);
    }

    /** Each rule for one place holds for its own change there, and for none that differs from it in one way. */
    @Test
    public void eachRuleForOnePlaceHoldsForItsOwnChangeAlone() {
        String boundary = "changed conditional boundary";
        String negated = "negated conditional";
        String added = "Replaced integer addition with subtraction";
        String always = "replaced boolean return with true for com/astrovm/crosstune/SongNames::beginsWith";
        String radio = "com/astrovm/crosstune/RadioGarden";
        String notes = "com/astrovm/crosstune/SongNames$RecordingNotes";
        String names = "com/astrovm/crosstune/SongNames";
        String timing = "com/astrovm/crosstune/SungTiming";
        String chain = "com/astrovm/crosstune/SungTiming$ChainScores";
        Object[][] cases = {
            // owner, file, method, change, line, index, and whether it's left out
            {radio, "RadioGarden.kt", "isKana", boundary, 181, 5, true},
            {radio + "Kt", "RadioGarden.kt", "isKana", boundary, 181, 5, false},
            {radio, "RadioGarden.kt", "isLetter", boundary, 181, 5, false},
            {radio, "RadioGarden.kt", "isKana", negated, 181, 5, false},
            {radio, "RadioGarden.kt", "isKana", boundary, 180, 5, false},
            {notes, "SongNames.kt", "location", boundary, 1452, 7, true},
            {notes, "SongNames.kt", "location", added, 1452, 5, true},
            {notes, "SongNames.kt", "location", added, 1452, 12, false},
            {notes, "SongNames.kt", "location", boundary, 1452, 14, false},
            {notes, "SongNames.kt", "location", negated, 1452, 7, false},
            {notes, "SongNames.kt", "location", boundary, 1453, 1, false},
            {notes, "SongNames.kt", "descriptor", boundary, 1457, 1, true},
            {notes, "SongNames.kt", "descriptor", negated, 1457, 1, false},
            {notes, "SongNames.kt", "descriptor", boundary, 1458, 1, false},
            {notes, "SongNames.kt", "language", boundary, 1471, 1, true},
            {notes, "SongNames.kt", "language", negated, 1471, 1, false},
            {notes, "SongNames.kt", "language", boundary, 1472, 1, false},
            {notes, "SongNames.kt", "<init>", negated, 1382, 376, true},
            {notes, "SongNames.kt", "<init>", negated, 1382, 377, false},
            {notes, "SongNames.kt", "<init>", negated, 1383, 409, true},
            {notes, "SongNames.kt", "<init>", negated, 1383, 410, false},
            {notes, "SongNames.kt", "<init>", negated, 1384, 409, false},
            {notes, "SongNames.kt", "<init>", boundary, 1396, 473, true},
            {notes, "SongNames.kt", "<init>", boundary, 1396, 474, false},
            {notes, "SongNames.kt", "<init>", boundary, 1397, 473, false},
            {notes, "SongNames.kt", "<init>", added, 1396, 473, false},
            {notes, "SongNames.kt", "<init>", added, 1407, 595, true},
            {notes, "SongNames.kt", "<init>", added, 1407, 579, false},
            {notes, "SongNames.kt", "<init>", boundary, 1407, 595, false},
            {names, "SongNames.kt", "addNote", boundary, 1328, 1, true},
            {names, "SongNames.kt", "addNote", negated, 1328, 1, false},
            {names, "SongNames.kt", "addNote", boundary, 1329, 1, false},
            {names, "SongNames.kt", "beginsWith", always, 187, 1, true},
            {names, "SongNames.kt", "beginsWith", always.replace("true", "false"), 187, 1, false},
            {names, "SongNames.kt", "beginsWith", always, 188, 1, false},
            {names, "SongNames.kt", "mayNameEdition", always.replace("beginsWith", "mayNameEdition"), 299, 124, true},
            {names, "SongNames.kt", "mayNameEdition", always.replace("beginsWith", "mayNameEdition"), 298, 124, false},
            {names, "SongNames.kt", "mayNameEdition", always.replace("true", "false").replace("beginsWith", "mayNameEdition"), 299, 124, false},
            {timing + "Kt", "SungTiming.kt", "found", boundary, 466, 1, false},
            {chain, "SungTiming.kt", "better", boundary, 371, 37, true},
            {chain, "SungTiming.kt", "worse", boundary, 371, 37, false},
            {chain, "SungTiming.kt", "better", boundary, 370, 37, false},
            {chain, "SungTiming.kt", "better", boundary, 371, 36, false},
            {timing, "SungTiming.kt", "foundAgainInstead", boundary, 225, 84, true},
            {timing, "SungTiming.kt", "foundAgainInstead", boundary, 225, 83, false},
            {timing, "SungTiming.kt", "foundAgainInstead", boundary, 224, 84, false},
        };
        for (Object[] place : cases) {
            MutationDetails mutation = indexed((String) place[0], (String) place[1], (String) place[2], (String) place[3], (int) place[4], (int) place[5]);
            assertEquals(Arrays.toString(place), place[6], AppMutationExclusions.matches(mutation));
        }
    }

    @Test
    public void aRuleForOneChangeOnALineLeavesTheSameChangeElsewhereOnTheLineIn() {
        String notes = "com/astrovm/crosstune/SongNames$RecordingNotes";
        String unknown = "languageUnknown_delegate$lambda$0";
        String added = "Replaced integer addition with subtraction";
        assertTrue(AppMutationExclusions.matches(indexed(notes, "SongNames.kt", unknown, added, 1388, 55)));
        // The next place's count, not the count added to it.
        assertFalse(AppMutationExclusions.matches(indexed(notes, "SongNames.kt", unknown, added, 1388, 33)));
        String names = "com/astrovm/crosstune/SongNames";
        String negated = "negated conditional";
        assertTrue(AppMutationExclusions.matches(indexed(names, "SongNames.kt", "mayNameEdition", negated, 296, 45)));
        assertFalse(AppMutationExclusions.matches(indexed(names, "SongNames.kt", "mayNameEdition", negated, 296, 34)));
        String timing = "com/astrovm/crosstune/SungTiming";
        String boundary = "changed conditional boundary";
        assertTrue(AppMutationExclusions.matches(indexed(timing, "SungTiming.kt", "distinctWordStarts$app", boundary, 452, 294)));
        assertFalse(AppMutationExclusions.matches(indexed(timing, "SungTiming.kt", "distinctWordStarts$app", boundary, 452, 273)));
    }

    /** The same mutant, on [line] of its file. */
    private static MutationDetails reading(String owner, String method, String change, int line, int index) {
        Location location = Location.location(ClassName.fromString(owner), method, "()V");
        return new MutationDetails(new MutationIdentifier(location, index, "CONDITIONALS_BOUNDARY"), "Readings.kt", change, line, 0);
    }

    @Test
    public void onlyTheReadingsMutantsThatChangeNothingAreLeftOut() {
        String readings = "com/astrovm/crosstune/Readings";
        String boundary = "changed conditional boundary";
        String[][] same = {
            {"okurigana", "1023"}, {"okurigana", "1026"}, {"ipadicPieces", "808"}, {"mixed", "1349"}, {"mixed", "1354"},
            {"knownToday", "1171"}, {"withGiven", "1503"}, {"drawnAuxiliaryHead", "877"}
        };
        for (String[] at : same) {
            assertTrue(at[0], AppMutationExclusions.matches(reading(readings, at[0], boundary, Integer.parseInt(at[1]), 1)));
            assertFalse(at[0], AppMutationExclusions.matches(reading(readings, at[0], boundary, Integer.parseInt(at[1]) + 1, 1)));
            assertFalse(at[0], AppMutationExclusions.matches(reading(readings, at[0], "negated conditional", Integer.parseInt(at[1]), 1)));
        }
        String added = "Replaced integer addition with subtraction";
        assertTrue(AppMutationExclusions.matches(reading(readings, "writtenToday", added, 1144, 1)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "writtenToday", added, 1145, 1)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "writtenToday", boundary, 1144, 1)));
        // On these lines only the one comparison is left out: the other boundary there changes what is read.
        assertTrue(AppMutationExclusions.matches(reading(readings, "spelled", boundary, 1324, 57)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "spelled", boundary, 1324, 61)));
        assertTrue(AppMutationExclusions.matches(reading(readings, "spelled", boundary, 1327, 110)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "spelled", boundary, 1327, 57)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "spelled", boundary, 1328, 110)));
        assertTrue(AppMutationExclusions.matches(reading(readings, "said$lambda$3", boundary, 3964, 23)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "said$lambda$3", boundary, 3964, 19)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "said$lambda$3", boundary, 3965, 23)));
        // Only the step of one at least: another change on its line stays in scope.
        assertTrue(AppMutationExclusions.matches(reading(readings, "shiftedRead", added, 2205, 64)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "shiftedRead", added, 2205, 63)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "shiftedRead", boundary, 2205, 64)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "shiftedRead", added, 2206, 64)));
        assertTrue(AppMutationExclusions.matches(reading(readings, "romaji", added, 3826, 187)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "romaji", added, 3826, 183)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "romaji", boundary, 3826, 187)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "romaji", added, 3827, 187)));
        // The stem search changed. Its old boundaries must run again.
        assertFalse(AppMutationExclusions.matches(reading(readings, "voicedTariStem", boundary, 2520, 261)));
        // Another class in the file, and another method, keep theirs.
        assertFalse(AppMutationExclusions.matches(reading("com/astrovm/crosstune/LineReading", "okurigana", boundary, 1023, 1)));
        assertTrue(AppMutationExclusions.matches(reading(readings, "isKana", boundary, 3783, 8)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "isKana", boundary, 3783, 26)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "isKana", boundary, 3784, 8)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "isKana", "negated conditional", 3783, 8)));
        String subtracted = "Replaced integer subtraction with addition";
        assertTrue(AppMutationExclusions.matches(reading(readings, "withGiven", subtracted, 1498, 136)));
        assertTrue(AppMutationExclusions.matches(reading(readings, "withGiven", subtracted, 1498, 144)));
        // The middle subtraction, what is cut already, is caught: ReadingsTest's readings in brackets throw with it.
        assertFalse(AppMutationExclusions.matches(reading(readings, "withGiven", subtracted, 1498, 143)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "withGiven", subtracted, 1499, 136)));
        assertFalse(AppMutationExclusions.matches(reading(readings, "withGiven", added, 1498, 136)));
        String[][] edges = {{"modernPiece", "1237"}, {"classical", "2862"}, {"stemOfVerb", "2989"}};
        for (String[] at : edges) {
            int line = Integer.parseInt(at[1]);
            assertTrue(at[0], AppMutationExclusions.matches(reading(readings, at[0], boundary, line, 551)));
            assertTrue(at[0], AppMutationExclusions.matches(reading(readings, at[0], boundary, line, 12)));
            assertFalse(at[0], AppMutationExclusions.matches(reading(readings, at[0], boundary, line + 1, 551)));
            assertFalse(at[0], AppMutationExclusions.matches(reading(readings, at[0], "negated conditional", line, 551)));
            assertFalse(at[0], AppMutationExclusions.matches(reading(readings, "spelled", boundary, line, 551)));
        }
    }

    @Test
    public void onlyTheLostLetterBoundaryAtDelIsLeftOutOfTheLyricsFinder() {
        assertTrue(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinderKt", "isLostLetter", "changed conditional boundary", 548)));
        assertFalse(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinderKt", "isLostLetter", "negated conditional", 548)));
        assertFalse(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinderKt", "isLostLetter", "changed conditional boundary", 549)));
        assertFalse(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinderKt", "inCaseOf", "changed conditional boundary", 548)));
        assertTrue(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinderKt", "inCaseOf", "changed conditional boundary", 563, 184)));
        // The capitals' own boundary on the line before, and another index on the line, change what is read.
        assertFalse(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinderKt", "inCaseOf", "changed conditional boundary", 562, 114)));
        assertFalse(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinderKt", "inCaseOf", "changed conditional boundary", 563, 178)));
        assertFalse(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinderKt", "inCaseOf", "negated conditional", 563, 184)));
        assertFalse(AppMutationExclusions.matches(lyricsFinder("com/astrovm/crosstune/LyricsFinder", "isLostLetter", "changed conditional boundary", 548)));
    }

    private static MutationDetails lyricsFinder(String owner, String method, String change, int line) {
        return lyricsFinder(owner, method, change, line, 7);
    }

    private static MutationDetails lyricsFinder(String owner, String method, String change, int line, int index) {
        Location location = Location.location(ClassName.fromString(owner), method, "(C)Z");
        return new MutationDetails(new MutationIdentifier(location, index, "CONDITIONALS_BOUNDARY"), "LyricsFinder.kt", change, line, 0);
    }

    private static MutationDetails at(MutationDetails mutation, int line) {
        return new MutationDetails(mutation.getId(), mutation.getFilename(), mutation.getDescription(), line, 0);
    }

    @Test
    public void theDroppedJobOfWatchingWhatPlaysDoesNotExcludeItsWork() {
        String file = "MainViewModel.kt";
        String scope = "com/astrovm/crosstune/MainViewModel$watchPlayingNow$2";
        String resume = "(Ljava/lang/Object;)Ljava/lang/Object;";
        String nullReturn = "replaced return value with null for " + scope + "::invokeSuspend";
        assertTrue(AppMutationExclusions.matches(changedCall(scope, file, "invokeSuspend", resume, nullReturn)));
        assertFalse(AppMutationExclusions.matches(changedCall(scope + "$1$1", file, "invokeSuspend", resume, "replaced return value with null for " + scope + "$1$1::invokeSuspend")));
        assertFalse(AppMutationExclusions.matches(changedCall(scope, file, "invokeSuspend", resume, "removed call to kotlinx/coroutines/BuildersKt::launch$default")));
        assertFalse(AppMutationExclusions.matches(changedCall(scope, file, "create", "(Ljava/lang/Object;Lkotlin/coroutines/Continuation;)Lkotlin/coroutines/Continuation;", nullReturn)));
    }

    @Test
    public void changesToRecentAndUndoAreTested() {
        String model = "com/astrovm/crosstune/MainViewModel";
        String change = "removed call to com/astrovm/crosstune/MainViewModel::setUiState";
        assertFalse(AppMutationExclusions.matches(changedCall(model, "MainViewModel.kt", "clearHistory", change)));
        assertFalse(AppMutationExclusions.matches(changedCall(model, "MainViewModel.kt", "removeHistoryEntry", "(Lcom/astrovm/crosstune/HistoryEntry;)V", change)));
        assertFalse(AppMutationExclusions.matches(changedCall(model, "MainViewModel.kt", "undoClearHistory", change)));
    }

    @Test
    public void onlyTheMatchersEquivalentMutantsAreExcluded() {
        String matcher = "com/astrovm/crosstune/ExactMatcher";
        String file = "ExactMatcher.kt";
        String boundary = "changed conditional boundary";
        String negated = "negated conditional";
        for (int line : new int[] {3570}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "anotherScriptSong", boundary), line)));
            assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "anotherScriptSong", negated), line)));
        }
        // The length check a line above is a real bound.
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "anotherScriptSong", boundary), 3569)));
        for (int line : new int[] {3784}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "titleIn", boundary), line)));
            assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "titleIn", negated), line)));
        }
        for (int line : new int[] {2969}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "pickedFrom", boundary), line)));
        }
        // How far off a picked row may be is a real bound.
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "pickedFrom", boundary), 2970)));
        String emptySet = "replaced return value with Collections.emptySet for " + matcher + "::equivalentAlbumReleases";
        for (int line : new int[] {2590}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "equivalentAlbumReleases", emptySet), line)));
        }
        // The releases found are no empty set.
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "equivalentAlbumReleases", emptySet), 2601)));
        for (int line : new int[] {2593}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "equivalentAlbumReleases", boundary), line)));
            assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "equivalentAlbumReleases", negated), line)));
        }
        // A lone best-of row beside a live row its name shares is caught: ExactMatcherTest keeps the two ambiguous.
        for (int line : new int[] {2600}) {
            assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "equivalentAlbumReleases", boundary), line)));
        }
        for (int line : new int[] {2522}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "deezerSongRow", boundary), line)));
            assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "deezerSongRow", negated), line)));
        }
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "deezerSongRow", boundary), 2523)));
        String emptyList = "replaced return value with Collections.emptyList for " + matcher + "::deezerNames";
        for (int line : new int[] {3322}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "deezerNames", emptyList), line)));
        }
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "deezerNames", emptyList), 3323)));
        for (int line : new int[] {3034}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "beforeTrailingWord", boundary), line)));
            assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "beforeTrailingWord", negated), line)));
        }
        String fits = "replaced boolean return with true for " + matcher + "::knownVideoFitsSource";
        for (int line : new int[] {2004}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "knownVideoFitsSource", fits), line)));
            assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "knownVideoFitsSource", negated), line)));
        }
        // Its other returns stay in scope.
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "knownVideoFitsSource", fits), 2003)));
        // Another class of the file, and another method of the class, keep the same mutants.
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher + "$Names", file, "titleIn", boundary), 3784)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "videoTitleMatches", boundary), 3784)));
        String blank = "replaced return value with \"\" for " + matcher + "::withoutLatinCredit";
        for (int line : new int[] {3633, 3634, 3636}) {
            assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "withoutLatinCredit", blank), line)));
        }
        assertTrue(AppMutationExclusions.matches(at(changedCall(matcher, file, "withoutLatinCredit", boundary), 3633)));
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "withoutLatinCredit", negated), 3633)));
        // The credit cut off is a real answer: MatcherCasesTest's spellings with a guest or a theme catch it.
        assertFalse(AppMutationExclusions.matches(at(changedCall(matcher, file, "withoutLatinCredit", blank), 3639)));
    }

    @Test
    public void onlyStoppingTheLastSongExplanationIsExcluded() {
        String file = "Tutoring.kt";
        String tutoring = "com/astrovm/crosstune/Tutoring";
        String stop = "removed call to kotlinx/coroutines/Job::cancel$default";
        assertTrue(AppMutationExclusions.matches(changedCall(tutoring, file, "explainSong", stop)));
        assertFalse(AppMutationExclusions.matches(changedCall(tutoring, file, "explainLine", "(I)V", stop)));
        assertFalse(AppMutationExclusions.matches(changedCall(tutoring, file, "askAboutSong", "(Ljava/lang/String;)V", stop)));
        assertFalse(AppMutationExclusions.matches(changedCall(tutoring, file, "explainSong", "removed call to com/astrovm/crosstune/Tutoring::setSongExplanation")));
        assertFalse(AppMutationExclusions.matches(changedCall(tutoring + "$explainSong$2", file, "explainSong", stop)));
    }

    @Test
    public void recognizerFrameworkWiringDoesNotHideTheLabelOrTheLaunch() {
        String file = "SongRecognizers.kt";
        String recognizer = "com/astrovm/crosstune/SongRecognizer";
        String activity = "com/astrovm/crosstune/RecognizeSongActivity";
        String text = "()Ljava/lang/String;";
        String empty = "replaced return value with \"\" for " + recognizer + "::";
        assertTrue(AppMutationExclusions.matches(changedCall(recognizer, file, "getPackageName", text, empty + "getPackageName")));
        assertFalse(AppMutationExclusions.matches(changedCall(recognizer, file, "getLabel", text, empty + "getLabel")));
        assertFalse(AppMutationExclusions.matches(changedCall(recognizer, file, "getIntent", "()Landroid/content/Intent;", "replaced return value with null for " + recognizer + "::getIntent")));
        String create = "(Landroid/os/Bundle;)V";
        String superCall = "removed call to android/app/Activity::onCreate";
        assertTrue(AppMutationExclusions.matches(changedCall(activity, file, "onCreate", create, superCall)));
        assertFalse(AppMutationExclusions.matches(changedCall(activity + "2", file, "onCreate", create, superCall)));
        assertFalse(AppMutationExclusions.matches(changedCall(activity, file, "onCreate", create, "removed call to android/app/Activity::startActivity")));
        assertFalse(AppMutationExclusions.matches(changedCall(activity, file, "onCreate", create, "removed call to android/app/Activity::finish")));
    }

    @Test
    public void androidVisibilityWiringDoesNotHideTheAppResizingOrPausing() {
        String preview = "com/astrovm/crosstune/MilkdropView";
        String backdrop = "com/astrovm/crosstune/MilkdropBehind";
        String method = "onVisibilityAggregated";
        String file = "Milkdrop.kt";
        String signature = "(Z)V";
        assertTrue(AppMutationExclusions.matches(changedCall(preview, file, method, signature, "removed call to android/view/TextureView::onVisibilityAggregated")));
        assertTrue(AppMutationExclusions.matches(changedCall(backdrop, file, method, signature, "removed call to android/view/SurfaceView::onVisibilityAggregated")));
        assertFalse(AppMutationExclusions.matches(changedCall(preview, file, method, signature, "removed call to com/astrovm/crosstune/MilkdropView::resize")));
        assertFalse(AppMutationExclusions.matches(changedCall(backdrop, file, method, signature, "removed call to com/astrovm/crosstune/GlThread::pause")));
        assertFalse(AppMutationExclusions.matches(changedCall(backdrop, file, method, signature, "removed call to android/view/TextureView::onVisibilityAggregated")));
    }

    @Test
    public void onlyProjectMsOwnCallsAndTheAssetsClosingAreLeftToThePhone() {
        String file = "Milkdrop.kt";
        String projectM = "com/astrovm/crosstune/NativeMilkdrop";
        assertTrue(AppMutationExclusions.matches(changedCall(projectM, file, "start", "(II)Z", "negated conditional")));
        assertTrue(AppMutationExclusions.matches(changedCall(projectM, file, "open", "(II)Z", "replaced boolean return with false for " + projectM + "::open")));
        assertTrue(AppMutationExclusions.matches(changedCall(projectM, file, "size", "(II)V", "removed call to " + projectM + "::nativeResize")));
        assertTrue(AppMutationExclusions.matches(changedCall(projectM, file, "hear", "([BI)V", "removed call to " + projectM + "::nativeHear")));
        assertTrue(AppMutationExclusions.matches(changedCall(projectM, file, "draw", "()V", "removed call to " + projectM + "::nativeDraw")));
        assertFalse(AppMutationExclusions.matches(changedCall(projectM, file, "finish", "()V", "removed call to android/opengl/GLES20::glFinish")));
        assertTrue(AppMutationExclusions.matches(changedCall(projectM, file, "close", "()V", "removed call to " + projectM + "::nativeDestroy")));
        for (boolean value : new boolean[] {false, true}) {
            assertTrue(AppMutationExclusions.matches(changedCall(projectM, file, "show", "(Ljava/lang/String;Z)Z",
                "replaced boolean return with " + value + " for " + projectM + "::show")));
        }
        // Whether projectM loaded, and the shade drawn over it, stay in scope.
        assertFalse(AppMutationExclusions.matches(changedCall(projectM, file, "open", "(II)Z", "negated conditional")));
        assertFalse(AppMutationExclusions.matches(changedCall(projectM, file, "open", "(II)Z", "replaced boolean return with true for " + projectM + "::open")));
        assertFalse(AppMutationExclusions.matches(changedCall(projectM, file, "size", "(II)V", "removed call to " + projectM + "::nativeDraw")));
        assertFalse(AppMutationExclusions.matches(changedCall(projectM, file, "darken", "(FF)V", "removed call to android/opengl/GLES30::glDrawArrays")));
        assertFalse(AppMutationExclusions.matches(changedCall(projectM + "$Companion", file, "start", "(II)Z", "negated conditional")));
        // The frames' size set through projectM, and what the window behind the words hands it.
        String companion = projectM + "$Companion";
        String buffers = "(Landroid/view/Surface;II)Z";
        for (boolean value : new boolean[] {false, true}) {
            assertTrue(AppMutationExclusions.matches(changedCall(companion, file, "buffers", buffers, "replaced boolean return with " + value + " for " + companion + "::buffers")));
        }
        // Whether projectM loaded at all stays in scope.
        assertFalse(AppMutationExclusions.matches(changedCall(companion, file, "buffers", buffers, "negated conditional")));
        assertTrue(AppMutationExclusions.matches(changedCall(companion, file, "nativeBuffers", buffers, "replaced boolean return with false for " + companion + "::nativeBuffers")));
        assertFalse(AppMutationExclusions.matches(changedCall(companion, file, "buffers", buffers, "removed call to " + companion + "::nativeBuffers")));
        String behind = "com/astrovm/crosstune/MilkdropBehind";
        for (boolean value : new boolean[] {false, true}) {
            assertTrue(AppMutationExclusions.matches(changedCall(behind, file, "surfaceCreated$lambda$0", "(Landroid/view/Surface;II)Z",
                "replaced boolean return with " + value + " for " + behind + "::surfaceCreated$lambda$0")));
        }
        assertFalse(AppMutationExclusions.matches(changedCall(behind, file, "surfaceCreated", "(Landroid/view/SurfaceHolder;)V", "removed call to com/astrovm/crosstune/GlThread::pause")));
        assertFalse(AppMutationExclusions.matches(changedCall(behind, file, "surfaceCreated$lambda$0", "(Landroid/view/Surface;II)Z", "removed call to com/astrovm/crosstune/GlThread::start")));
        String assets = "com/astrovm/crosstune/MilkdropKt";
        String close = "removed call to kotlin/io/CloseableKt::closeFinally";
        // An asset left open is caught: MilkdropTest counts the assets Android has open.
        assertFalse(AppMutationExclusions.matches(changedCall(assets, file, "milkdropPreset", "(Landroid/content/res/AssetManager;Ljava/lang/String;)Ljava/lang/String;", close)));
        assertFalse(AppMutationExclusions.matches(changedCall(assets, file, "milkdropThumb", "(Landroid/content/res/AssetManager;Ljava/lang/String;)Landroidx/compose/ui/graphics/ImageBitmap;", close)));
        assertFalse(AppMutationExclusions.matches(changedCall(assets, file, "milkdropTextures", "(Landroid/content/Context;Lkotlin/jvm/functions/Function1;Lkotlin/jvm/functions/Function1;)Ljava/io/File;", close)));
        assertFalse(AppMutationExclusions.matches(changedCall(assets, file, "milkdropPresets", "(Landroid/content/res/AssetManager;)Ljava/util/List;", close)));
        assertFalse(AppMutationExclusions.matches(changedCall(assets, file, "milkdropTextures", "(Landroid/content/Context;Lkotlin/jvm/functions/Function1;Lkotlin/jvm/functions/Function1;)Ljava/io/File;", "removed call to kotlin/io/ByteStreamsKt::copyTo$default")));
        // Each of the four closes on the line that copies a texture is seen by MilkdropTest, the file's on a copy cut short too.
        Location textures = Location.location(ClassName.fromString(assets), "milkdropTextures", "(Landroid/content/Context;Lkotlin/jvm/functions/Function1;Lkotlin/jvm/functions/Function1;)Ljava/io/File;");
        for (int index : new int[] {179, 194, 209, 224}) {
            MutationDetails mutation = new MutationDetails(new MutationIdentifier(textures, index, "VOID_METHOD_CALLS"), file, close, 310, 0);
            assertFalse("index " + index, AppMutationExclusions.matches(mutation));
        }
    }

    @Test
    public void discardingTheStopResultDoesNotExcludeSendingTheStopRequest() {
        String owner = "com/astrovm/crosstune/ChatGptSignInService$Companion";
        String file = "ChatGptSignInService.kt";
        String signature = "(Landroid/content/Context;)Z";
        for (boolean value : new boolean[] {false, true}) {
            assertTrue(AppMutationExclusions.matches(changedCall(owner, file, "stop", signature,
                "replaced boolean return with " + value + " for " + owner + "::stop")));
        }
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "stop", signature,
            "removed call to android/content/Context::stopService")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "start", signature,
            "replaced boolean return with true for " + owner + "::start")));
    }

    @Test
    public void unchangedRootFlagDoesNotHideRootDetection() {
        String owner = "com/astrovm/crosstune/RootShell";
        String file = "RootShell.kt";
        assertTrue(AppMutationExclusions.matches(changedCall(owner, file, "getRoot", "()Z",
            "replaced boolean return with true for " + owner + "::getRoot")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "getRoot", "()Z",
            "replaced boolean return with false for " + owner + "::getRoot")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "ready", "()Z",
            "replaced boolean return with true for " + owner + "::ready")));
    }

    @Test
    public void theRealFilesCheckDoesNotHideWhatRootShellMakesOfIt() {
        String owner = "com/astrovm/crosstune/RootShell";
        String file = "RootShell.kt";
        assertTrue(AppMutationExclusions.matches(changedCall(owner + "$1", file, "invoke", "(Ljava/io/File;)Ljava/lang/Boolean;",
            "replaced Boolean return with False for " + owner + "$1::invoke")));
        // Its generated bridge and any other function in it stay in scope, and so does RootShell itself.
        assertFalse(AppMutationExclusions.matches(changedCall(owner + "$1", file, "invoke", "(Ljava/lang/Object;)Ljava/lang/Object;",
            "replaced return value with null for " + owner + "$1::invoke")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner + "$2", file, "invoke", "(Ljava/io/File;)Ljava/lang/Boolean;",
            "replaced Boolean return with False for " + owner + "$2::invoke")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "ready", "()Z",
            "replaced boolean return with false for " + owner + "::ready")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner + "$run$2", file, "invokeSuspend", "(Ljava/lang/Object;)Ljava/lang/Object;",
            "replaced Boolean return with True for " + owner + "$run$2::invokeSuspend")));
    }

    @Test
    public void theCallsIntoTheSpeechLibraryDoNotHideHowTheModelIsUsed() {
        String owner = "com/astrovm/crosstune/NativeWhisper";
        String file = "NativeWhisper.kt";
        assertTrue(AppMutationExclusions.matches(changedCall(owner + "$Jni", file, "loadLibrary", "(Ljava/lang/String;)V",
            "removed call to java/lang/System::loadLibrary")));
        assertTrue(AppMutationExclusions.matches(changedCall(owner + "$Jni", file, "open", "(Ljava/lang/String;)J",
            "replaced long return with 0 for " + owner + "$Jni::open")));
        assertTrue(AppMutationExclusions.matches(changedCall(owner + "$Jni", file, "words", "(L" + owner + ";J[FLjava/lang/String;I)[B",
            "replaced return value with null for " + owner + "$Jni::words")));
        assertTrue(AppMutationExclusions.matches(changedCall(owner + "$Jni", file, "close", "(L" + owner + ";J)V",
            "removed call to " + owner + "::access$nativeClose")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "close", "()V",
            "removed call to " + owner + "$Engine::close")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner + "$Companion", file, "open", "(Ljava/lang/String;)L" + owner + ";",
            "replaced return value with null for " + owner + "$Companion::open")));
    }

    @Test
    public void theShizukuFlagStaysFalseWithoutHidingItsReadinessOrAFlagThatWouldSayRoot() {
        String owner = "com/astrovm/crosstune/ShizukuShell";
        String file = "ShizukuShell.kt";
        assertTrue(AppMutationExclusions.matches(changedCall(owner, file, "getRoot", "()Z",
            "replaced boolean return with false for " + owner + "::getRoot")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "getRoot", "()Z",
            "replaced boolean return with true for " + owner + "::getRoot")));
        assertFalse(AppMutationExclusions.matches(changedCall(owner, file, "ready", "()Z",
            "replaced boolean return with false for " + owner + "::ready")));
    }

    @Test
    public void nothingToDisposeDoesNotHideRestoringTheWindow() throws IOException {
        String owner = "com/astrovm/crosstune/LyricsScreenKt";
        String file = "LyricsScreen.kt";
        String disposeType = "androidx/compose/runtime/DisposableEffectResult";
        String name = "HiddenSystemBars$lambda$0$0";
        String signature = "(Z)L" + disposeType + ";";
        String empty = owner + "$$inlined$onDispose$1";
        String restoresBars = owner + "$$inlined$onDispose$2";
        ClassNode screen = new ClassNode();
        screen.visit(Opcodes.V17, Opcodes.ACC_FINAL, owner, null, "java/lang/Object", null);
        MethodNode effect = (MethodNode) screen.visitMethod(Opcodes.ACC_STATIC, name, signature, null, null);
        effect.visitCode();
        Label start = new Label();
        Label hasWindow = new Label();
        effect.visitLabel(start);
        effect.visitLineNumber(LINE, start);
        effect.visitVarInsn(Opcodes.ILOAD, 0);
        effect.visitJumpInsn(Opcodes.IFNE, hasWindow);
        int emptyReturn = disposalReturn(effect, empty, disposeType);
        effect.visitLabel(hasWindow);
        int workingReturn = disposalReturn(effect, restoresBars, disposeType);
        effect.visitMaxs(2, 1);
        effect.visitEnd();
        screen.visitEnd();
        var callbacks = Map.of(empty, disposalClass(empty, disposeType, false), restoresBars, disposalClass(restoresBars, disposeType, true));
        MutationInterceptor filter = interceptor(List.of("com/astrovm/crosstune/" + file + ":" + LINE),
            requested -> Optional.ofNullable(callbacks.get(requested.replace('.', '/'))));
        Location at = Location.location(ClassName.fromString(owner), name, signature);
        String change = "replaced return value with null for " + owner + "::" + name;
        MutationDetails noOp = new MutationDetails(new MutationIdentifier(at, emptyReturn, "NULL_RETURNS"), file, change, LINE, 0);
        MutationDetails restores = new MutationDetails(new MutationIdentifier(at, workingReturn, "NULL_RETURNS"), file, change, LINE, 1);
        filter.begin(new ClassTree(screen));
        assertEquals(List.of(restores), List.copyOf(filter.intercept(List.of(noOp, restores), null)));
        filter.end();
    }

    private static int disposalReturn(MethodNode method, String callback, String disposeType) {
        method.visitTypeInsn(Opcodes.NEW, callback);
        method.visitInsn(Opcodes.DUP);
        method.visitMethodInsn(Opcodes.INVOKESPECIAL, callback, "<init>", "()V", false);
        method.visitTypeInsn(Opcodes.CHECKCAST, disposeType);
        method.visitInsn(Opcodes.NOP);
        method.visitInsn(Opcodes.ARETURN);
        return method.instructions.size();
    }

    private static byte[] disposalClass(String name, String disposeType, boolean restoresBars) {
        ClassWriter callback = new ClassWriter(0);
        callback.visit(Opcodes.V17, Opcodes.ACC_FINAL, name, null, "java/lang/Object", new String[] {disposeType});
        var init = callback.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();
        var dispose = callback.visitMethod(Opcodes.ACC_PUBLIC, "dispose", "()V", null, null);
        dispose.visitCode();
        dispose.visitInsn(Opcodes.ICONST_0);
        dispose.visitVarInsn(Opcodes.ISTORE, 1);
        if (restoresBars) dispose.visitMethodInsn(Opcodes.INVOKESTATIC, "com/astrovm/crosstune/Window", "restoreBars", "()V", false);
        dispose.visitInsn(Opcodes.RETURN);
        dispose.visitMaxs(1, 2);
        dispose.visitEnd();
        callback.visitEnd();
        return callback.toByteArray();
    }

    @Test
    public void onAChangedLineTheAppsMethodIsMutatedAndKotlinsBridgeToItIsnt() throws IOException {
        MutationInterceptor changed = interceptor(List.of(WORDS.substring(0, WORDS.lastIndexOf('/') + 1) + "Words.kt:" + LINE));
        changed.begin(new ClassTree(words()));
        List<MutationDetails> kept = List.copyOf(changed.intercept(List.of(returning("length"), returning("getLength")), null));
        changed.end();
        assertEquals(List.of("getLength"), kept.stream().map(MutationDetails::getMethod).collect(Collectors.toList()));
    }

    @Test
    public void kotlinsGuardsForMoreItemsThanAnIntCountsAreNotMutatedButOtherCollectionCallsAre() throws IOException {
        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/Words.kt:" + LINE));
        changed.begin(new ClassTree(words()));
        Location location = Location.location(ClassName.fromString(WORDS), "getLength", "()I");
        List<MutationDetails> removed = Stream.of("throwIndexOverflow", "throwCountOverflow", "sort")
            .map(name -> new MutationDetails(new MutationIdentifier(location, 1, "VOID_METHOD_CALLS"), "Words.kt",
                "removed call to kotlin/collections/CollectionsKt::" + name, LINE, 0))
            .collect(Collectors.toList());
        assertEquals(List.of(removed.get(2)), List.copyOf(changed.intercept(removed, null)));
        changed.end();
    }

    @Test
    public void onALineNotChangedNeitherIsMutated() throws IOException {
        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/Words.kt:" + (LINE + 1)));
        changed.begin(new ClassTree(words()));
        assertEquals(List.of(), List.copyOf(changed.intercept(List.of(returning("length"), returning("getLength")), null)));
        changed.end();
    }

    @Test
    public void aLyricsEffectsKeyFlippedIsLeftOutButNotAnotherTestOrAnotherScreen() throws IOException {
        String file = "LyricsScreen.kt";
        String negated = "negated conditional";
        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/" + file + ":" + LINE));
        for (String owner : List.of("com/astrovm/crosstune/LyricsScreenKt", "com/astrovm/crosstune/ScreenKt")) {
            MethodNode screen = GeneratedCodeTest.effectKey(false, Opcodes.ICONST_1, m -> { }, owner + "$LyricsScreen$1",
                "(Lkotlin/coroutines/Continuation;)V", "LaunchedEffect");
            ClassNode code = new ClassNode();
            code.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, owner, null, "java/lang/Object", null);
            code.methods.add(screen);
            code.visitEnd();
            Location where = Location.location(ClassName.fromString(owner), screen.name, screen.desc);
            int key = screen.instructions.indexOf(GeneratedCodeTest.key(screen)) + 1;
            MutationDetails flipped = new MutationDetails(new MutationIdentifier(where, key, "NEGATE_CONDITIONALS"), file, negated, LINE, 0);
            MutationDetails removed = new MutationDetails(new MutationIdentifier(where, key, "VOID_METHOD_CALLS"), file, "removed call", LINE, 0);
            MutationDetails other = new MutationDetails(new MutationIdentifier(where, key + 1, "NEGATE_CONDITIONALS"), file, negated, LINE, 0);
            changed.begin(new ClassTree(code));
            List<MutationDetails> kept = owner.endsWith("/LyricsScreenKt") ? List.of(removed, other) : List.of(flipped, removed, other);
            assertEquals(kept, List.copyOf(changed.intercept(List.of(flipped, removed, other), null)));
            changed.end();
        }
    }

    @Test
    public void anEmptyTapGapIsLeftOutOnlyWhereTheTapRecordingIngestsSamples() throws IOException {
        String file = "PlayedSound.kt";
        String boundary = "changed conditional boundary";
        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/" + file + ":" + LINE));
        for (String owner : List.of("com/astrovm/crosstune/PlayedSound$TapRecording", "com/astrovm/crosstune/PlayedSound")) {
            MethodNode ingest = GeneratedCodeTest.tapIngest(1, Opcodes.ICONST_0, Opcodes.INVOKESPECIAL);
            MethodNode other = GeneratedCodeTest.tapIngest(1, Opcodes.ICONST_0, Opcodes.INVOKESPECIAL);
            other.name = "flush";
            // Another ingest, which isn't the one samples come in by.
            MethodNode overload = GeneratedCodeTest.tapIngest(1, Opcodes.ICONST_0, Opcodes.INVOKESPECIAL);
            overload.desc = "(I)V";
            ClassNode code = new ClassNode();
            code.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, owner, null, "java/lang/Object", null);
            code.methods.add(ingest);
            code.methods.add(other);
            code.methods.add(overload);
            code.visitEnd();
            int jump = ingest.instructions.indexOf(GeneratedCodeTest.jumpOf(ingest)) + 1;
            MutationDetails gap = new MutationDetails(new MutationIdentifier(Location.location(ClassName.fromString(owner), ingest.name, ingest.desc), jump, "CONDITIONALS_BOUNDARY"), file, boundary, LINE, 0);
            MutationDetails flipped = new MutationDetails(new MutationIdentifier(Location.location(ClassName.fromString(owner), ingest.name, ingest.desc), jump, "NEGATE_CONDITIONALS"), file, "negated conditional", LINE, 0);
            MutationDetails elsewhere = new MutationDetails(new MutationIdentifier(Location.location(ClassName.fromString(owner), other.name, other.desc), jump, "CONDITIONALS_BOUNDARY"), file, boundary, LINE, 0);
            MutationDetails overloaded = new MutationDetails(new MutationIdentifier(Location.location(ClassName.fromString(owner), overload.name, overload.desc), jump, "CONDITIONALS_BOUNDARY"), file, boundary, LINE, 0);
            changed.begin(new ClassTree(code));
            List<MutationDetails> kept = owner.endsWith("$TapRecording") ? List.of(flipped, elsewhere, overloaded) : List.of(gap, flipped, elsewhere, overloaded);
            assertEquals(kept, List.copyOf(changed.intercept(List.of(gap, flipped, elsewhere, overloaded), null)));
            changed.end();
        }
    }

    @Test
    public void aMenuSwitchsDefaultsTestFlippedIsLeftOutButNotAnotherFunctionsOrAnotherTest() throws IOException {
        String file = "LyricsScreen.kt";
        String negated = "negated conditional";
        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/" + file + ":" + LINE));
        String owner = "com/astrovm/crosstune/LyricsScreenKt";
        for (String asked : List.of("getDefaultsInvalid", "getOther")) {
            MethodNode menuSwitch = GeneratedCodeTest.menuSwitch(asked, Opcodes.IFEQ);
            MethodNode other = GeneratedCodeTest.menuSwitch(asked, Opcodes.IFEQ);
            other.name = "MenuCard";
            ClassNode code = new ClassNode();
            code.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, owner, null, "java/lang/Object", null);
            code.methods.add(menuSwitch);
            code.methods.add(other);
            code.visitEnd();
            int jump = menuSwitch.instructions.indexOf(GeneratedCodeTest.jumpOf(menuSwitch)) + 1;
            MutationDetails flipped = new MutationDetails(new MutationIdentifier(Location.location(ClassName.fromString(owner), menuSwitch.name, menuSwitch.desc), jump, "NEGATE_CONDITIONALS"), file, negated, LINE, 0);
            MutationDetails elsewhere = new MutationDetails(new MutationIdentifier(Location.location(ClassName.fromString(owner), other.name, other.desc), jump, "NEGATE_CONDITIONALS"), file, negated, LINE, 0);
            changed.begin(new ClassTree(code));
            List<MutationDetails> kept = asked.equals("getDefaultsInvalid") ? List.of(elsewhere) : List.of(flipped, elsewhere);
            assertEquals(kept, List.copyOf(changed.intercept(List.of(flipped, elsewhere), null)));
            changed.end();
        }
    }

    @Test
    public void aDefaultsTestFlippedIsLeftOutWhereADefaultReadsAnotherParameterButNotWhereItReadsTheTheme() throws IOException {
        String file = "Screen.kt";
        String owner = "com/astrovm/crosstune/ScreenKt";
        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/" + file + ":" + LINE));
        MethodNode on = GeneratedCodeTest.defaults(m -> { }, m -> m.visitVarInsn(Opcodes.ILOAD, 0), true, true);
        MethodNode theme = GeneratedCodeTest.defaults(m -> { }, m -> m.visitFieldInsn(Opcodes.GETSTATIC, "com/astrovm/crosstune/Settings", "on", "Z"), true, true);
        theme.name = "ThemedButton";
        ClassNode code = new ClassNode();
        code.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, owner, null, "java/lang/Object", null);
        code.methods.add(on);
        code.methods.add(theme);
        code.visitEnd();
        List<MutationDetails> mutations = new ArrayList<>();
        for (MethodNode method : List.of(on, theme)) {
            Location where = Location.location(ClassName.fromString(owner), method.name, method.desc);
            int test = method.instructions.indexOf(GeneratedCodeTest.defaultsTest(method)) + 1;
            int mask = method.instructions.indexOf(GeneratedCodeTest.jumpOf(method)) + 1;
            mutations.add(new MutationDetails(new MutationIdentifier(where, test, "NEGATE_CONDITIONALS"), file, "negated conditional", LINE, 0));
            mutations.add(new MutationDetails(new MutationIdentifier(where, test, "REMOVE_CONDITIONALS_EQUAL_ELSE"), file, "removed conditional", LINE, 0));
            mutations.add(new MutationDetails(new MutationIdentifier(where, mask, "NEGATE_CONDITIONALS"), file, "negated conditional", LINE, 0));
        }
        changed.begin(new ClassTree(code));
        // Of `selected = on`, only the flipped defaults test goes; Compose's $default mask checks stay for ComposeShape.
        assertEquals(List.of(mutations.get(1), mutations.get(2), mutations.get(3), mutations.get(4), mutations.get(5)), List.copyOf(changed.intercept(mutations, null)));
        changed.end();
    }

    @Test
    public void countingPagesBackwardDoesNotHideOtherArithmeticOnTheSameLine() throws IOException {
        String owner = "com/astrovm/crosstune/YouTubeLinePlayer";
        ClassNode pagePlayer = new ClassNode();
        pagePlayer.visit(Opcodes.V17, Opcodes.ACC_FINAL, owner, null, "java/lang/Object", null);
        MethodNode show = (MethodNode) pagePlayer.visitMethod(0, "show", "()V", null, null);
        show.visitCode();
        Label start = new Label();
        show.visitLabel(start);
        show.visitLineNumber(LINE, start);
        int page = increment(show, owner, "page");
        int deadline = increment(show, owner, "deadline");
        show.visitInsn(Opcodes.RETURN);
        show.visitMaxs(5, 1);
        show.visitEnd();
        pagePlayer.visitEnd();

        Location where = Location.location(ClassName.fromString(owner), "show", "()V");
        String file = "LinePlayer.kt";
        String change = "Replaced long addition with subtraction";
        MutationDetails earlier = new MutationDetails(new MutationIdentifier(where, page, "MATH"), file, change, LINE, 0);
        MutationDetails shorter = new MutationDetails(new MutationIdentifier(where, deadline, "MATH"), file, change, LINE, 0);
        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/LinePlayer.kt:" + LINE));
        changed.begin(new ClassTree(pagePlayer));
        assertEquals(List.of(shorter), List.copyOf(changed.intercept(List.of(earlier, shorter), null)));
        changed.end();
    }

    private static int increment(MethodNode method, String owner, String field) {
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitFieldInsn(Opcodes.GETFIELD, owner, field, "J");
        method.visitInsn(Opcodes.LCONST_1);
        method.visitInsn(Opcodes.LADD);
        int index = method.instructions.size();
        method.visitFieldInsn(Opcodes.PUTFIELD, owner, field, "J");
        return index;
    }

    @Test
    public void replacingAnEmptyListIsEquivalentButReplacingAListFromTheAppIsnt() throws IOException {
        replacingAnEmptyCollectionIsEquivalent("List", "CollectionsKt");
    }

    @Test
    public void replacingAMissingCatalogueReplyDoesNotExcludeActualResultsOrOtherLookups() throws IOException {
        String owner = "com/astrovm/crosstune/SongSearcher";
        var code = new ClassNode();
        code.visit(Opcodes.V17, Opcodes.ACC_FINAL, owner, null, "java/lang/Object", null);
        String continuation = "Lkotlin/coroutines/Continuation;)Ljava/lang/Object;";
        var deezer = (MethodNode) code.visitMethod(Opcodes.ACC_PRIVATE, "deezer", "(Ljava/lang/String;" + continuation, null, null);
        var itunes = (MethodNode) code.visitMethod(Opcodes.ACC_PRIVATE, "itunes", "(Ljava/lang/String;Ljava/lang/String;" + continuation, null, null);
        var other = (MethodNode) code.visitMethod(Opcodes.ACC_PRIVATE, "other", deezer.desc, null, null);
        var candidates = new ArrayList<MutationDetails>();
        catalogueReturns(owner, deezer, () -> deezer.visitVarInsn(Opcodes.ALOAD, 1), candidates);
        catalogueReturns(owner, itunes, () -> itunes.visitVarInsn(Opcodes.ALOAD, 2), candidates);
        catalogueReturns(owner, other, () -> other.visitVarInsn(Opcodes.ALOAD, 1), candidates);
        code.visitEnd();

        var filter = interceptor(List.of("com/astrovm/crosstune/SongSearcher.kt:" + LINE));
        filter.begin(new ClassTree(code));
        assertEquals(List.of(candidates.get(1), candidates.get(3), candidates.get(4), candidates.get(5)),
            List.copyOf(filter.intercept(candidates, null)));
        filter.end();
    }

    private static void catalogueReturns(String owner, MethodNode method, Runnable other, List<MutationDetails> candidates) {
        method.visitCode();
        Label withReply = new Label();
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitJumpInsn(Opcodes.IFNONNULL, withReply);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/collections/CollectionsKt", "emptyList", "()Ljava/util/List;", false);
        candidates.add(catalogueReply(owner, method));
        method.visitLabel(withReply);
        other.run();
        candidates.add(catalogueReply(owner, method));
        method.visitMaxs(1, 4);
        method.visitEnd();
    }

    private static MutationDetails catalogueReply(String owner, MethodNode method) {
        int index = method.instructions.size() + 1;
        method.visitInsn(Opcodes.ARETURN);
        var where = Location.location(ClassName.fromString(owner), method.name, method.desc);
        return new MutationDetails(new MutationIdentifier(where, index, "NULL_RETURNS"), "SongSearcher.kt",
            "replaced return value with null for " + owner + "::" + method.name, LINE, 0);
    }

    @Test
    public void aSharedReturnIsEquivalentOnlyWhenEveryPathAlreadyReturnsNull() throws IOException {
        String file = "Words.kt";
        var code = new ClassNode();
        code.visit(Opcodes.V17, Opcodes.ACC_FINAL, WORDS, null, "java/lang/Object", null);
        var empty = joinedReturn(code, "empty", false);
        var mixed = joinedReturn(code, "mixed", true);
        code.visitEnd();

        var filter = interceptor(List.of("com/astrovm/crosstune/" + file + ":" + LINE));
        filter.begin(new ClassTree(code));
        assertEquals(List.of(mixed), List.copyOf(filter.intercept(List.of(empty, mixed), null)));
        filter.end();
    }

    private static MutationDetails joinedReturn(ClassNode code, String name, boolean hasAnswer) {
        String signature = "(Z)Ljava/lang/Object;";
        var method = (MethodNode) code.visitMethod(Opcodes.ACC_STATIC, name, signature, null, null);
        method.visitCode();
        Label start = new Label();
        Label other = new Label();
        Label join = new Label();
        method.visitLabel(start);
        method.visitLineNumber(LINE, start);
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitJumpInsn(Opcodes.IFNE, other);
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitJumpInsn(Opcodes.GOTO, join);
        method.visitLabel(other);
        if (hasAnswer) method.visitLdcInsn("The song");
        else method.visitInsn(Opcodes.ACONST_NULL);
        method.visitLabel(join);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
        var at = Location.location(ClassName.fromString(WORDS), name, signature);
        int index = method.instructions.size();
        return new MutationDetails(new MutationIdentifier(at, index, "NULL_RETURNS"), "Words.kt",
            "replaced return value with null for " + WORDS + "::" + name, LINE, 0);
    }

    @Test
    public void replacingAnEmptyMapIsEquivalentButReplacingAMapFromTheAppIsnt() throws IOException {
        replacingAnEmptyCollectionIsEquivalent("Map", "MapsKt");
    }

    private void replacingAnEmptyCollectionIsEquivalent(String type, String owner) throws IOException {
        String name = "com/astrovm/crosstune/Lists";
        String value = "Ljava/util/" + type + ";";
        String descriptor = "(" + value + ")" + value;
        ClassNode lists = new ClassNode();
        lists.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, name, null, "java/lang/Object", null);
        MethodNode empty = (MethodNode) lists.visitMethod(Opcodes.ACC_STATIC, "empty", descriptor, null, null);
        MethodNode fromApp = (MethodNode) lists.visitMethod(Opcodes.ACC_STATIC, "fromApp", descriptor, null, null);
        listsOnLine(empty, () -> empty.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/collections/" + owner, "empty" + type, "()" + value, false));
        listsOnLine(fromApp, () -> fromApp.visitVarInsn(Opcodes.ALOAD, 0));
        lists.visitEnd();

        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/Lists.kt:" + LINE));
        changed.begin(new ClassTree(lists));
        List<MutationDetails> kept = List.copyOf(changed.intercept(List.of(emptyReturn(name, descriptor, "empty", type), emptyReturn(name, descriptor, "fromApp", type)), null));
        changed.end();
        assertEquals(List.of("fromApp"), kept.stream().map(MutationDetails::getMethod).toList());
    }

    private static MutationDetails emptyReturn(String name, String descriptor, String method, String type) {
        Location location = Location.location(ClassName.fromString(name), method, descriptor);
        return new MutationDetails(new MutationIdentifier(location, 4, "EMPTY_RETURNS"), "Lists.kt", "replaced return value with Collections.empty" + type + " for Lists::" + method, LINE, 0);
    }

    private static void listsOnLine(MethodNode method, Runnable body) {
        Label start = new Label();
        method.visitCode();
        method.visitLabel(start);
        method.visitLineNumber(LINE, start);
        body.run();
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
    }

    @Test
    public void aShapeThatCantBeToldCostsItsLabelAndNotTheRun() throws IOException {
        // A mask's number too big for an int: telling its arguments throws.
        Path labels = Files.createTempDirectory("labels").resolve("shapes.tsv");
        MutationInterceptor changed = interceptor(List.of(SCREEN + ".kt:" + LINE), labels);
        changed.begin(new ClassTree(screen("$changed99999999999")));
        MutationDetails anded = anded();
        assertEquals(List.of(anded), List.copyOf(changed.intercept(List.of(anded), null)));
        changed.end();
        assertFalse(Files.exists(labels));
    }

    @Test
    public void theLabelsFolderIsMadeWhenItIsntThere() throws IOException {
        Path labels = Files.createTempDirectory("labels").resolve("mutants/more/shapes.tsv");
        MutationInterceptor changed = interceptor(List.of(SCREEN + ".kt:" + LINE), labels);
        changed.begin(new ClassTree(screen("$changed")));
        changed.intercept(List.of(anded()), null);
        changed.end();
        assertEquals(List.of(String.join("\t", SCREEN.replace('/', '.'), "Screen", SCREEN_DESC, "AND", "5", "BITS", "text")), Files.readAllLines(labels));
    }

    @Test
    public void labelsThatCantBeWrittenCostTheLabelsAndNotTheRun() throws IOException {
        Path notAFolder = Files.createTempFile("labels", ".txt");
        notAFolder.toFile().deleteOnExit();
        MutationInterceptor changed = interceptor(List.of(SCREEN + ".kt:" + LINE), notAFolder.resolve("shapes.tsv"));
        changed.begin(new ClassTree(screen("$changed")));
        MutationDetails anded = anded();
        assertEquals(List.of(anded), List.copyOf(changed.intercept(List.of(anded), null)));
        changed.end();
        assertEquals(0, Files.size(notAFolder));
    }

    private static MutationInterceptor interceptor(List<String> lines) throws IOException {
        return interceptor(lines, null, null);
    }

    private static MutationInterceptor interceptor(List<String> lines, ClassByteArraySource classes) throws IOException {
        return interceptor(lines, classes, null);
    }

    private static MutationInterceptor interceptor(List<String> lines, Path labels) throws IOException {
        return interceptor(lines, null, labels);
    }

    private static MutationInterceptor interceptor(List<String> lines, ClassByteArraySource classes, Path labels) throws IOException {
        Path file = Files.createTempFile("changed", ".txt");
        file.toFile().deleteOnExit();
        Files.write(file, lines);
        Map<String, List<String>> values = labels == null
            ? Map.of("file", List.of(file.toString()))
            : Map.of("file", List.of(file.toString()), "labels", List.of(labels.toString()));
        FeatureSetting setting = new FeatureSetting("CHANGED", ToggleStatus.ACTIVATE, values);
        return new ChangedLinesFactory().createInterceptor(new InterceptorParameters(setting, null, null, classes, null, null, null));
    }

    /** A mutant of Screen's and of its mask with 14, the instruction after the load and the bits. PIT numbers it one past its index in the method, 5. */
    private static MutationDetails anded() {
        Location location = Location.location(ClassName.fromString(SCREEN), "Screen", SCREEN_DESC);
        return new MutationDetails(new MutationIdentifier(location, 5, "AND"), "Screen.kt", "Replaced bitwise AND with OR", LINE, 0);
    }

    /** A composable Screen(text, count) that checks its mask, kept in a local named [mask], with 14, on [LINE]. */
    private static ClassNode screen(String mask) {
        ClassNode screen = new ClassNode();
        screen.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, SCREEN, null, "java/lang/Object", null);
        MethodNode method = (MethodNode) screen.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "Screen", SCREEN_DESC, null, null);
        Label start = new Label();
        Label skip = new Label();
        method.visitCode();
        method.visitLabel(start);
        method.visitLineNumber(LINE, start);
        method.visitVarInsn(Opcodes.ILOAD, 3);
        method.visitIntInsn(Opcodes.BIPUSH, 14);
        method.visitInsn(Opcodes.IAND);
        method.visitJumpInsn(Opcodes.IFEQ, skip);
        method.visitInsn(Opcodes.NOP);
        method.visitLabel(skip);
        method.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        method.visitInsn(Opcodes.RETURN);
        Label end = new Label();
        method.visitLabel(end);
        method.visitLocalVariable("text", "Ljava/lang/String;", null, start, end, 0);
        method.visitLocalVariable("count", "I", null, start, end, 1);
        method.visitLocalVariable(mask, "I", null, start, end, 3);
        method.visitMaxs(2, 4);
        method.visitEnd();
        screen.visitEnd();
        return screen;
    }

    /** A mutant of [method]'s return, on [LINE]. */
    private static MutationDetails returning(String method) {
        Location location = Location.location(ClassName.fromString(WORDS), method, "()I");
        return new MutationDetails(new MutationIdentifier(location, 1, "PRIMITIVE_RETURNS"), "Words.kt", "replaced int return with 0", LINE, 0);
    }

    /** As Kotlin writes it: getLength(), the app's, and length(), a public final bridge to it, not synthetic, both on [LINE]. */
    private static ClassNode words() {
        ClassNode words = new ClassNode();
        words.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, WORDS, null, "java/lang/Object", null);
        MethodNode getLength = (MethodNode) words.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "getLength", "()I", null, null);
        onLine(getLength, () -> getLength.visitInsn(Opcodes.ICONST_1));
        MethodNode length = (MethodNode) words.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_BRIDGE, "length", "()I", null, null);
        onLine(length, () -> {
            length.visitVarInsn(Opcodes.ALOAD, 0);
            length.visitMethodInsn(Opcodes.INVOKEVIRTUAL, WORDS, "getLength", "()I", false);
        });
        words.visitEnd();
        return words;
    }

    private static void onLine(MethodNode method, Runnable body) {
        Label start = new Label();
        method.visitCode();
        method.visitLabel(start);
        method.visitLineNumber(LINE, start);
        body.run();
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
    }
}
