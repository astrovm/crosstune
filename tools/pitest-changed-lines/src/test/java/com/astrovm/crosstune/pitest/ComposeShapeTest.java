package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;
import java.util.function.Consumer;
import org.junit.Test;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodNode;

/** ComposeShape's cases the compiled sample in ComposeShapesTest doesn't have, on methods built by hand. */
public class ComposeShapeTest {

    private static final String COMPOSER = "Landroidx/compose/runtime/Composer;";
    private static final String TEXT_AND_COUNT = "(Ljava/lang/String;I" + COMPOSER + "I)V";

    @Test
    public void aMaskKotlinInlinedOrALambdaCapturedIsntOfAnArgument() {
        for (String name : new String[] {"$changed\\12", "$changed$31", "$$changed"}) {
            assertEquals(name, bits(), at(checked(TEXT_AND_COUNT, name, 3, 14), Opcodes.IAND));
        }
    }

    @Test
    public void anInlinedChangedLocalWithoutASuffixIsntOfAnArgument() {
        MethodNode method = method(TEXT_AND_COUNT, m -> {
            m.visitInsn(Opcodes.ICONST_0);
            m.visitVarInsn(Opcodes.ISTORE, 4);
            m.visitVarInsn(Opcodes.ILOAD, 4);
            m.visitIntInsn(Opcodes.BIPUSH, 14);
            m.visitInsn(Opcodes.IAND);
        });
        name(method, 4, "$changed");
        assertEquals(bits(), at(method, Opcodes.IAND));
    }

    @Test
    public void capturedVariablesDoNotShiftALambdasChangedBits() {
        // Static composable lambda: ($state, shown, $composer, $changed) -> bits 1..3 are shown, not $state.
        MethodNode method = checked("(Ljava/lang/Object;Z" + COMPOSER + "I)V", "$changed", 3, 14);
        name(method, 0, "$state");
        name(method, 1, "shown");
        assertEquals(bits("shown"), at(method, Opcodes.IAND));
    }

    @Test
    public void aLambdasReceiverKeepsItsChangedBitsAfterCaptures() {
        // Static composable lambda: ($text, $this$AnimatedVisibility, shown, $composer, $changed).
        String desc = "(Ljava/lang/String;Ljava/lang/Object;Z" + COMPOSER + "I)V";
        MethodNode receiverBits = checked(desc, "$changed", 4, 14);
        name(receiverBits, 0, "$text");
        name(receiverBits, 1, "$this$AnimatedVisibility");
        name(receiverBits, 2, "shown");
        assertEquals(bits("$this$AnimatedVisibility"), at(receiverBits, Opcodes.IAND));

        MethodNode shownBits = checked(desc, "$changed", 4, 112);
        name(shownBits, 0, "$text");
        name(shownBits, 1, "$this$AnimatedVisibility");
        name(shownBits, 2, "shown");
        assertEquals(bits("shown"), at(shownBits, Opcodes.IAND));
    }

    @Test
    public void aCapturedOuterThisDoesNotShiftALambdasChangedBits() {
        MethodNode method = checked("(Ljava/lang/Object;Z" + COMPOSER + "I)V", "$changed", 3, 14);
        name(method, 0, "this$0");
        name(method, 1, "shown");
        assertEquals(bits("shown"), at(method, Opcodes.IAND));
    }

    @Test
    public void aSecondChangedMaskIsOfTheEleventhArgumentOn() {
        StringBuilder desc = new StringBuilder("(");
        for (int i = 0; i < 11; i++) desc.append('I');
        desc.append(COMPOSER).append("II)V");
        MethodNode method = checked(desc.toString(), "$changed1", 12, 14);
        for (int i = 0; i < 11; i++) name(method, i, "a" + i);
        assertEquals(bits("a10"), at(method, Opcodes.IAND));
    }

    @Test
    public void bitsReadBeforeTheMaskAreRead() {
        MethodNode method = method(TEXT_AND_COUNT, m -> {
            m.visitIntInsn(Opcodes.BIPUSH, 112);
            m.visitVarInsn(Opcodes.ILOAD, 3);
            m.visitInsn(Opcodes.IAND);
        });
        name(method, 3, "$dirty");
        assertEquals(bits("count"), at(method, Opcodes.IAND));
    }

    @Test
    public void aMaskNotAndedWithBitsIsOfItsArguments() {
        MethodNode method = method(TEXT_AND_COUNT, m -> m.visitVarInsn(Opcodes.ILOAD, 3));
        name(method, 3, "$changed");
        assertEquals(bits(), at(method, Opcodes.IFEQ));
    }

    @Test
    public void anUnnamedIntPastTheComposerIsADefaultMask() {
        MethodNode method = checked("(Ljava/lang/String;I" + COMPOSER + "II)V", "", 4, 2);
        name(method, 3, "$changed");
        assertEquals(new ComposeShape.Found(ComposeShape.Kind.DEFAULT, List.of("count")), at(method, Opcodes.IAND));
    }

