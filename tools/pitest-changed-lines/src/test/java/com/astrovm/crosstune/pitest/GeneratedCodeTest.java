package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.Test;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Methods shaped like the ones Kotlin and Compose write, each with one check or return that's either theirs or the app's. */
public class GeneratedCodeTest {

    private static final String SCREEN = "com/astrovm/crosstune/ScreenKt";
    private static final String OBJECT = "java/lang/Object";
    private static final String LAMBDA = "kotlin/coroutines/jvm/internal/SuspendLambda";
    private static final String COMPOSER = "androidx/compose/runtime/Composer";

    @Test
    public void theTieBetweenScriptCountsDoesNotHideTheMajorityTest() {
        MethodNode method = new MethodNode();
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/Map$Entry", "getValue", "()Ljava/lang/Object;", true);
        method.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Number");
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Number", "intValue", "()I", false);
        method.visitVarInsn(Opcodes.ISTORE, 11);
        method.visitVarInsn(Opcodes.ILOAD, 9);
        method.visitVarInsn(Opcodes.ILOAD, 11);
        method.visitJumpInsn(Opcodes.IF_ICMPGE, new Label());
        assertTrue(GeneratedCode.maximumCountTie(method.instructions.getLast()));

        method.visitVarInsn(Opcodes.ILOAD, 11);
        method.visitInsn(Opcodes.ICONST_2);
        method.visitInsn(Opcodes.IMUL);
        method.visitVarInsn(Opcodes.ILOAD, 10);
        method.visitJumpInsn(Opcodes.IF_ICMPLE, new Label());
        assertFalse(GeneratedCode.maximumCountTie(method.instructions.getLast()));
    }

    @Test
    public void onlyComposesTestOfWhetherDefaultsAreWorkedOutAgainIsADefaultsTest() {
        assertTrue(GeneratedCode.defaultsInvalidTest(defaultsTest("getDefaultsInvalid", Opcodes.IFEQ)));
        assertFalse(GeneratedCode.defaultsInvalidTest(defaultsTest("getDefaultsInvalid", Opcodes.IFNE)));
        assertFalse(GeneratedCode.defaultsInvalidTest(defaultsTest("getSkipping", Opcodes.IFEQ)));
        assertFalse(GeneratedCode.defaultsInvalidTest(defaultsTest("getDefaultsInvalid", Opcodes.IFEQ).getPrevious()));
    }

    /** The jump of `if (composer.[asked]) ...`, by [opcode]. */
    static JumpInsnNode defaultsTest(String asked, int opcode) {
        return jumpOf(menuSwitch(asked, opcode));
    }

    /** The first jump in [method]. */
    static JumpInsnNode jumpOf(MethodNode method) {
        for (AbstractInsnNode node : method.instructions) if (node instanceof JumpInsnNode jump) return jump;
        throw new IllegalArgumentException("No jump in " + method.name);
    }

