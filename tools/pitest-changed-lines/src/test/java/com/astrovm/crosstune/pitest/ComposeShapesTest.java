package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.pitest.bytecode.analysis.ClassTree;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.EngineArguments;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.MutationInterceptor;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.gregor.config.GregorEngineFactory;
import org.pitest.plugin.FeatureSetting;
import org.pitest.plugin.ToggleStatus;

/**
 * The CHANGED filter on what Kotlin and the Compose compiler really write: compose-shapes/ComposeShapesKt.class is
 * compose-shapes/ComposeShapes.kt.txt, built in the app as ComposeShapes.kt. Every one of its lines counts as changed,
 * and PIT's default mutators make the mutants, so what's kept is what a pull request adding it would be asked to kill.
 * Each is shown as "line description", then ": SHAPE names" when it's part of one of Compose's shapes.
 *
 * <p>The classes were built with Kotlin and its Compose compiler plugin 2.4.21, the Compose BOM 2026.11.01 and
 * JDK Temurin 25.0.5, from the app at the commit that added them. theSampleIsBuiltWithTheReposKotlin fails when
 * the repo's Kotlin moves on. To build them again, from the repo's root:
 * <ol>
 *   <li>cp tools/pitest-changed-lines/src/test/resources/compose-shapes/ComposeShapes.kt.txt app/src/main/java/com/astrovm/crosstune/ComposeShapes.kt</li>
 *   <li>./gradlew :app:compilePlayDebugKotlin :app:compilePlayReleaseKotlin</li>
 *   <li>For each of ComposeShapesKt.class and ShapesHolder.class, copy it from
 *       app/build/intermediates/built_in_kotlinc/playDebug/compilePlayDebugKotlin/classes/com/astrovm/crosstune/ to compose-shapes/,
 *       and from app/build/intermediates/built_in_kotlinc/playRelease/compilePlayReleaseKotlin/classes/com/astrovm/crosstune/ to
 *       compose-shapes/release/.</li>
 *   <li>rm app/src/main/java/com/astrovm/crosstune/ComposeShapes.kt, then run these tests. A line that moved is
 *       Kotlin's new code: check what it keeps before changing what's expected.</li>
 * </ol>
 * To see the labels in a real PIT run as well, copy ComposeShapesTest.kt.txt to
 * app/src/test/java/com/astrovm/crosstune/ComposeShapesTest.kt, list each line of ComposeShapes.kt in a file, and run
 * ./gradlew :app:pitestDebug -PmutateLines=FILE -PmutateClasses=com.astrovm.crosstune.ComposeShapesKt,com.astrovm.crosstune.ShapesHolder
 * -PmutateTests=com.astrovm.crosstune.ComposeShapesTest; app/build/mutants/shapes.tsv has the labels.
 */
public class ComposeShapesTest {

    private static final String SHAPES = "com.astrovm.crosstune.ComposeShapesKt";
    private static final String HOLDER = "com.astrovm.crosstune.ShapesHolder";
    /** The app's debug build, which the app's PIT runs mutate, and its release build, which names what it inlines another way. */
    private static final String DEBUG = "";
    private static final String RELEASE = "release/";
    /** How long ComposeShapes.kt is: lines past it are what Kotlin inlined, which the diff never lists. */
    private static final int LINES = 85;

    @Test
    public void defaultMasksAreNamedByTheirArgument() {
        // Line 17 fills in count = 2 and loud = false, and marks them in $dirty: a check and its and, for each.
        List<String> defaults = on(17, "Defaults").stream().filter(mutant -> mutant.contains(": DEFAULT")).collect(Collectors.toList());
        assertEquals(List.of(
            "17 Replaced bitwise AND with OR: DEFAULT count",
            "17 Replaced bitwise AND with OR: DEFAULT count",
            "17 Replaced bitwise AND with OR: DEFAULT loud",
            "17 Replaced bitwise AND with OR: DEFAULT loud",
            "17 negated conditional: DEFAULT count",
            "17 negated conditional: DEFAULT count",
            "17 negated conditional: DEFAULT loud",
            "17 negated conditional: DEFAULT loud"
        ), defaults);
        assertEquals(List.of(
            "18 negated conditional",
            "18 removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk"
        ), on(18, "Defaults"));
    }