    @Test
    public void aDefaultMaskSkipsAReceiver() {
        MethodNode method = checked("(Ljava/lang/Object;Ljava/lang/String;" + COMPOSER + "II)V", "", 4, 1);
        name(method, 0, "$this$Row");
        name(method, 1, "text");
        name(method, 3, "$changed");
        assertEquals(new ComposeShape.Found(ComposeShape.Kind.DEFAULT, List.of("text")), at(method, Opcodes.IAND));
    }

    @Test
    public void withNoLocalNamesAMaskCantBeTold() {
        // With no local variable table, $changed has no name either, so an unnamed int is no sign of $default.
        assertNull(at(checked("(" + COMPOSER + "II)V", "", 1, 14), Opcodes.IAND));
    }

    @Test
    public void anIntInAMethodWithNoComposerIsTheApps() {
        assertNull(at(checked("(Ljava/lang/String;II)V", "", 2, 2), Opcodes.IAND));
    }

    @Test
    public void anIntAfterAComposerTheAppPassesIsTheApps() {
        assertNull(at(checked("(" + COMPOSER + "Ljava/lang/String;I)V", "", 2, 2), Opcodes.IAND));
    }

    @Test
    public void anIntPastTheArgumentsIsTheApps() {
        MethodNode method = method(TEXT_AND_COUNT, m -> {
            m.visitInsn(Opcodes.ICONST_0);
            m.visitVarInsn(Opcodes.ISTORE, 4);
            m.visitVarInsn(Opcodes.ILOAD, 4);
            m.visitInsn(Opcodes.ICONST_2);
            m.visitInsn(Opcodes.IAND);
        });
        assertNull(at(method, Opcodes.IAND));
    }

    @Test
    public void whetherAKeyChangedIsNamedByTheKey() {
        assertEquals(bits("text"), at(changing(m -> m.visitVarInsn(Opcodes.ALOAD, 0)), Opcodes.IFEQ));
    }

    @Test
    public void aKeyReadFromElsewhereHasNoName() {
        assertEquals(bits(), at(changing(m -> m.visitFieldInsn(Opcodes.GETSTATIC, "com/astrovm/crosstune/Songs", "now", "Ljava/lang/Object;")), Opcodes.IFEQ));
    }

    @Test
    public void aKeyALambdaCapturedIsNamedByIt() {
        MethodNode method = changing(m -> m.visitVarInsn(Opcodes.ALOAD, 0));
        method.localVariables.get(0).name = "$text";
        assertEquals(bits("text"), at(method, Opcodes.IFEQ));
    }

    @Test
    public void aKeyInComposesOwnLocalHasNoName() {
        for (String name : new String[] {"$i$a$-Wrap-ShapesKt$KeyedChildren$1", "$this", "$"}) {
            MethodNode method = changing(m -> m.visitVarInsn(Opcodes.ALOAD, 0));
            method.localVariables.get(0).name = name;
            assertEquals(name, bits(), at(method, Opcodes.IFEQ));
        }
    }

