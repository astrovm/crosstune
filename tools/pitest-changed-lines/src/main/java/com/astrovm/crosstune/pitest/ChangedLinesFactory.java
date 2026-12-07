package com.astrovm.crosstune.pitest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.objectweb.asm.tree.MethodNode;
import org.pitest.bytecode.analysis.ClassTree;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.InterceptorType;
import org.pitest.mutationtest.build.MutationInterceptor;
import org.pitest.mutationtest.build.MutationInterceptorFactory;
import org.pitest.mutationtest.engine.Mutater;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.plugin.Feature;
import org.pitest.plugin.FeatureParameter;
import org.pitest.util.Log;

/**
 * Keeps the mutants on the lines listed in a file, one "com/astrovm/crosstune/File.kt:12" a line,
 * which scripts/mutants.py writes from a branch's diff. Lines Kotlin inlined from elsewhere are
 * numbered past the end of the file, so they're never on the list.
 *
 * With labels[...], it also writes which of Compose's shapes each mutant it keeps is part of (ComposeShape),
 * a line each, so the mutants that live can be named with what would kill them: class, method, its
 * descriptor, mutator, instruction, shape and the names it's about, by tabs.
 */
public final class ChangedLinesFactory implements MutationInterceptorFactory {

    private static final FeatureParameter FILE = FeatureParameter.named("file")
        .withDescription("The file listing the changed lines");
    private static final FeatureParameter LABELS = FeatureParameter.named("labels")
        .withDescription("The file to add each mutant's Compose shape to");

    @Override
    public String description() {
        return "Only the mutants on changed lines";
    }

    @Override
    public Feature provides() {
        return Feature.named("CHANGED")
            .withDescription(description())
            .withOnByDefault(false)
            .withParameter(FILE)
            .withParameter(LABELS);
    }

    @Override
    public MutationInterceptor createInterceptor(InterceptorParameters params) {
        Path file = Path.of(params.getString(FILE).orElseThrow(() -> new IllegalArgumentException("CHANGED needs file[...]")));
        try {
            return new ChangedLines(new HashSet<>(Files.readAllLines(file)), params.getString(LABELS).map(Path::of).orElse(null));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static final class ChangedLines implements MutationInterceptor {
        private final Set<String> lines;
        private final Path labels;
        private final Map<MethodNode, Optional<GeneratedCode>> methods = new HashMap<>();
        private final Map<MethodNode, Optional<ComposeShape>> shapes = new HashMap<>();
        private final List<String> labelled = new ArrayList<>();
        private ClassTree clazz;

        ChangedLines(Set<String> lines, Path labels) {
            this.lines = lines;
            this.labels = labels;
        }

        @Override
        public InterceptorType type() {
            return InterceptorType.FILTER;
        }

        @Override
        public void begin(ClassTree clazz) {
            this.clazz = clazz;
            methods.clear();
            shapes.clear();
        }

        @Override
        public Collection<MutationDetails> intercept(Collection<MutationDetails> mutations, Mutater m) {
            List<MutationDetails> kept = mutations.stream().filter(this::changed).filter(it -> !isJunk(it)).collect(Collectors.toList());
            if (labels != null) kept.forEach(this::label);
            return kept;
        }

        @Override
        public void end() {
            if (!labelled.isEmpty()) {
                // Labels only help read the report: when they can't be written, the run goes on without them.
                try {
                    Files.createDirectories(labels.toAbsolutePath().getParent());
                    Files.write(labels, labelled, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (IOException e) {
                    Log.getLogger().warning("Compose shapes not written to " + labels + ": " + e);
                }
            }
            clazz = null;
            methods.clear();
            shapes.clear();
            labelled.clear();
        }

        /** Adds [mutation]'s shape; a shape that can't be told costs its label, never the run. */
        private void label(MutationDetails mutation) {
            try {
                shapeOf(mutation).ifPresent(labelled::add);
            } catch (RuntimeException e) {
                Log.getLogger().warning("No Compose shape for " + mutation.getId() + ": " + e);
            }
        }

        private Optional<String> shapeOf(MutationDetails mutation) {
            String owner = clazz.name().asInternalName();
            return clazz.method(mutation.getId().getLocation())
                .flatMap(method -> shapes.computeIfAbsent(method.rawNode(), node -> Optional.ofNullable(ComposeShape.of(owner, node))))
                .map(shape -> shape.at(mutation.getInstructionIndex()))
                .map(found -> String.join("\t",
                    mutation.getClassName().asJavaName(),
                    mutation.getMethod(),
                    mutation.getId().getLocation().getMethodDesc(),
                    mutation.getMutator(),
                    // The index the report gives, one past the instruction's in the method.
                    String.valueOf(mutation.getFirstIndex()),
                    found.kind().name(),
                    String.join(",", found.names())));
        }

        private boolean changed(MutationDetails mutation) {
            String className = mutation.getClassName().asInternalName();
            String folder = className.substring(0, className.lastIndexOf('/') + 1);
            return lines.contains(folder + mutation.getFilename() + ":" + mutation.getLineNumber());
        }

        /**
         * What Kotlin and Compose add to the app's code, which no test of the app's behavior can tell
         * is changed: Kotlin's null checks and a coroutine's checks on its result, and what Compose
         * adds to a composable to skip it and trace it, which only makes it slower. Calls are named in
         * their mutants' descriptions; the rest is told by GeneratedCode.
         */
        private boolean isJunk(MutationDetails mutation) {
            String description = mutation.getDescription();
            return description.contains("kotlin/jvm/internal/Intrinsics")
                || description.contains("kotlin/ResultKt")
                || description.contains("androidx/compose/runtime/Composer")
                || description.contains("androidx/compose/runtime/ComposerKt")
                || isBridge(mutation)
                || isGenerated(mutation);
        }

        /**
         * A bridge: Kotlin's length() to getLength() in a CharSequence of its own, or contains(Object) to
         * contains(MatchGroup) in a collection. PIT counts no test as running a bridge (its BridgeMethodFilter),
         * so each mutant in one would show as never run, though the tests run it. Kotlin, unlike javac, doesn't
         * mark them synthetic, which is what keeps PIT from changing javac's.
         */
        private boolean isBridge(MutationDetails mutation) {
            return clazz.method(mutation.getId().getLocation()).map(method -> GeneratedCode.bridge(method.rawNode())).orElse(false);
        }

        private boolean isGenerated(MutationDetails mutation) {
            String owner = clazz.name().asInternalName();
            String superName = clazz.rawNode().superName;
            return clazz.method(mutation.getId().getLocation())
                .flatMap(method -> methods.computeIfAbsent(method.rawNode(), node -> Optional.ofNullable(GeneratedCode.of(owner, superName, node))))
                .map(generated -> generated.at(mutation.getInstructionIndex()))
                .orElse(false);
        }
    }
}