    @Test
    public void aRemembersKeyChecksAreNamedByTheirKeys() {
        assertEquals(List.of(
            "24 Replaced bitwise AND with OR: REMEMBER text,count",
            "24 Replaced bitwise AND with OR: REMEMBER text,count",
            "24 Replaced bitwise OR with AND: REMEMBER text,count",
            "24 negated conditional: REMEMBER text,count",
            "24 negated conditional: REMEMBER text,count"
        ), on(24, "Keyed"));
        // if (loud) on the same line is the app's.
        assertEquals(List.of(
            "25 Replaced bitwise AND with OR: REMEMBER text,count,loud",
            "25 Replaced bitwise AND with OR: REMEMBER text,count,loud",
            "25 Replaced bitwise AND with OR: REMEMBER text,count,loud",
            "25 Replaced bitwise OR with AND: REMEMBER text,count,loud",
            "25 Replaced bitwise OR with AND: REMEMBER text,count,loud",
            "25 negated conditional",
            "25 negated conditional: REMEMBER text,count,loud",
            "25 negated conditional: REMEMBER text,count,loud",
            "25 negated conditional: REMEMBER text,count,loud"
        ), on(25, "Keyed"));
    }

    @Test
    public void bitsPassedOnAreNamedByTheArgumentTheyreOf() {
        // Line 34 passes AnimatedVisibility 1572864 | (14 & Column's $changed) | (112 & $dirty): Column's bits
        // aren't of an argument of PassesBits, $dirty's 112 are of shown.
        assertEquals(List.of(
            "33 Replaced bitwise AND with OR: BITS text",
            "33 Replaced bitwise OR with AND: BITS text",
            "33 removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk"
        ), on(33, "PassesBits"));
        assertEquals(List.of(
            "34 Replaced bitwise AND with OR: BITS",
            "34 Replaced bitwise AND with OR: BITS shown",
            "34 Replaced bitwise OR with AND: BITS",
            "34 Replaced bitwise OR with AND: BITS shown",
            "34 removed call to androidx/compose/animation/AnimatedVisibilityKt::AnimatedVisibility"
        ), on(34, "PassesBits"));
    }

    @Test
    public void whetherToSkipIsNamedByTheArgumentsItReads() {
        List<String> header = on(31, "PassesBits");
        assertTrue(header.toString(), header.stream().allMatch(mutant -> mutant.contains(": BITS")));
        assertTrue(header.toString(), header.contains("31 negated conditional: BITS text,shown"));
    }

    @Test
    public void theRestartAtAClosingBraceIsNamed() {
        for (String[] closing : new String[][] {{"19", "Defaults"}, {"27", "Keyed"}, {"38", "PassesBits"}, {"44", "ReadsState"}}) {
            assertEquals(List.of(
                closing[0] + " negated conditional: RESTART",
                closing[0] + " removed call to androidx/compose/runtime/ScopeUpdateScope::updateScope: RESTART"
            ), on(Integer.parseInt(closing[0]), closing[1]));
        }
    }

    @Test
    public void theAppsOwnBitMathAndConditionsAreKeptUnnamed() {
        assertEquals(List.of(
            "48 Replaced Shift Left with Shift Right",
            "48 Replaced bitwise AND with OR",
            "48 Replaced bitwise OR with AND",
            "49 Replaced bitwise OR with AND",
            "49 changed conditional boundary",
            "49 negated conditional",
            "49 negated conditional",
            "50 Replaced XOR with AND",
            "50 negated conditional",
            "50 negated conditional",
            "50 negated conditional",
            "50 replaced int return with 0 for com/astrovm/crosstune/ComposeShapesKt::handWritten"
        ), kept("handWritten"));
    }

    @Test
    public void noComposeMaskIsLeftOut() {
        // Every mutant of a composable's first line, where Compose works out $dirty, is kept and named: main's
        // filter kept none of these 15.
        List<String> header = on(23, "Keyed");
        assertEquals(header.toString(), 15, header.size());
        assertTrue(header.toString(), header.stream().allMatch(mutant -> mutant.contains(": BITS")));
    }

    @Test
    public void theSampleIsBuiltWithTheReposKotlin() throws IOException {
        // Kotlin's metadata version is its language version, major.minor. A Kotlin bump changes what the
        // Compose compiler writes, so the sample is built again with it (see the class's Javadoc).
        Matcher plugin = Pattern.compile("id\\(\"org\\.jetbrains\\.kotlin\\.plugin\\.compose\"\\) version \"(\\d+)\\.(\\d+)\\.")
            .matcher(Files.readString(Path.of(System.getProperty("crosstune.rootBuild"))));
        assertTrue("the Compose compiler plugin's version in build.gradle.kts", plugin.find());
        List<Integer> repo = List.of(Integer.parseInt(plugin.group(1)), Integer.parseInt(plugin.group(2)));
        for (String[] built : new String[][] {{DEBUG, SHAPES}, {DEBUG, HOLDER}, {RELEASE, SHAPES}, {RELEASE, HOLDER}}) {
            assertEquals(built[0] + built[1] + " was built with Kotlin " + metadataVersion(compiled(built[0], built[1])) + ": build it again", repo,
                metadataVersion(compiled(built[0], built[1])).subList(0, 2));
        }
    }

