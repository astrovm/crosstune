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
import java.util.stream.IntStream;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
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
 */
public class ComposeShapesTest {

    private static final String SHAPES = "com.astrovm.crosstune.ComposeShapesKt";
    /** How long ComposeShapes.kt is: lines past it are what Kotlin inlined, which the diff never lists. */
    private static final int LINES = 50;

    @Test
    public void defaultMasksAreNamedByTheirArgument() {
        // Line 16 fills in count = 2 and loud = false, and marks them in $dirty: a check and its and, for each.
        List<String> defaults = on(16, "Defaults").stream().filter(mutant -> mutant.contains(": DEFAULT")).collect(Collectors.toList());
        assertEquals(List.of(
            "16 Replaced bitwise AND with OR: DEFAULT count",
            "16 Replaced bitwise AND with OR: DEFAULT count",
            "16 Replaced bitwise AND with OR: DEFAULT loud",
            "16 Replaced bitwise AND with OR: DEFAULT loud",
            "16 negated conditional: DEFAULT count",
            "16 negated conditional: DEFAULT count",
            "16 negated conditional: DEFAULT loud",
            "16 negated conditional: DEFAULT loud"
        ), defaults);
        assertEquals(List.of(
            "17 negated conditional",
            "17 removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk"
        ), on(17, "Defaults"));
    }

    @Test
    public void aRemembersKeyChecksAreNamedByTheirKeys() {
        assertEquals(List.of(
            "23 Replaced bitwise AND with OR: REMEMBER text,count",
            "23 Replaced bitwise AND with OR: REMEMBER text,count",
            "23 Replaced bitwise OR with AND: REMEMBER text,count",
            "23 negated conditional: REMEMBER text,count",
            "23 negated conditional: REMEMBER text,count"
        ), on(23, "Keyed"));
        // if (loud) on the same line is the app's.
        assertEquals(List.of(
            "24 Replaced bitwise AND with OR: REMEMBER text,count,loud",
            "24 Replaced bitwise AND with OR: REMEMBER text,count,loud",
            "24 Replaced bitwise AND with OR: REMEMBER text,count,loud",
            "24 Replaced bitwise OR with AND: REMEMBER text,count,loud",
            "24 Replaced bitwise OR with AND: REMEMBER text,count,loud",
            "24 negated conditional",
            "24 negated conditional: REMEMBER text,count,loud",
            "24 negated conditional: REMEMBER text,count,loud",
            "24 negated conditional: REMEMBER text,count,loud"
        ), on(24, "Keyed"));
    }

    @Test
    public void bitsPassedOnAreNamedByTheArgumentTheyreOf() {
        // Line 33 passes AnimatedVisibility 1572864 | (14 & Column's $changed) | (112 & $dirty): Column's bits
        // aren't of an argument of PassesBits, $dirty's 112 are of shown.
        assertEquals(List.of(
            "32 Replaced bitwise AND with OR: BITS text",
            "32 Replaced bitwise OR with AND: BITS text",
            "32 removed call to androidx/compose/material3/TextKt::Text-Nvy7gAk"
        ), on(32, "PassesBits"));
        assertEquals(List.of(
            "33 Replaced bitwise AND with OR: BITS",
            "33 Replaced bitwise AND with OR: BITS shown",
            "33 Replaced bitwise OR with AND: BITS",
            "33 Replaced bitwise OR with AND: BITS shown",
            "33 removed call to androidx/compose/animation/AnimatedVisibilityKt::AnimatedVisibility"
        ), on(33, "PassesBits"));
    }

    @Test
    public void whetherToSkipIsNamedByTheArgumentsItReads() {
        List<String> header = on(30, "PassesBits");
        assertTrue(header.toString(), header.stream().allMatch(mutant -> mutant.contains(": BITS")));
        assertTrue(header.toString(), header.contains("30 negated conditional: BITS text,shown"));
    }

    @Test
    public void theRestartAtAClosingBraceIsNamed() {
        for (String[] closing : new String[][] {{"18", "Defaults"}, {"26", "Keyed"}, {"37", "PassesBits"}, {"43", "ReadsState"}}) {
            assertEquals(List.of(
                closing[0] + " negated conditional: RESTART",
                closing[0] + " removed call to androidx/compose/runtime/ScopeUpdateScope::updateScope: RESTART"
            ), on(Integer.parseInt(closing[0]), closing[1]));
        }
    }

    @Test
    public void theAppsOwnBitMathAndConditionsAreKeptUnnamed() {
        assertEquals(List.of(
            "47 Replaced Shift Left with Shift Right",
            "47 Replaced bitwise AND with OR",
            "47 Replaced bitwise OR with AND",
            "48 Replaced bitwise OR with AND",
            "48 changed conditional boundary",
            "48 negated conditional",
            "48 negated conditional",
            "49 Replaced XOR with AND",
            "49 negated conditional",
            "49 negated conditional",
            "49 negated conditional",
            "49 replaced int return with 0 for com/astrovm/crosstune/ComposeShapesKt::handWritten"
        ), kept("handWritten"));
    }

    @Test
    public void noComposeMaskIsLeftOut() {
        // Every mutant of a composable's first line, where Compose works out $dirty, is kept and named: main's
        // filter kept none of these 15.
        List<String> header = on(22, "Keyed");
        assertEquals(header.toString(), 15, header.size());
        assertTrue(header.toString(), header.stream().allMatch(mutant -> mutant.contains(": BITS")));
    }

    private static List<String> on(int line, String method) {
        return kept(method).stream().filter(mutant -> mutant.startsWith(line + " ")).collect(Collectors.toList());
    }

    /** The mutants of [method] the filter keeps, as "line description", in order. */
    private static List<String> kept(String method) {
        byte[] bytes = shapes();
        List<MutationDetails> mutants = new GregorEngineFactory().createEngine(EngineArguments.arguments())
            .createMutator(name -> name.replace('/', '.').equals(SHAPES) ? Optional.of(bytes) : Optional.empty())
            .findMutations(ClassName.fromString(SHAPES));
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

    private static byte[] shapes() {
        try (InputStream in = ComposeShapesTest.class.getResourceAsStream("/compose-shapes/ComposeShapesKt.class")) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
