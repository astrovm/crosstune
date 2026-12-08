package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.Test;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.pitest.bytecode.analysis.ClassTree;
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
    public void onAChangedLineTheAppsMethodIsMutatedAndKotlinsBridgeToItIsnt() throws IOException {
        MutationInterceptor changed = interceptor(List.of(WORDS.substring(0, WORDS.lastIndexOf('/') + 1) + "Words.kt:" + LINE));
        changed.begin(new ClassTree(words()));
        List<MutationDetails> kept = List.copyOf(changed.intercept(List.of(returning("length"), returning("getLength")), null));
        changed.end();
        assertEquals(List.of("getLength"), kept.stream().map(MutationDetails::getMethod).collect(Collectors.toList()));
    }

    @Test
    public void onALineNotChangedNeitherIsMutated() throws IOException {
        MutationInterceptor changed = interceptor(List.of("com/astrovm/crosstune/Words.kt:" + (LINE + 1)));
        changed.begin(new ClassTree(words()));
        assertEquals(List.of(), List.copyOf(changed.intercept(List.of(returning("length"), returning("getLength")), null)));
        changed.end();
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
        return interceptor(lines, null);
    }

    private static MutationInterceptor interceptor(List<String> lines, Path labels) throws IOException {
        Path file = Files.createTempFile("changed", ".txt");
        file.toFile().deleteOnExit();
        Files.write(file, lines);
        Map<String, List<String>> values = labels == null
            ? Map.of("file", List.of(file.toString()))
            : Map.of("file", List.of(file.toString()), "labels", List.of(labels.toString()));
        FeatureSetting setting = new FeatureSetting("CHANGED", ToggleStatus.ACTIVATE, values);
        return new ChangedLinesFactory().createInterceptor(new InterceptorParameters(setting, null, null, null, null, null, null));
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