    @Test
    public void aRememberOfOneKeyIsNamedByIt() {
        for (String build : List.of(DEBUG, RELEASE)) {
            assertEquals(build, List.of(
                "56 Replaced bitwise AND with OR: REMEMBER text",
                "56 negated conditional: REMEMBER text"
            ), on(build, SHAPES, 56, "OneKey"));
        }
    }

    @Test
    public void theReleaseBuildsRemembersAreNamedAsTheDebugBuilds() {
        // The release build names the remember's local invalid$iv, the debug build invalid\1.
        for (int line : new int[] {24, 25}) {
            assertEquals(on(DEBUG, SHAPES, line, "Keyed"), on(RELEASE, SHAPES, line, "Keyed"));
        }
    }

    @Test
    public void theReleaseBuildsInlinedChangedIsNotNamedByTheEnclosingComposable() {
        // In a release build, the inlined Column lambda's $changed local has no \6 suffix; it sits past
        // PassesBits's parameters, so its bits aren't text's.
        assertEquals(on(DEBUG, SHAPES, 34, "PassesBits"), on(RELEASE, SHAPES, 34, "PassesBits"));
    }

    @Test
    public void aNonInlinedLambdasCapturesHaveNoChangedBits() {
        // KeyedChildren$lambda$0 captures ($text, $count) with no lambda parameters; PassesBits$lambda$0$0
        // captures $text before its receiver $this$AnimatedVisibility. Their shouldExecute masks check the
        // lambda's own bit past its parameters, so neither check names a capture or shifts onto the receiver.
        for (String lambda : List.of("KeyedChildren$lambda$0", "PassesBits$lambda$0$0")) {
            MethodNode method = compiledMethod(DEBUG, SHAPES, lambda);
            int iand = firstOpcode(method, Opcodes.IAND);
            assertEquals(lambda, new ComposeShape.Found(ComposeShape.Kind.BITS, List.of()),
                ComposeShape.of("com/astrovm/crosstune/ComposeShapesKt", method).at(iand));
        }
    }

    @Test
    public void keysALambdaCapturedAreNamed() {
        // remember(text, count) in a content lambda: the lambda has them as $text and $count.
        assertEquals(List.of(
            "64 Replaced bitwise OR with AND: REMEMBER text,count",
            "64 removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk"
        ), kept(DEBUG, SHAPES, "KeyedChildren$lambda$0"));
    }

    @Test
    public void aMemberComposablesReceiverIsNamedAfterItsArguments() {
        List<String> bits = on(DEBUG, HOLDER, 76, "Member").stream().filter(mutant -> mutant.contains(": BITS")).collect(Collectors.toList());
        assertTrue(bits.toString(), bits.contains("76 Replaced bitwise AND with OR: BITS this"));
        assertTrue(bits.toString(), bits.contains("76 Replaced bitwise OR with AND: BITS this"));
        assertEquals(bits.toString(), 2, bits.stream().filter("76 negated conditional: BITS this"::equals).count());
        assertTrue(bits.toString(), bits.contains("76 negated conditional: BITS count,loud,this"));
    }

    @Test
    public void aSecondDefaultMaskIsOfTheThirtySecondArgumentOn() {
        List<String> defaults = on(DEBUG, SHAPES, 83, "Many").stream().filter(mutant -> mutant.contains(": DEFAULT")).collect(Collectors.toList());
        assertEquals(List.of(
            "83 Replaced bitwise AND with OR: DEFAULT p31",
            "83 Replaced bitwise AND with OR: DEFAULT p31",
            "83 Replaced bitwise AND with OR: DEFAULT p32",
            "83 Replaced bitwise AND with OR: DEFAULT p32",
            "83 Replaced bitwise AND with OR: DEFAULT p33",
            "83 Replaced bitwise AND with OR: DEFAULT p33",
            "83 negated conditional: DEFAULT p31",
            "83 negated conditional: DEFAULT p31",
            "83 negated conditional: DEFAULT p32",
            "83 negated conditional: DEFAULT p32",
            "83 negated conditional: DEFAULT p33",
            "83 negated conditional: DEFAULT p33"
        ), defaults);
    }