    /** A function asking its composer [asked], then jumping by [opcode] past a return. */
    static MethodNode menuSwitch(String asked, int opcode) {
        MethodNode method = new MethodNode(Opcodes.ACC_STATIC, "MenuSwitch", "(Landroidx/compose/runtime/Composer;)V", null, null);
        Label after = new Label();
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, asked, "()Z", true);
        method.visitJumpInsn(opcode, after);
        method.visitInsn(Opcodes.RETURN);
        method.visitLabel(after);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
        return method;
    }

    @Test
    public void aDefaultsTestIsLeftOutOnlyWhereTheDefaultsReadParametersAndConstants() {
        Consumer<MethodNode> nothing = m -> { };
        Consumer<MethodNode> on = m -> m.visitVarInsn(Opcodes.ILOAD, 0);
        // `selected: Boolean = on`, and defaults worked out from the parameter with a number, or kept with a word.
        assertTrue(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(nothing, on, true, true))));
        assertTrue(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(nothing, m -> {
            m.visitVarInsn(Opcodes.ILOAD, 0);
            m.visitLdcInsn(1);
            m.visitInsn(Opcodes.IAND);
        }, true, true))));
        assertTrue(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(nothing, m -> {
            m.visitLdcInsn("on");
            m.visitVarInsn(Opcodes.ASTORE, 6);
            m.visitVarInsn(Opcodes.ILOAD, 0);
        }, true, true))));
        // A default read from the theme, a field or a class could be another value when worked out again.
        assertFalse(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(nothing, m ->
            m.visitMethodInsn(Opcodes.INVOKESTATIC, "com/astrovm/crosstune/ThemeKt", "on", "(Landroidx/compose/runtime/Composer;)Z", false), true, true))));
        assertFalse(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(nothing, m ->
            m.visitFieldInsn(Opcodes.GETSTATIC, "com/astrovm/crosstune/Settings", "on", "Z"), true, true))));
        assertFalse(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(nothing, m -> {
            m.visitLdcInsn(Type.getType("Lcom/astrovm/crosstune/Settings;"));
            m.visitVarInsn(Opcodes.ASTORE, 6);
            m.visitVarInsn(Opcodes.ILOAD, 0);
        }, true, true))));
        // Nor where something else is asked between the start of the defaults and the test.
        assertFalse(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(m ->
            m.visitFieldInsn(Opcodes.GETSTATIC, "com/astrovm/crosstune/Settings", "on", "Z"), on, true, true))));
        // Without the start or the end of the defaults, it's not a defaults block.
        assertFalse(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(nothing, on, false, true))));
        assertFalse(GeneratedCode.parameterOnlyDefaults(defaultsTest(defaults(nothing, on, true, false))));
        // Only the defaults test: not the test of what changed in the same block.
        assertFalse(GeneratedCode.parameterOnlyDefaults(jumpOf(defaults(nothing, on, true, true))));
    }

    /** The defaults test in [method], the jump after asking the composer whether the defaults are invalid. */
    static JumpInsnNode defaultsTest(MethodNode method) {
        for (AbstractInsnNode node : method.instructions) if (GeneratedCode.defaultsInvalidTest(node)) return (JumpInsnNode) node;
        throw new IllegalArgumentException("No defaults test in " + method.name);
    }

    /**
     * `VisualsButton(on: Boolean, selected: Boolean = [selected], composer, $changed, $default)`, as Compose writes it: its
     * defaults are worked out between startDefaults and endDefaults, when [started] and [ended], unless the function restarts
     * with them still valid. [first] comes right after the start. Local 5 is the mask of what changed, worked out.
     */
    static MethodNode defaults(Consumer<MethodNode> first, Consumer<MethodNode> selected, boolean started, boolean ended) {
        MethodNode method = new MethodNode(Opcodes.ACC_STATIC, "VisualsButton", "(ZZLandroidx/compose/runtime/Composer;II)V", null, null);
        Label compute = new Label();
        Label skip = new Label();
        Label done = new Label();
        method.visitCode();
        if (started) {
            method.visitVarInsn(Opcodes.ALOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "startDefaults", "()V", true);
        }
        first.accept(method);
        method.visitVarInsn(Opcodes.ILOAD, 3);
        method.visitInsn(Opcodes.ICONST_1);
        method.visitInsn(Opcodes.IAND);
        method.visitJumpInsn(Opcodes.IFEQ, compute);
        method.visitVarInsn(Opcodes.ALOAD, 2);
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "getDefaultsInvalid", "()Z", true);
        method.visitJumpInsn(Opcodes.IFEQ, skip);
        method.visitLabel(compute);
        method.visitVarInsn(Opcodes.ILOAD, 4);
        method.visitInsn(Opcodes.ICONST_2);
        method.visitInsn(Opcodes.IAND);
        method.visitJumpInsn(Opcodes.IFEQ, done);
        selected.accept(method);
        method.visitVarInsn(Opcodes.ISTORE, 1);
        method.visitVarInsn(Opcodes.ILOAD, 5);
        method.visitIntInsn(Opcodes.BIPUSH, -113);
        method.visitInsn(Opcodes.IAND);
        method.visitVarInsn(Opcodes.ISTORE, 5);
        method.visitJumpInsn(Opcodes.GOTO, done);
        method.visitLabel(skip);
        method.visitVarInsn(Opcodes.ALOAD, 2);
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "skipToGroupEnd", "()V", true);
        method.visitLabel(done);
        if (ended) {
            method.visitVarInsn(Opcodes.ALOAD, 2);
            method.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "endDefaults", "()V", true);
        }
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(3, 6);
        method.visitEnd();
        return method;
    }

    @Test
    public void onlyAYesOrNoThatIsAnEffectsKeyAndNothingElseIsLeftOut() {
        String block = "com/astrovm/crosstune/ScreenKt$Screen$1";
        String waits = "(Lkotlin/coroutines/Continuation;)V";
        Consumer<MethodNode> asked = m -> {
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "changed", "(Ljava/lang/Object;)Z", true);
            m.visitInsn(Opcodes.POP);
        };
        assertTrue(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_1, asked, block, waits, "LaunchedEffect"))));
        assertTrue(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_1, m -> { }, block, waits, "LaunchedEffect"))));
        // Another test that also leads to the no: flipping this one alone would not flip the key.
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(true, Opcodes.ICONST_1, asked, block, waits, "LaunchedEffect"))));
        MethodNode shared = effectKey(true, Opcodes.ICONST_1, asked, block, waits, "LaunchedEffect");
        assertFalse(GeneratedCode.effectKeyOnly(shared.instructions.get(index(shared, Opcodes.IFNULL, false))));
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_0, asked, block, waits, "LaunchedEffect"))));
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_2, asked, block, waits, "LaunchedEffect"))));
        // The app is given something before the effect, or the effect's block could be given the key.
        Consumer<MethodNode> app = m -> m.visitMethodInsn(Opcodes.INVOKESTATIC, SCREEN, "remembered", "()V", false);
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_1, app, block, waits, "LaunchedEffect"))));
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_1, asked, block, "(Ljava/lang/Object;)V", "LaunchedEffect"))));
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_1, asked, block, "(Ljava/lang/Boolean;)V", "LaunchedEffect"))));
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_1, asked, "com/astrovm/crosstune/Block", waits, "LaunchedEffect"))));
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_1, asked, block, waits, null))));
        assertFalse(GeneratedCode.effectKeyOnly(key(effectKey(false, Opcodes.ICONST_1, asked, block, waits, "DisposableEffect"))));
        MethodNode method = effectKey(false, Opcodes.ICONST_1, asked, block, waits, "LaunchedEffect");
        assertFalse(GeneratedCode.effectKeyOnly(method.instructions.get(index(method, Opcodes.GOTO, false))));
        assertFalse(GeneratedCode.effectKeyOnly(method.instructions.get(index(method, Opcodes.ICONST_0, false))));
        MethodNode stored = effectKey(false, Opcodes.ICONST_1, asked, block, waits, "LaunchedEffect");
        AbstractInsnNode box = stored.instructions.get(index(stored, Opcodes.INVOKESTATIC, false));
        stored.instructions.set(box, new VarInsnNode(Opcodes.ISTORE, 2));
        assertFalse(GeneratedCode.effectKeyOnly(key(stored)));
    }

    @Test
    public void theLastSpaceRuleOnlyAppliesToASpaceNotOtherCharacters() {
        assertTrue(GeneratedCode.lastSpaceInTrimmedLine(lastCharacterComparison(' ')));
        assertFalse(GeneratedCode.lastSpaceInTrimmedLine(lastCharacterComparison('.')));
    }

    @Test
    public void thePairLengthRuleOnlyCoversTwoLetters() {
        MethodNode method = new MethodNode();
        for (int size : new int[] {Opcodes.ICONST_2, Opcodes.ICONST_3}) {
            method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length", "()I", false);
            method.visitInsn(size);
            method.visitJumpInsn(Opcodes.IF_ICMPGE, new Label());
            if (size == Opcodes.ICONST_2) assertTrue(GeneratedCode.shortWordPair(method.instructions.getLast()));
            else assertFalse(GeneratedCode.shortWordPair(method.instructions.getLast()));
        }
    }

    @Test
    public void onlyTheLoopOverTheNewLineHasTheSingleLetterFallback() {
        MethodNode method = new MethodNode();
        for (int input : new int[] {0, 1}) {
            method.visitVarInsn(Opcodes.ALOAD, input);
            method.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/CharSequence");
            method.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/lang/CharSequence", "length", "()I", true);
            method.visitInsn(Opcodes.ICONST_M1);
            method.visitInsn(Opcodes.IADD);
            method.visitVarInsn(Opcodes.ISTORE, 5);
            method.visitInsn(Opcodes.ICONST_0);
            method.visitVarInsn(Opcodes.ILOAD, 5);
            method.visitJumpInsn(Opcodes.IF_ICMPGT, new Label());
            if (input == 0) assertFalse(GeneratedCode.singleTargetLetter(method.instructions.getLast()));
            else assertTrue(GeneratedCode.singleTargetLetter(method.instructions.getLast()));
        }
    }

    private static AbstractInsnNode lastCharacterComparison(char character) {
        MethodNode method = new MethodNode();
        method.visitIntInsn(Opcodes.BIPUSH, character);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitIntInsn(Opcodes.BIPUSH, 6);
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/text/StringsKt", "lastIndexOf$default",
            "(Ljava/lang/CharSequence;CIZILjava/lang/Object;)I", false);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false);
        method.visitVarInsn(Opcodes.ASTORE, 7);
        method.visitVarInsn(Opcodes.ALOAD, 7);
        method.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Number");
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Number", "intValue", "()I", false);
        method.visitVarInsn(Opcodes.ISTORE, 8);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitVarInsn(Opcodes.ISTORE, 9);
        method.visitVarInsn(Opcodes.ILOAD, 8);
        method.visitJumpInsn(Opcodes.IFLE, new Label());
        return method.instructions.getLast();
    }

    @Test
    public void aMaskOfWhatChangedIsKept() {
        // It decides what's shown too: ComposeShape names it instead.
        MethodNode method = checking(m -> {
            m.visitVarInsn(Opcodes.ILOAD, 2);
            m.visitInsn(Opcodes.ICONST_3);
            m.visitInsn(Opcodes.IAND);
        });
        assertFalse(generated(method, Opcodes.IAND));
        assertFalse(generated(method, Opcodes.IFEQ));
    }

    @Test
    public void whetherAKeyChangedIsKept() {
        MethodNode method = checking(m -> {
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitVarInsn(Opcodes.ILOAD, 0);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "changed", "(I)Z", true);
        });
        assertFalse(generated(method, Opcodes.IFEQ));
    }

    @Test
    public void aNullableEnumIsOnlyGeneratedWhenComparedWithThePreviousFrame() {
        assertTrue(generated(nullableEnumOrdinal(true), Opcodes.IFNONNULL));
        assertFalse(generated(nullableEnumOrdinal(false), Opcodes.IFNONNULL));
    }

    @Test
    public void aFalseReturnIsEquivalentOnlyWhenEveryIncomingValueIsZero() {
        assertTrue(onlyReturnsFalse(Opcodes.ICONST_0));
        assertFalse(onlyReturnsFalse(Opcodes.ICONST_1));
    }

    @Test
    public void aNullReturnIsEquivalentOnlyWhenEveryIncomingValueIsNull() {
        assertTrue(onlyReturnsNull(false));
        assertFalse(onlyReturnsNull(true));
    }

    @Test
    public void anFftForwardRangeKeepsItsOwnChecksButNotKotlinsDescendingChecks() {
        var forward = fftRange(Opcodes.IF_ICMPGT, 4);
        assertTrue(GeneratedCode.fftRangeDirection(forward[0], true));
        assertFalse(GeneratedCode.fftRangeDirection(forward[0], false));
        assertFalse(GeneratedCode.fftRangeDirection(forward[1], true));
        assertTrue(GeneratedCode.fftRangeDirection(forward[2], false));
        assertTrue(GeneratedCode.fftRangeDirection(forward[3], true));
        assertFalse(GeneratedCode.fftRangeDirection(fftRange(Opcodes.IF_ICMPLT, 4)[2], true));
        assertFalse(GeneratedCode.fftRangeDirection(fftRange(Opcodes.IF_ICMPGT, 6)[3], false));
    }

    private static AbstractInsnNode[] fftRange(int check, int usedStride) {
        String progression = "kotlin/ranges/IntProgression";
        String ranges = "kotlin/ranges/RangesKt";
        MethodNode method = new MethodNode();
        Label done = new Label();
        Label body = new Label();
        Label descending = new Label();
        method.visitVarInsn(Opcodes.ILOAD, 4);
        readFftSize(method);
        method.visitJumpInsn(check, done);
        method.visitVarInsn(Opcodes.ILOAD, 4);
        method.visitInsn(Opcodes.ICONST_2);
        method.visitInsn(Opcodes.IDIV);
        method.visitVarInsn(Opcodes.ISTORE, 5);
        readFftSize(method);
        method.visitVarInsn(Opcodes.ILOAD, 4);
        method.visitInsn(Opcodes.IDIV);
        method.visitVarInsn(Opcodes.ISTORE, 6);
        method.visitInsn(Opcodes.ICONST_0);
        readFftSize(method);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, ranges, "until", "(II)Lkotlin/ranges/IntRange;", false);
        method.visitTypeInsn(Opcodes.CHECKCAST, progression);
        method.visitVarInsn(Opcodes.ILOAD, usedStride);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, ranges, "step", "(L" + progression + ";I)L" + progression + ";", false);
        method.visitVarInsn(Opcodes.ASTORE, 7);
        int local = 8;
        for (String getter : new String[] {"getFirst", "getLast", "getStep"}) {
            method.visitVarInsn(Opcodes.ALOAD, 7);
            method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, progression, getter, "()I", false);
            method.visitVarInsn(Opcodes.ISTORE, local++);
        }
        method.visitVarInsn(Opcodes.ILOAD, 10);
        method.visitJumpInsn(Opcodes.IFLE, descending);
        var direction = method.instructions.getLast();
        method.visitVarInsn(Opcodes.ILOAD, 8);
        method.visitVarInsn(Opcodes.ILOAD, 9);
        method.visitJumpInsn(Opcodes.IF_ICMPLE, body);
        var upper = method.instructions.getLast();
        method.visitLabel(descending);
        method.visitVarInsn(Opcodes.ILOAD, 10);
        method.visitJumpInsn(Opcodes.IFGE, done);
        var reverseDirection = method.instructions.getLast();
        method.visitVarInsn(Opcodes.ILOAD, 9);
        method.visitVarInsn(Opcodes.ILOAD, 8);
        method.visitJumpInsn(Opcodes.IF_ICMPGT, done);
        return new AbstractInsnNode[] {direction, upper, reverseDirection, method.instructions.getLast()};
    }

    private static void readFftSize(MethodNode method) {
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitFieldInsn(Opcodes.GETFIELD, "com/astrovm/crosstune/Fft", "size", "I");
    }

    @Test
    public void aPeakTieCanOnlyBeSkippedWhenTheFollowingMaxStillRejectsIt() {
        assertTrue(GeneratedCode.shazamFirstPeakTie(peakTie("max", 11)));
        assertFalse(GeneratedCode.shazamFirstPeakTie(peakTie("min", 11)));
        assertFalse(GeneratedCode.shazamFirstPeakTie(peakTie("max", 17)));
    }

    private static AbstractInsnNode peakTie(String compareLater, int laterAround) {
        MethodNode method = new MethodNode();
        Label skip = new Label();
        method.visitVarInsn(Opcodes.DLOAD, 9);
        method.visitVarInsn(Opcodes.DLOAD, 11);
        method.visitInsn(Opcodes.DCMPG);
        method.visitJumpInsn(Opcodes.IFLE, skip);
        var first = method.instructions.getLast();
        method.visitFieldInsn(Opcodes.GETSTATIC, "com/astrovm/crosstune/ShazamSignature", "SPREAD_OFFSETS", "[I");
        method.visitVarInsn(Opcodes.ASTORE, 13);
        method.visitVarInsn(Opcodes.DLOAD, 11);
        method.visitVarInsn(Opcodes.ALOAD, 2);
        method.visitVarInsn(Opcodes.ILOAD, 3);
        method.visitVarInsn(Opcodes.ILOAD, 16);
        method.visitInsn(Opcodes.IADD);
        method.visitIntInsn(Opcodes.SIPUSH, 256);
        method.visitInsn(Opcodes.IADD);
        method.visitIntInsn(Opcodes.SIPUSH, 256);
        method.visitInsn(Opcodes.IREM);
        method.visitInsn(Opcodes.AALOAD);
        method.visitVarInsn(Opcodes.ILOAD, 8);
        method.visitInsn(Opcodes.ICONST_1);
        method.visitInsn(Opcodes.ISUB);
        method.visitInsn(Opcodes.DALOAD);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Math", compareLater, "(DD)D", false);
        method.visitVarInsn(Opcodes.DSTORE, 11);
        method.visitVarInsn(Opcodes.DLOAD, 9);
        method.visitVarInsn(Opcodes.DLOAD, laterAround);
        method.visitInsn(Opcodes.DCMPG);
        method.visitJumpInsn(Opcodes.IFLE, skip);
        method.visitLabel(skip);
        return first;
    }

    @Test
    public void equalityOnlyAddsAnEmptyGapWhenTheSameCountsAreSubtracted() {
        assertTrue(GeneratedCode.emptyOutputMixGap(jumpOf(tapIngest(1, Opcodes.ICONST_0, Opcodes.INVOKESPECIAL))));
        assertFalse(GeneratedCode.emptyOutputMixGap(jumpOf(tapIngest(2, Opcodes.ICONST_0, Opcodes.INVOKESPECIAL))));
        assertFalse(GeneratedCode.emptyOutputMixGap(jumpOf(tapIngest(1, Opcodes.ICONST_1, Opcodes.INVOKESPECIAL))));
        // A take that another class may override could add what it's given otherwise.
        assertFalse(GeneratedCode.emptyOutputMixGap(jumpOf(tapIngest(1, Opcodes.ICONST_0, Opcodes.INVOKEVIRTUAL))));
        // Any other take, from any other place, or a gap of another count, may add samples.
        String recording = "com/astrovm/crosstune/PlayedSound$TapRecording";
        for (var other : List.<Map.Entry<Integer, AbstractInsnNode>>of(
            Map.entry(1, new InsnNode(Opcodes.ACONST_NULL)), Map.entry(1, new VarInsnNode(Opcodes.ILOAD, 0)), Map.entry(1, new VarInsnNode(Opcodes.ALOAD, 2)),
            Map.entry(2, new InsnNode(Opcodes.ICONST_1)), Map.entry(2, new VarInsnNode(Opcodes.LLOAD, 10)), Map.entry(2, new VarInsnNode(Opcodes.ILOAD, 11)),
            Map.entry(7, new MethodInsnNode(Opcodes.INVOKESPECIAL, recording, "skip", "([II)V", false)))) {
            MethodNode method = tapIngest(1, Opcodes.ICONST_0, Opcodes.INVOKESPECIAL);
            JumpInsnNode jump = jumpOf(method);
            method.instructions.set(method.instructions.get(method.instructions.indexOf(jump) + other.getKey()), other.getValue());
            assertFalse(other.getValue().toString(), GeneratedCode.emptyOutputMixGap(jump));
        }
        // A take that doesn't end the gap: what follows it runs only when there's one.
        MethodNode more = tapIngest(1, Opcodes.ICONST_0, Opcodes.INVOKESPECIAL);
        JumpInsnNode jump = jumpOf(more);
        more.instructions.insert(more.instructions.get(more.instructions.indexOf(jump) + 7), new InsnNode(Opcodes.NOP));
        assertFalse(GeneratedCode.emptyOutputMixGap(jump));
    }

    /**
     * TapRecording.ingest as Kotlin writes it: when more samples are expected than were read, take the gap, an array of
     * [expected - recorded] from [start], by [call].
     */
    static MethodNode tapIngest(int recorded, int start, int call) {
        MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, "ingest", "(IJ)V", null, null);
        Label noGap = new Label();
        method.visitVarInsn(Opcodes.ILOAD, 10);
        method.visitVarInsn(Opcodes.ILOAD, 1);
        method.visitJumpInsn(Opcodes.IF_ICMPLE, noGap);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitVarInsn(Opcodes.ILOAD, 10);
        method.visitVarInsn(Opcodes.ILOAD, recorded);
        method.visitInsn(Opcodes.ISUB);
        method.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_INT);
        method.visitInsn(start);
        method.visitMethodInsn(call, "com/astrovm/crosstune/PlayedSound$TapRecording", "take", "([II)V", false);
        method.visitLabel(noGap);
        method.visitInsn(Opcodes.RETURN);
        return method;
    }

    private static boolean onlyReturnsNull(boolean otherReturnsAnswer) {
        MethodNode method = new MethodNode(Opcodes.ACC_STATIC, "read", "(Z)Ljava/lang/String;", null, null);
        Label other = new Label();
        Label done = new Label();
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitVarInsn(Opcodes.ASTORE, 1);
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitJumpInsn(Opcodes.IFEQ, other);
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitJumpInsn(Opcodes.GOTO, done);
        method.visitLabel(other);
        if (otherReturnsAnswer) method.visitLdcInsn("answer");
        else method.visitInsn(Opcodes.ACONST_NULL);
        method.visitLabel(done);
        method.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/String");
        method.visitVarInsn(Opcodes.ASTORE, 2);
        method.visitVarInsn(Opcodes.ALOAD, 2);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 3);
        GeneratedCode code = GeneratedCode.of(SCREEN, OBJECT, method);
        return code != null && code.returnsOnlyNull(method.instructions.size() - 1);
    }

    @Test
    public void theDownloadEofCutoffNeedsARealNonemptyByteRead() {
        assertTrue(GeneratedCode.downloadEofBoundary(downloadRead(65_536, 2, false)));
        assertTrue(GeneratedCode.downloadEofBoundary(downloadRead(65_536, 2, true)));
        assertFalse(GeneratedCode.downloadEofBoundary(downloadRead(0, 2, false)));
        assertFalse(GeneratedCode.downloadEofBoundary(downloadRead(65_536, 1, true)));
    }

    private static AbstractInsnNode downloadRead(int size, int argument, boolean earlyReturn) {
        MethodNode method = new MethodNode();
        method.visitLdcInsn(size);
        method.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_BYTE);
        method.visitVarInsn(Opcodes.ASTORE, 2);
        method.visitInsn(Opcodes.NOP);
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitVarInsn(Opcodes.ALOAD, argument);
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/InputStream", "read", "([B)I", false);
        method.visitVarInsn(Opcodes.ISTORE, 3);
        method.visitVarInsn(Opcodes.ILOAD, 3);
        Label again = new Label();
        method.visitJumpInsn(earlyReturn ? Opcodes.IFGE : Opcodes.IFLT, again);
        var cutoff = method.instructions.getLast();
        if (earlyReturn) method.visitInsn(Opcodes.RETURN);
        method.visitLabel(again);
        method.visitInsn(Opcodes.NOP);
        return cutoff;
    }

    @Test
    public void onlyTheAlreadyClosedResponseOnTheNormalDownloadPathIsRedundant() {
        MethodNode method = new MethodNode();
        method.visitInsn(Opcodes.ICONST_0);
        closeResponse(method);
        assertFalse(GeneratedCode.downloadCloseAfterValidation(method.instructions.getLast()));

        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/File", "renameTo", "(Ljava/io/File;)Z", false);
        method.visitJumpInsn(Opcodes.IFEQ, new Label());
        method.visitInsn(Opcodes.ICONST_1);
        method.visitJumpInsn(Opcodes.GOTO, new Label());
        method.visitInsn(Opcodes.ICONST_0);
        closeResponse(method);
        assertTrue(GeneratedCode.downloadCloseAfterValidation(method.instructions.getLast()));
    }

    private static void closeResponse(MethodNode method) {
        method.visitVarInsn(Opcodes.ISTORE, 1);
        method.visitVarInsn(Opcodes.ALOAD, 2);
        method.visitVarInsn(Opcodes.ALOAD, 3);
        method.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/io/CloseableKt", "closeFinally", "(Ljava/io/Closeable;Ljava/lang/Throwable;)V", false);
    }

    private static boolean onlyReturnsFalse(int otherResult) {
        MethodNode method = new MethodNode(Opcodes.ACC_STATIC, "fetch", "(Z)Z", null, null);
        Label other = new Label();
        Label done = new Label();
        method.visitVarInsn(Opcodes.ILOAD, 0);
        method.visitJumpInsn(Opcodes.IFEQ, other);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitVarInsn(Opcodes.ISTORE, 1);
        method.visitJumpInsn(Opcodes.GOTO, done);
        method.visitLabel(other);
        method.visitInsn(otherResult);
        method.visitVarInsn(Opcodes.ISTORE, 1);
        method.visitLabel(done);
        method.visitVarInsn(Opcodes.ILOAD, 1);
        method.visitVarInsn(Opcodes.ISTORE, 2);
        method.visitVarInsn(Opcodes.ILOAD, 2);
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(1, 3);
        GeneratedCode code = GeneratedCode.of(SCREEN, OBJECT, method);
        return code != null && code.returnsOnlyFalse(method.instructions.size() - 1);
    }

    private static MethodNode nullableEnumOrdinal(boolean compose) {
        MethodNode method = new MethodNode(Opcodes.ACC_STATIC, "status", "(Ljava/lang/Enum;L" + COMPOSER + ";I)Z", null, null);
        Label present = new Label();
        Label check = new Label();
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitInsn(Opcodes.DUP);
        method.visitJumpInsn(Opcodes.IFNONNULL, present);
        method.visitInsn(Opcodes.POP);
        method.visitInsn(Opcodes.ICONST_M1);
        method.visitJumpInsn(Opcodes.GOTO, check);
        method.visitLabel(present);
        method.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Enum");
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Enum", "ordinal", "()I", false);
        method.visitLabel(check);
        if (compose) method.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "changed", "(I)Z", true);
        else method.visitMethodInsn(Opcodes.INVOKESTATIC, SCREEN, "isError", "(Ljava/lang/Object;I)Z", false);
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(3, 3);
        return method;
    }

    @Test
    public void theUnnamedDefaultArgumentMaskIsKept() {
        MethodNode method = checking(m -> {
            m.visitVarInsn(Opcodes.ILOAD, 3);
            m.visitInsn(Opcodes.ICONST_1);
            m.visitInsn(Opcodes.IAND);
        });
        assertFalse(generated(method, Opcodes.IAND));
        assertFalse(generated(method, Opcodes.IFEQ));
    }

    @Test
    public void anInlinedComposablesChangeMaskIsKept() {
        MethodNode method = checking(m -> {
            m.visitVarInsn(Opcodes.ILOAD, 0);
            m.visitVarInsn(Opcodes.ISTORE, 5);
            m.visitVarInsn(Opcodes.ILOAD, 5);
        });
        assertFalse(generated(method, Opcodes.IFEQ));
    }

    @Test
    public void aComposerCheckTurnedIntoABooleanIsStillCompose() {
        assertTrue(generated(orWithBoolean(true), Opcodes.IOR));
        assertFalse(generated(orWithBoolean(false), Opcodes.IOR));
    }

    private static MethodNode orWithBoolean(boolean composer) {
        return checking(m -> {
            Label no = new Label();
            Label joined = new Label();
            m.visitInsn(Opcodes.ICONST_0);
            if (composer) {
                m.visitVarInsn(Opcodes.ALOAD, 1);
                m.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "getInserting", "()Z", true);
            } else {
                m.visitVarInsn(Opcodes.ILOAD, 0);
            }
            m.visitJumpInsn(Opcodes.IFEQ, no);
            m.visitInsn(Opcodes.ICONST_1);
            m.visitJumpInsn(Opcodes.GOTO, joined);
            m.visitLabel(no);
            m.visitInsn(Opcodes.ICONST_0);
            m.visitLabel(joined);
            m.visitInsn(Opcodes.IOR);
        });
    }

    @Test
    public void theAppsOwnNumberIsntCompose() {
        MethodNode method = checking(m -> {
            m.visitVarInsn(Opcodes.ILOAD, 0);
            m.visitInsn(Opcodes.ICONST_3);
            m.visitInsn(Opcodes.IAND);
        });
        assertFalse(generated(method, Opcodes.IAND));
        assertFalse(generated(method, Opcodes.IFEQ));
    }

    @Test
    public void whetherAClassIsStableIsCompose() {
        MethodNode method = checking(m -> {
            m.visitIntInsn(Opcodes.BIPUSH, 6);
            m.visitFieldInsn(Opcodes.GETSTATIC, "androidx/compose/animation/core/Animatable", "$stable", "I");
            m.visitInsn(Opcodes.ICONST_3);
            m.visitInsn(Opcodes.ISHL);
            m.visitInsn(Opcodes.IOR);
        });
        assertTrue(generated(method, Opcodes.ISHL));
        assertTrue(generated(method, Opcodes.IOR));
    }

    @Test
    public void askingTheComposerWhetherToSkipIsCompose() {
        MethodNode method = checking(m -> {
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "getSkipping", "()Z", true);
        });
        assertTrue(generated(method, Opcodes.IFEQ));
    }

    @Test
    public void onlyTheFirstVarargLoopChecksWhetherToRedraw() {
        MethodNode method = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VARARGS,
            "Menu", "([Ljava/lang/String;L" + COMPOSER + ";I)V", null, null);
        method.visitCode();
        labelsLoop(method, true);
        labelsLoop(method, false);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(3, 6);
        method.visitEnd();
        assertTrue(generated(method, Opcodes.IF_ICMPGE));
        assertFalse(generated(method, OBJECT, Opcodes.IF_ICMPGE, true));
    }

    private static void labelsLoop(MethodNode method, boolean compiler) {
        Label again = new Label();
        Label done = new Label();
        method.visitInsn(Opcodes.ICONST_0);
        method.visitVarInsn(Opcodes.ISTORE, 3);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitInsn(Opcodes.ARRAYLENGTH);
        method.visitVarInsn(Opcodes.ISTORE, 4);
        method.visitLabel(again);
        method.visitVarInsn(Opcodes.ILOAD, 3);
        method.visitVarInsn(Opcodes.ILOAD, 4);
        method.visitJumpInsn(Opcodes.IF_ICMPGE, done);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitVarInsn(Opcodes.ILOAD, 3);
        method.visitInsn(Opcodes.AALOAD);
        method.visitVarInsn(Opcodes.ASTORE, 5);
        if (compiler) {
            Label same = new Label();
            Label join = new Label();
            method.visitVarInsn(Opcodes.ILOAD, 2);
            method.visitVarInsn(Opcodes.ALOAD, 1);
            method.visitVarInsn(Opcodes.ALOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "changed", "(Ljava/lang/Object;)Z", true);
            method.visitJumpInsn(Opcodes.IFEQ, same);
            method.visitInsn(Opcodes.ICONST_4);
            method.visitJumpInsn(Opcodes.GOTO, join);
            method.visitLabel(same);
            method.visitInsn(Opcodes.ICONST_0);
            method.visitLabel(join);
            method.visitInsn(Opcodes.IOR);
            method.visitVarInsn(Opcodes.ISTORE, 2);
        } else {
            method.visitVarInsn(Opcodes.ALOAD, 5);
            method.visitMethodInsn(Opcodes.INVOKESTATIC, SCREEN, "display", "(Ljava/lang/String;)V", false);
        }
        method.visitIincInsn(3, 1);
        method.visitJumpInsn(Opcodes.GOTO, again);
        method.visitLabel(done);
        if (compiler) {
            method.visitVarInsn(Opcodes.ALOAD, 1);
            method.visitMethodInsn(Opcodes.INVOKEINTERFACE, COMPOSER, "endMovableGroup", "()V", true);
        }
    }

    @Test
    public void choosingEitherCopyOfTheSameMinimumDateMakesNoDifference() {
        MethodNode method = new MethodNode();
        Label next = new Label();
        method.visitVarInsn(Opcodes.ILOAD, 3);
        method.visitJumpInsn(Opcodes.IFLE, next);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitLdcInsn("first-release-date");
        method.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "org/json/JSONObject", "getString", "(Ljava/lang/String;)Ljava/lang/String;", false);
        method.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Comparable");
        method.visitVarInsn(Opcodes.ASTORE, 1);
        method.visitVarInsn(Opcodes.ALOAD, 2);
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/lang/Comparable", "compareTo", "(Ljava/lang/Object;)I", true);
        method.visitJumpInsn(Opcodes.IFLE, next);
        method.visitLabel(next);
        assertFalse(GeneratedCode.minimumDateTie(method.instructions.get(index(method, Opcodes.IFLE, false))));
        assertTrue(GeneratedCode.minimumDateTie(method.instructions.get(index(method, Opcodes.IFLE, true))));
    }

    @Test
    public void onlyTheNamedReadingProgressGuardIgnoresTheEqualityBoundary() {
        MethodNode method = new MethodNode();
        Label fail = new Label();
        Label join = new Label();
        Label keepGoing = new Label();
        String diagnostic = "A reading part must advance to another run";
        method.visitJumpInsn(Opcodes.IF_ICMPLE, keepGoing);
        method.visitJumpInsn(Opcodes.IF_ICMPLE, fail);
        method.visitInsn(Opcodes.ICONST_1);
        method.visitJumpInsn(Opcodes.GOTO, join);
        method.visitLabel(fail);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitLabel(join);
        method.visitJumpInsn(Opcodes.IFNE, keepGoing);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitVarInsn(Opcodes.ISTORE, 4);
        method.visitLdcInsn(diagnostic);
        method.visitLabel(keepGoing);
        var ordinary = method.instructions.get(index(method, Opcodes.IF_ICMPLE, false));
        var check = method.instructions.get(index(method, Opcodes.IF_ICMPLE, true));
        assertFalse(GeneratedCode.progressGuard(ordinary, Opcodes.IF_ICMPLE, diagnostic));
        assertFalse(GeneratedCode.progressGuard(check, Opcodes.IFLE, diagnostic));
        assertFalse(GeneratedCode.progressGuard(check, Opcodes.IF_ICMPLE, "Other diagnostic"));
        assertTrue(GeneratedCode.progressGuard(check, Opcodes.IF_ICMPLE, diagnostic));
    }

    @Test
    public void onlyTheEntryCheckOfALoopDownAListsIndicesIsTheReversedIndicesEntry() {
        assertTrue(GeneratedCode.reversedIndicesEntry(reversedIndices("java/util/Collection", "size", Opcodes.ICONST_M1, 6)[0]));
        // The check that goes round again is the loop's own.
        assertFalse(GeneratedCode.reversedIndicesEntry(reversedIndices("java/util/Collection", "size", Opcodes.ICONST_M1, 6)[1]));
        // Another count, another offset or another local is another loop.
        assertFalse(GeneratedCode.reversedIndicesEntry(reversedIndices("java/lang/String", "length", Opcodes.ICONST_M1, 6)[0]));
        assertFalse(GeneratedCode.reversedIndicesEntry(reversedIndices("java/util/Collection", "isEmpty", Opcodes.ICONST_M1, 6)[0]));
        assertFalse(GeneratedCode.reversedIndicesEntry(reversedIndices("java/util/Collection", "size", Opcodes.ICONST_1, 6)[0]));
        assertFalse(GeneratedCode.reversedIndicesEntry(reversedIndices("java/util/Collection", "size", Opcodes.ICONST_M1, 7)[0]));
    }

    /** `for (i in list.indices.reversed())` as Kotlin writes it: its entry check, then the check at its end. */
    private static AbstractInsnNode[] reversedIndices(String owner, String count, int offset, int loaded) {
        MethodNode method = new MethodNode();
        Label body = new Label();
        Label done = new Label();
        method.visitVarInsn(Opcodes.ALOAD, 1);
        method.visitTypeInsn(Opcodes.CHECKCAST, owner);
        method.visitMethodInsn(Opcodes.INVOKEINTERFACE, owner, count, "()I", true);
        method.visitInsn(offset);
        method.visitInsn(Opcodes.IADD);
        method.visitVarInsn(Opcodes.ISTORE, 6);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitVarInsn(Opcodes.ILOAD, loaded);
        method.visitJumpInsn(Opcodes.IF_ICMPGT, done);
        method.visitLabel(body);
        method.visitIincInsn(6, -1);
        method.visitInsn(Opcodes.ICONST_0);
        method.visitVarInsn(Opcodes.ILOAD, 6);
        method.visitJumpInsn(Opcodes.IF_ICMPGT, body);
        method.visitLabel(done);
        return new AbstractInsnNode[] {
            method.instructions.get(index(method, Opcodes.IF_ICMPGT, false)), method.instructions.get(index(method, Opcodes.IF_ICMPGT, true))
        };
    }

    @Test
    public void checkingForARestartScopeIsKept() {
        // ComposeShape names the restart scope check instead of dropping it.
        assertFalse(generated(nullCheck("endRestartGroup", "Landroidx/compose/runtime/ScopeUpdateScope;"), Opcodes.IFNULL));
        assertFalse(generated(nullCheck("rememberedValue", "Ljava/lang/Object;"), Opcodes.IFNULL));
    }

    private static MethodNode nullCheck(String method, String type) {
        return returning(m -> {
            Label empty = new Label();
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", method, "()" + type, true);
            m.visitVarInsn(Opcodes.ASTORE, 2);
            m.visitVarInsn(Opcodes.ALOAD, 2);
            m.visitInsn(Opcodes.DUP);
            m.visitJumpInsn(Opcodes.IFNULL, empty);
            m.visitInsn(Opcodes.ARETURN);
            m.visitLabel(empty);
        }, "scope");
    }

    @Test
    public void askingTheAppIsntCompose() {
        MethodNode method = checking(m -> m.visitMethodInsn(Opcodes.INVOKESTATIC, "com/astrovm/crosstune/Songs", "playing", "()Z", false));
        assertFalse(generated(method, Opcodes.IFEQ));
    }

    @Test
    public void whatTheComposerSaysKeptInALocalOfItsOwnIsStillCompose() {
        MethodNode method = checking(m -> {
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "getInserting", "()Z", true);
            m.visitInsn(Opcodes.ICONST_1);
            m.visitInsn(Opcodes.IOR);
            m.visitVarInsn(Opcodes.ISTORE, 4);
            m.visitVarInsn(Opcodes.ILOAD, 4);
        });
        assertTrue(generated(method, Opcodes.IFEQ));
    }

    /** As Kotlin writes "(mask and 112) == 32" for Compose: a jump over a 1, then a 0, left on the stack to be or-ed. */
    private static void compared(MethodNode m, int local) {
        Label other = new Label();
        Label join = new Label();
        m.visitVarInsn(Opcodes.ILOAD, local);
        m.visitIntInsn(Opcodes.BIPUSH, 112);
        m.visitInsn(Opcodes.IAND);
        m.visitIntInsn(Opcodes.BIPUSH, 32);
        m.visitJumpInsn(Opcodes.IF_ICMPNE, other);
        m.visitInsn(Opcodes.ICONST_1);
        m.visitJumpInsn(Opcodes.GOTO, join);
        m.visitLabel(other);
        m.visitInsn(Opcodes.ICONST_0);
        m.visitLabel(join);
    }

    @Test
    public void aMaskComparedAndOrdWithAnotherCheckIsKept() {
        MethodNode method = checking(m -> {
            compared(m, 2);
            m.visitInsn(Opcodes.ICONST_0);
            m.visitInsn(Opcodes.IOR);
        });
        assertFalse(generated(method, Opcodes.IOR));
    }

    @Test
    public void theAppsOwnNumberComparedAndOrdIsntCompose() {
        MethodNode method = checking(m -> {
            compared(m, 0);
            m.visitInsn(Opcodes.ICONST_0);
            m.visitInsn(Opcodes.IOR);
        });
        assertFalse(generated(method, Opcodes.IOR));
    }

    @Test
    public void whetherAComposableReadAnythingToBeDrawnAgainIsKept() {
        MethodNode method = checking(m -> {
            Label none = new Label();
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "endRestartGroup", "()Landroidx/compose/runtime/ScopeUpdateScope;", true);
            m.visitVarInsn(Opcodes.ASTORE, 3);
            m.visitVarInsn(Opcodes.ALOAD, 3);
            m.visitJumpInsn(Opcodes.IFNULL, none);
            m.visitLabel(none);
            m.visitInsn(Opcodes.ICONST_0);
        });
        assertFalse(generated(method, Opcodes.IFNULL));
    }

    @Test
    public void aRestartScopeDuplicatedToBeCheckedForNullIsKept() {
        MethodNode method = checking(m -> {
            Label none = new Label();
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "endRestartGroup", "()Landroidx/compose/runtime/ScopeUpdateScope;", true);
            m.visitInsn(Opcodes.DUP);
            m.visitJumpInsn(Opcodes.IFNULL, none);
            m.visitLabel(none);
            m.visitInsn(Opcodes.POP);
            m.visitInsn(Opcodes.ICONST_0);
        });
        assertFalse(generated(method, Opcodes.IFNULL));
    }

    @Test
    public void theLastIntAfterTheComposerIsKeptEvenWithoutAName() {
        MethodNode method = unnamed(3);
        assertFalse(generated(method, Opcodes.IAND));
    }

    @Test
    public void anIntBeforeTheComposerIsTheAppsEvenWithoutAName() {
        MethodNode method = unnamed(0);
        assertFalse(generated(method, Opcodes.IAND));
    }

    /** A composable with no local variable table, as the compiler leaves the mask of defaults out of it: loads local [local], ands it, checks it. */
    private static MethodNode unnamed(int local) {
        MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "Screen", "(ILandroidx/compose/runtime/Composer;II)V", null, null);
        Label skip = new Label();
        m.visitCode();
        m.visitVarInsn(Opcodes.ILOAD, local);
        m.visitIntInsn(Opcodes.BIPUSH, 8);
        m.visitInsn(Opcodes.IAND);
        m.visitJumpInsn(Opcodes.IFEQ, skip);
        m.visitInsn(Opcodes.NOP);
        m.visitLabel(skip);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(2, 4);
        m.visitEnd();
        return m;
    }

    @Test
    public void whatsRememberedAndCheckedForNullIsTheApps() {
        MethodNode method = checking(m -> {
            Label none = new Label();
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "rememberedValue", "()Ljava/lang/Object;", true);
            m.visitVarInsn(Opcodes.ASTORE, 3);
            m.visitVarInsn(Opcodes.ALOAD, 3);
            m.visitJumpInsn(Opcodes.IFNULL, none);
            m.visitLabel(none);
            m.visitInsn(Opcodes.ICONST_0);
        });
        assertFalse(generated(method, Opcodes.IFNULL));
    }

    @Test
    public void whetherACallSuspendedIsKotlins() {
        MethodNode method = returning(m -> {
            m.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/coroutines/intrinsics/IntrinsicsKt", "getCOROUTINE_SUSPENDED", "()Ljava/lang/Object;", false);
            m.visitVarInsn(Opcodes.ASTORE, 1);
            m.visitMethodInsn(Opcodes.INVOKESTATIC, "com/astrovm/crosstune/Songs", "next", "()Ljava/lang/Object;", false);
            m.visitVarInsn(Opcodes.ALOAD, 1);
            Label on = new Label();
            m.visitJumpInsn(Opcodes.IF_ACMPNE, on);
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitInsn(Opcodes.ARETURN);
            m.visitLabel(on);
            m.visitFrame(Opcodes.F_APPEND, 1, new Object[] {"java/lang/Object"}, 0, null);
            m.visitFieldInsn(Opcodes.GETSTATIC, "kotlin/Unit", "INSTANCE", "Lkotlin/Unit;");
        }, "invokeSuspend");
        assertTrue(generated(method, LAMBDA, Opcodes.IF_ACMPNE, false));
        assertTrue(generated(method, LAMBDA, Opcodes.ARETURN, false));
        assertTrue(generated(method, LAMBDA, Opcodes.ARETURN, true));
    }

    @Test
    public void whatALambdaGivesBackIsTheApps() {
        MethodNode method = returning(m -> m.visitMethodInsn(Opcodes.INVOKESTATIC, "com/astrovm/crosstune/Songs", "next", "()Ljava/lang/Object;", false), "invokeSuspend");
        assertFalse(generated(method, LAMBDA, Opcodes.ARETURN, false));
    }

    @Test
    public void aTailCallReturningTheCoroutineMarkerIsStillKotlins() {
        MethodNode method = returning(m -> {
            m.visitMethodInsn(Opcodes.INVOKESTATIC, "com/astrovm/crosstune/Songs", "next", "()Ljava/lang/Object;", false);
            m.visitInsn(Opcodes.DUP);
            m.visitMethodInsn(Opcodes.INVOKESTATIC, "kotlin/coroutines/intrinsics/IntrinsicsKt", "getCOROUTINE_SUSPENDED", "()Ljava/lang/Object;", false);
            Label on = new Label();
            m.visitJumpInsn(Opcodes.IF_ACMPNE, on);
            m.visitInsn(Opcodes.ARETURN);
            m.visitLabel(on);
        }, "nextSong");
        assertTrue(generated(method, OBJECT, Opcodes.ARETURN, false));
        assertFalse(generated(method, OBJECT, Opcodes.ARETURN, true));
    }

    @Test
    public void aSuspendLambdasInvokeIsOnlyABridge() {
        MethodNode method = returning(m -> {
            m.visitVarInsn(Opcodes.ALOAD, 0);
            m.visitInsn(Opcodes.ACONST_NULL);
            m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "com/astrovm/crosstune/ScreenKt$1", "invokeSuspend", "(Ljava/lang/Object;)Ljava/lang/Object;", false);
        }, "invoke");
        assertTrue(generated(method, LAMBDA, Opcodes.ARETURN, false));
    }

    @Test
    public void anotherClassesInvokeIsntABridge() {
        MethodNode method = returning(m -> {
            m.visitVarInsn(Opcodes.ALOAD, 0);
            m.visitInsn(Opcodes.ACONST_NULL);
            m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "com/astrovm/crosstune/ScreenKt$1", "invokeSuspend", "(Ljava/lang/Object;)Ljava/lang/Object;", false);
        }, "invoke");
        assertFalse(generated(method, "kotlin/jvm/internal/Lambda", Opcodes.ARETURN, false));
    }

    @Test
    public void whatsRememberedIsTheApps() {
        MethodNode method = returning(m -> {
            m.visitVarInsn(Opcodes.ALOAD, 0);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "rememberedValue", "()Ljava/lang/Object;", true);
            m.visitVarInsn(Opcodes.ASTORE, 1);
            m.visitVarInsn(Opcodes.ALOAD, 1);
        }, "remembered");
        assertFalse(generated(method, OBJECT, Opcodes.ARETURN, false));
    }

    @Test
    public void kotlinsLengthHandedToGetLengthIsABridge() {
        // As Kotlin writes it: public final bridge, not synthetic as javac's.
        MethodNode length = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_BRIDGE, "length", "()I", null, null);
        assertTrue(GeneratedCode.bridge(length));
    }

    @Test
    public void theAppsOwnMethodIsntABridge() {
        MethodNode getLength = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, "getLength", "()I", null, null);
        assertFalse(GeneratedCode.bridge(getLength));
    }

    private static boolean generated(MethodNode method, int opcode) {
        return generated(method, OBJECT, opcode, false);
    }

    /** Whether the first, or [last], instruction of [opcode] in [method] of a class extending [superName] is Kotlin's or Compose's. */
    private static boolean generated(MethodNode method, String superName, int opcode, boolean last) {
        return GeneratedCode.of(SCREEN, superName, method).at(index(method, opcode, last));
    }

    /**
     * A composable that pushes an int with [body], then checks it: locals 0 to 2 are an int of the app's,
     * the Composer and the mask $changed. Local 3 is the unnamed default mask, local 4 an int named "kept",
     * and local 5 an inlined composable's change mask.
     */
    private static MethodNode checking(Consumer<MethodNode> body) {
        MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "Screen", "(ILandroidx/compose/runtime/Composer;II)V", null, null);
        Label start = new Label();
        Label skip = new Label();
        Label end = new Label();
        m.visitCode();
        m.visitLabel(start);
        body.accept(m);
        m.visitJumpInsn(Opcodes.IFEQ, skip);
        m.visitInsn(Opcodes.NOP);
        m.visitLabel(skip);
        m.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        m.visitInsn(Opcodes.RETURN);
        m.visitLabel(end);
        m.visitLocalVariable("value", "I", null, start, end, 0);
        m.visitLocalVariable("$composer", "Landroidx/compose/runtime/Composer;", null, start, end, 1);
        m.visitLocalVariable("$changed", "I", null, start, end, 2);
        m.visitLocalVariable("kept", "I", null, start, end, 4);
        m.visitLocalVariable("$changed\\1", "I", null, start, end, 5);
        m.visitMaxs(4, 6);
        m.visitEnd();
        return m;
    }

    /** The test of [method]'s key: the last null check. */
    static AbstractInsnNode key(MethodNode method) {
        return method.instructions.get(index(method, Opcodes.IFNULL, true));
    }

    /**
     * As Compose writes LaunchedEffect(thing != null) { ... }: the yes or no boxed, [between] run, the effect's block made, and
     * then [effect] called with them. With [sharedNo], an earlier null check leads to the same no.
     */
    static MethodNode effectKey(boolean sharedNo, int yes, Consumer<MethodNode> between, String block, String blockDescriptor, String effect) {
        MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "LyricsScreen", "(Ljava/lang/Object;L" + COMPOSER + ";)V", null, null);
        m.visitCode();
        Label no = new Label();
        Label join = new Label();
        if (sharedNo) {
            m.visitVarInsn(Opcodes.ALOAD, 0);
            m.visitJumpInsn(Opcodes.IFNULL, no);
        }
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitJumpInsn(Opcodes.IFNULL, no);
        m.visitInsn(yes);
        m.visitJumpInsn(Opcodes.GOTO, join);
        m.visitLabel(no);
        m.visitInsn(Opcodes.ICONST_0);
        m.visitLabel(join);
        m.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Boolean", "valueOf", "(Z)Ljava/lang/Boolean;", false);
        between.accept(m);
        m.visitTypeInsn(Opcodes.NEW, block);
        m.visitInsn(Opcodes.DUP);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, block, "<init>", blockDescriptor, false);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitInsn(Opcodes.ICONST_0);
        if (effect != null) {
            m.visitMethodInsn(Opcodes.INVOKESTATIC, "androidx/compose/runtime/EffectsKt", effect,
                "(Ljava/lang/Object;Lkotlin/jvm/functions/Function2;L" + COMPOSER + ";I)V", false);
        }
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(6, 3);
        m.visitEnd();
        return m;
    }

    /** A method called [name], taking an object, that returns what [body] pushes. */
    private static MethodNode returning(Consumer<MethodNode> body, String name) {
        MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC, name, "(Ljava/lang/Object;)Ljava/lang/Object;", null, null);
        m.visitCode();
        body.accept(m);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(4, 4);
        m.visitEnd();
        return m;
    }

    private static int index(MethodNode method, int opcode, boolean last) {
        int found = -1;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn.getOpcode() == opcode) {
                found = method.instructions.indexOf(insn);
                if (!last) return found;
            }
        }
        if (found < 0) throw new AssertionError("No " + opcode);
        return found;
    }
}