    @Test
    public void thisInAMemberComposableIsNamedByChangedAndRemember() {
        MethodNode changed = changing(m -> m.visitVarInsn(Opcodes.ALOAD, 0));
        changed.localVariables.get(0).name = "this";
        assertEquals(bits("this"), at(changed, Opcodes.IFEQ));

        MethodNode remembered = method(TEXT_AND_COUNT, m -> {
            m.visitVarInsn(Opcodes.ALOAD, 2);
            m.visitVarInsn(Opcodes.ALOAD, 0);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "changed", "(Ljava/lang/Object;)Z", true);
            m.visitVarInsn(Opcodes.ALOAD, 2);
            m.visitVarInsn(Opcodes.ILOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "changed", "(I)Z", true);
            m.visitInsn(Opcodes.IOR);
            m.visitVarInsn(Opcodes.ISTORE, 5);
            m.visitVarInsn(Opcodes.ILOAD, 5);
        });
        remembered.localVariables.get(0).name = "this";
        remembered.visitLocalVariable("invalid$iv", "Z", null, labelAfter(remembered, Opcodes.ISTORE), last(remembered), 5);
        assertEquals(new ComposeShape.Found(ComposeShape.Kind.REMEMBER, List.of("this", "count")), at(remembered, Opcodes.IOR));
    }

    @Test
    public void aKeyCheckKeptAnywhereButInvalidIsntARemember() {
        assertEquals(bits("text", "count"), at(oredInto("kept"), Opcodes.IOR));
    }

    @Test
    public void aKeyCheckKeptInInvalidIsARemember() {
        MethodNode method = oredInto("invalid\\1");
        ComposeShape.Found remember = new ComposeShape.Found(ComposeShape.Kind.REMEMBER, List.of("text", "count"));
        assertEquals(remember, at(method, Opcodes.IOR));
        assertEquals(remember, at(method, Opcodes.IF_ICMPNE));
        assertEquals(remember, first(method, Opcodes.IAND));
    }

    @Test
    public void aRememberWhoseLocalStartsPastANopIsARemember() {
        // As a release build writes it with no source information: istore 8 at 207, a nop at 209, and
        // invalid$iv starting at 210, past the nop.
        MethodNode method = oredInto("invalid$iv");
        method.instructions.insert(find(method, Opcodes.ISTORE, false), new InsnNode(Opcodes.NOP));
        ComposeShape.Found remember = new ComposeShape.Found(ComposeShape.Kind.REMEMBER, List.of("text", "count"));
        assertEquals(remember, at(method, Opcodes.IOR));
        assertEquals(remember, first(method, Opcodes.IAND));
    }

    @Test
    public void aLocalNamedInvalidLaterIsntTheRemembers() {
        // The same local, named invalid only past what's read of it after the store, is something else kept there.
        MethodNode method = oredInto("kept");
        LabelNode later = labelNode();
        method.instructions.insert(find(method, Opcodes.IFEQ, false), later);
        method.visitLocalVariable("invalid$iv", "Z", null, later.getLabel(), last(method), 5);
        assertEquals(bits("text", "count"), at(method, Opcodes.IOR));
    }

    @Test
    public void theAppsCheckIsTheApps() {
        MethodNode method = method(TEXT_AND_COUNT, m -> {
            m.visitVarInsn(Opcodes.ILOAD, 1);
            m.visitInsn(Opcodes.ICONST_2);
            m.visitInsn(Opcodes.IAND);
        });
        assertNull(at(method, Opcodes.IFEQ));
    }

    @Test
    public void checkingTheScopeEndRestartGroupGivesIsTheRestart() {
        MethodNode method = scoped(m -> {
            m.visitVarInsn(Opcodes.ALOAD, 2);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "endRestartGroup", "()Landroidx/compose/runtime/ScopeUpdateScope;", true);
        });
        ComposeShape.Found restart = new ComposeShape.Found(ComposeShape.Kind.RESTART, List.of());
        assertEquals(restart, at(method, Opcodes.IFNULL));
        assertEquals(restart, at(method, Opcodes.INVOKEINTERFACE, true));
    }

    @Test
    public void checkingTheAppsValueIsTheApps() {
        MethodNode method = scoped(m -> m.visitFieldInsn(Opcodes.GETSTATIC, "com/astrovm/crosstune/Songs", "scope", "Landroidx/compose/runtime/ScopeUpdateScope;"));
        assertNull(at(method, Opcodes.IFNULL));
    }

    @Test
    public void aCallToAComposableIsTheApps() {
        MethodNode method = method(TEXT_AND_COUNT, m -> {
            m.visitVarInsn(Opcodes.ILOAD, 3);
            m.visitMethodInsn(Opcodes.INVOKESTATIC, "com/astrovm/crosstune/ScreenKt", "Row", "(I)Z", false);
        });
        name(method, 3, "$changed");
        assertNull(at(method, Opcodes.INVOKESTATIC));
    }

    @Test
    public void aMethodThatCantBeReadHasNoShapes() {
        MethodNode broken = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "Broken", "()V", null, null);
        broken.visitCode();
        broken.visitInsn(Opcodes.IADD);
        broken.visitInsn(Opcodes.RETURN);
        broken.visitMaxs(2, 0);
        broken.visitEnd();
        assertNull(ComposeShape.of("com/astrovm/crosstune/ScreenKt", broken));
    }

    private static ComposeShape.Found bits(String... names) {
        return new ComposeShape.Found(ComposeShape.Kind.BITS, List.of(names));
    }

    /** A composable of [desc] that ands the int at [local], named [name] when there's one, with [bits] and checks it. */
    private static MethodNode checked(String desc, String name, int local, int bits) {
        MethodNode method = method(desc, m -> {
            m.visitVarInsn(Opcodes.ILOAD, local);
            m.visitIntInsn(Opcodes.BIPUSH, bits);
            m.visitInsn(Opcodes.IAND);
        });
        if (!name.isEmpty()) name(method, local, name);
        return method;
    }

    /** if (Composer.changed(what [key] pushes)), in a composable of text and count. */
    private static MethodNode changing(Consumer<MethodNode> key) {
        return method(TEXT_AND_COUNT, m -> {
            m.visitVarInsn(Opcodes.ALOAD, 2);
            key.accept(m);
            m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/Composer", "changed", "(Ljava/lang/Object;)Z", true);
        });
    }

    /** As a remember of text and count: ($dirty and 14 == 4) or ($dirty and 112 == 32), each a 1 or a 0, stored in a local named [local]. */
    private static MethodNode oredInto(String local) {
        MethodNode method = method(TEXT_AND_COUNT, m -> {
            bitOf(m, 14, 4);
            bitOf(m, 112, 32);
            m.visitInsn(Opcodes.IOR);
            m.visitVarInsn(Opcodes.ISTORE, 5);
            m.visitVarInsn(Opcodes.ILOAD, 5);
        });
        name(method, 4, "$dirty");
        method.visitLocalVariable(local, "Z", null, labelAfter(method, Opcodes.ISTORE), last(method), 5);
        return method;
    }

    private static void bitOf(MethodNode m, int bits, int value) {
        Label otherwise = new Label();
        Label end = new Label();
        m.visitVarInsn(Opcodes.ILOAD, 4);
        m.visitIntInsn(Opcodes.BIPUSH, bits);
        m.visitInsn(Opcodes.IAND);
        m.visitIntInsn(Opcodes.BIPUSH, value);
        m.visitJumpInsn(Opcodes.IF_ICMPNE, otherwise);
        m.visitInsn(Opcodes.ICONST_1);
        m.visitJumpInsn(Opcodes.GOTO, end);
        m.visitLabel(otherwise);
        m.visitInsn(Opcodes.ICONST_0);
        m.visitLabel(end);
    }

    /** A composable that dups the scope [scope] pushes, and calls updateScope on it unless it's null. */
    private static MethodNode scoped(Consumer<MethodNode> scope) {
        MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "Screen", TEXT_AND_COUNT, null, null);
        Label none = new Label();
        Label end = new Label();
        m.visitCode();
        scope.accept(m);
        m.visitInsn(Opcodes.DUP);
        m.visitJumpInsn(Opcodes.IFNULL, none);
        m.visitInsn(Opcodes.ACONST_NULL);
        m.visitMethodInsn(Opcodes.INVOKEINTERFACE, "androidx/compose/runtime/ScopeUpdateScope", "updateScope", "(Lkotlin/jvm/functions/Function2;)V", true);
        m.visitJumpInsn(Opcodes.GOTO, end);
        m.visitLabel(none);
        m.visitFrame(Opcodes.F_SAME1, 0, null, 1, new Object[] {"androidx/compose/runtime/ScopeUpdateScope"});
        m.visitInsn(Opcodes.POP);
        m.visitLabel(end);
        m.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(4, 6);
        m.visitEnd();
        return m;
    }

    /** A static method of [desc] that checks the int [body] pushes, with text and count named when they're in it. */
    private static MethodNode method(String desc, Consumer<MethodNode> body) {
        MethodNode m = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "Screen", desc, null, null);
        Label skip = new Label();
        m.visitCode();
        body.accept(m);
        m.visitJumpInsn(Opcodes.IFEQ, skip);
        m.visitInsn(Opcodes.NOP);
        m.visitLabel(skip);
        m.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(6, 20);
        m.visitEnd();
        if (desc.startsWith("(Ljava/lang/String;I")) {
            name(m, 0, "text");
            name(m, 1, "count");
        }
        return m;
    }

    /** Names [local] across all of [method]. */
    private static void name(MethodNode method, int local, String name) {
        LabelNode start = labelNode();
        method.instructions.insert(start);
        method.visitLocalVariable(name, "I", null, start.getLabel(), last(method), local);
    }

    private static Label last(MethodNode method) {
        LabelNode end = labelNode();
        method.instructions.add(end);
        return end.getLabel();
    }

    private static Label labelAfter(MethodNode method, int opcode) {
        LabelNode after = labelNode();
        method.instructions.insert(find(method, opcode, false), after);
        return after.getLabel();
    }

    /** A label the method's local variables can be given, as one visited in it is. */
    private static LabelNode labelNode() {
        Label label = new Label();
        LabelNode node = new LabelNode(label);
        label.info = node;
        return node;
    }

    private static ComposeShape.Found at(MethodNode method, int opcode) {
        return at(method, opcode, false);
    }

    /** The shape of the first instruction of [opcode], or the [last] one. */
    private static ComposeShape.Found at(MethodNode method, int opcode, boolean last) {
        return ComposeShape.of("com/astrovm/crosstune/ScreenKt", method).at(method.instructions.indexOf(find(method, opcode, last)));
    }

    private static ComposeShape.Found first(MethodNode method, int opcode) {
        return at(method, opcode, false);
    }

    private static AbstractInsnNode find(MethodNode method, int opcode, boolean last) {
        AbstractInsnNode found = null;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn.getOpcode() == opcode) {
                found = insn;
                if (!last) return found;
            }
        }
        if (found == null) throw new AssertionError("No " + opcode);
        return found;
    }
}