    /** The mv of the class's kotlin.Metadata: the Kotlin language version it was built with. */
    private static List<Integer> metadataVersion(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (AnnotationNode annotation : node.visibleAnnotations) {
            if (!annotation.desc.equals("Lkotlin/Metadata;")) continue;
            for (int i = 0; i < annotation.values.size(); i += 2) {
                if (annotation.values.get(i).equals("mv")) {
                    // ASM reads an annotation's int[] as a list of Integer.
                    return ((List<?>) annotation.values.get(i + 1)).stream().map(Integer.class::cast).collect(Collectors.toList());
                }
            }
        }
        throw new AssertionError("No kotlin.Metadata");
    }

    private static List<String> on(String build, String clazz, int line, String method) {
        return kept(build, clazz, method).stream().filter(mutant -> mutant.startsWith(line + " ")).collect(Collectors.toList());
    }

    private static List<String> on(int line, String method) {
        return kept(method).stream().filter(mutant -> mutant.startsWith(line + " ")).collect(Collectors.toList());
    }

    /** The mutants of [method] in the debug build's ComposeShapesKt that the filter keeps, as "line description", in order. */
    private static List<String> kept(String method) {
        return kept(DEBUG, SHAPES, method);
    }

    /** The mutants of [method] of the class [clazz] of the [build], which the filter keeps. */
    private static List<String> kept(String build, String clazz, String method) {
        byte[] bytes = compiled(build, clazz);
        List<MutationDetails> mutants = new GregorEngineFactory().createEngine(EngineArguments.arguments())
            .createMutator(name -> name.replace('/', '.').equals(clazz) ? Optional.of(bytes) : Optional.empty())
            .findMutations(ClassName.fromString(clazz));
        Path labels = temporary();
        MutationInterceptor changed = everyLine(labels);
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.EXPAND_FRAMES);
        changed.begin(new ClassTree(node));
        List<MutationDetails> left = List.copyOf(changed.intercept(mutants, null));
        changed.end();
        Map<String, String> shapes = new HashMap<>();
        for (String line : read(labels)) {
            String[] fields = line.split("\t", -1);
            shapes.put(fields[1] + fields[2] + fields[3] + fields[4], fields[5] + (fields[6].isEmpty() ? "" : " " + fields[6]));
        }
        return left.stream()
            .filter(mutant -> mutant.getMethod().equals(method))
            .map(mutant -> {
                String shape = shapes.get(mutant.getMethod() + mutant.getId().getLocation().getMethodDesc() + mutant.getMutator() + mutant.getFirstIndex());
                return mutant.getLineNumber() + " " + mutant.getDescription() + (shape == null ? "" : ": " + shape);
            })
            .sorted()
            .collect(Collectors.toList());
    }

    /** CHANGED with every line of ComposeShapes.kt, writing each mutant's shape to [labels]. */
    private static MutationInterceptor everyLine(Path labels) {
        try {
            Path file = temporary();
            Files.write(file, IntStream.rangeClosed(1, LINES).mapToObj(line -> "com/astrovm/crosstune/ComposeShapes.kt:" + line).collect(Collectors.toList()));
            FeatureSetting setting = new FeatureSetting("CHANGED", ToggleStatus.ACTIVATE, Map.of("file", List.of(file.toString()), "labels", List.of(labels.toString())));
            return new ChangedLinesFactory().createInterceptor(new InterceptorParameters(setting, null, null, null, null, null, null));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path temporary() {
        try {
            Path file = Files.createTempFile("shapes", ".txt");
            file.toFile().deleteOnExit();
            Files.delete(file);
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> read(Path file) {
        try {
            return Files.exists(file) ? Files.readAllLines(file) : List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static MethodNode compiledMethod(String build, String clazz, String name) {
        ClassNode node = new ClassNode();
        new ClassReader(compiled(build, clazz)).accept(node, ClassReader.EXPAND_FRAMES);
        return node.methods.stream().filter(m -> m.name.equals(name)).findFirst()
            .orElseThrow(() -> new AssertionError("No " + name + " in " + clazz));
    }

    private static int firstOpcode(MethodNode method, int opcode) {
        for (int i = 0; i < method.instructions.size(); i++) {
            AbstractInsnNode insn = method.instructions.get(i);
            if (insn.getOpcode() == opcode) return i;
        }
        throw new AssertionError("No opcode " + opcode + " in " + method.name);
    }

    /** The class [clazz] as the app's [build] built it. */
    private static byte[] compiled(String build, String clazz) {
        try (InputStream in = ComposeShapesTest.class.getResourceAsStream("/compose-shapes/" + build + clazz.substring(clazz.lastIndexOf('.') + 1) + ".class")) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
