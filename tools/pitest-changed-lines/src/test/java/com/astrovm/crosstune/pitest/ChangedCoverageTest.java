package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.pitest.mutationtest.config.ConfigurationUpdater;
import org.pitest.mutationtest.config.ReportOptions;
import org.pitest.plugin.FeatureSetting;
import org.pitest.plugin.ToggleStatus;

/** The names of classes and their tests need not start with the name of the Kotlin file. */
public class ChangedCoverageTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void coverageKeepsEveryClassOnTheLineAndTheSameTests() throws IOException {
        ReportOptions options = app();
        select(options, "song/Words.kt:7");
        var code = options.getTargetClassesFilter();
        assertTrue(code.test("song.Lyrics"));
        assertTrue(code.test("song.Card$Row"));
        assertFalse(code.test("song.OtherLine"));
        assertFalse(code.test("song.OtherFile"));
        assertFalse(code.test("song.player.Lyrics"));
        assertTrue(options.getTargetTestsFilter().test("song.PlayerTest"));
        assertFalse(options.getTargetTestsFilter().test("outside.PlayerTest"));
    }

    @Test
    public void neitherAnExplicitTestNorAnExplicitCodeFilterIsWidened() throws IOException {
        ReportOptions options = app();
        options.setTargetClasses(List.of("song.Card*"));
        options.setTargetTests(List.of("outside.OnlyTest"::equals));
        select(options, "song/Words.kt:7");
        assertTrue(options.getTargetClassesFilter().test("song.Card$Row"));
        assertFalse(options.getTargetClassesFilter().test("song.Lyrics"));
        assertTrue(options.getTargetTestsFilter().test("outside.OnlyTest"));
        assertFalse(options.getTargetTestsFilter().test("song.CardTest"));
    }

    @Test
    public void aMissingListIsAnError() throws IOException {
        ReportOptions options = app();
        var updater = new ChangedLinesFactory();
        var absent = new FeatureSetting("CHANGED", ToggleStatus.ACTIVATE, Map.of());
        assertThrows(IllegalArgumentException.class, () -> updater.updateConfig(absent, options));
        String missing = temp.getRoot().toPath().resolve("missing.txt").toString();
        var missingFile = new FeatureSetting("CHANGED", ToggleStatus.ACTIVATE, Map.of("file", List.of(missing)));
        assertThrows(UncheckedIOException.class, () -> updater.updateConfig(missingFile, options));
    }

    @Test
    public void aCommentAloneLeavesTheOriginalRunInPlace() throws IOException {
        ReportOptions options = app();
        select(options, "song/Words.kt:6");
        assertTrue(options.getTargetClassesFilter().test("song.OtherFile"));
        assertTrue(options.getTargetTestsFilter().test("song.OtherTest"));
    }

    private ReportOptions app() throws IOException {
        Path dir = temp.newFolder().toPath();
        example(dir, "song/Lyrics", "Words.kt", 7);
        example(dir, "song/Card$Row", "Words.kt", 7);
        example(dir, "song/OtherLine", "Words.kt", 70);
        example(dir, "song/OtherFile", "Other.kt", 7);
        example(dir, "song/player/Lyrics", "Words.kt", 7);
        ReportOptions options = new ReportOptions();
        options.setClassPathElements(List.of(dir.toString()));
        options.setCodePaths(List.of(dir.toString()));
        options.setTargetClasses(List.of("song.*"));
        return options;
    }

    private static void example(Path dir, String name, String source, int line) throws IOException {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        writer.visitSource(source, null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "play", "()V", null, null);
        method.visitCode();
        Label start = new Label();
        method.visitLabel(start);
        method.visitLineNumber(line, start);
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(0, 0);
        method.visitEnd();
        writer.visitEnd();
        Path file = dir.resolve(name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }

    private void select(ReportOptions options, String line) throws IOException {
        Path file = temp.newFile().toPath();
        Files.writeString(file, line);
        var feature = new FeatureSetting("CHANGED", ToggleStatus.ACTIVATE, Map.of("file", List.of(file.toString())));
        for (ConfigurationUpdater updater : ServiceLoader.load(ConfigurationUpdater.class)) {
            if (updater.getClass().equals(ChangedLinesFactory.class)) updater.updateConfig(feature, options);
        }
    }
}
