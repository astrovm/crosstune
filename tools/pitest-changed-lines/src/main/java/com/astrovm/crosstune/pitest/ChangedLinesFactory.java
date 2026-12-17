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
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.pitest.bytecode.analysis.ClassTree;
import org.pitest.classinfo.ClassByteArraySource;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.InterceptorType;
import org.pitest.mutationtest.build.MutationInterceptor;
import org.pitest.mutationtest.build.MutationInterceptorFactory;
import org.pitest.mutationtest.config.ConfigurationUpdater;
import org.pitest.mutationtest.config.ReportOptions;
import org.pitest.mutationtest.engine.Mutater;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.plugin.Feature;
import org.pitest.plugin.FeatureParameter;
import org.pitest.plugin.FeatureSetting;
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
public final class ChangedLinesFactory implements MutationInterceptorFactory, ConfigurationUpdater {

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
        return new ChangedLines(readLines(params.getString(FILE)), params.source(), params.getString(LABELS).map(Path::of).orElse(null));
    }

    private static Set<String> readLines(Optional<String> name) {
        Path file = Path.of(name.orElseThrow(() -> new IllegalArgumentException("CHANGED needs file[...]")));
        try {
            return new HashSet<>(Files.readAllLines(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * PIT keeps every test on every covered block, even in classes whose mutants we'd all throw away.
     * Read the line tables before it gathers coverage. A Kotlin file can give any number of classes,
     * including classes named for neither the file nor the function that changed.
     */
    @Override
    public void updateConfig(FeatureSetting feature, ReportOptions options) {
        Set<String> lines = readLines(feature.getString("file"));
        try {
            var paths = options.getMutationClassPaths();
            List<String> targets = new ArrayList<>();
            for (ClassName name : paths.code()) {
                byte[] bytes = paths.getClassPath().getClassData(name.asJavaName());
                if (sourceLines(bytes).stream().anyMatch(lines::contains)) targets.add(name.asJavaName());
            }
            // With no explicit test filter PIT also uses the target classes to find tests. Keep that
            // search exactly as it was. With no executable lines, let PIT handle the empty run as usual.
            if (targets.isEmpty()) return;
            options.setTargetTests(List.of(options.getTargetTestsFilter()));
            options.setTargetClasses(targets);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Set<String> sourceLines(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES);
        String path = path(node.name, node.sourceFile);
        Set<String> lines = new HashSet<>();
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof LineNumberNode line) lines.add(path + line.line);
            }
        }
        return lines;
    }

    private static String path(String className, String source) {
        return className.substring(0, className.lastIndexOf('/') + 1) + source + ":";
    }

    private static final class ChangedLines implements MutationInterceptor {
        private final Set<String> lines;
        private final ClassByteArraySource bytes;
        private final Path labels;
        private final Map<MethodNode, Optional<GeneratedCode>> methods = new HashMap<>();
        private final Map<MethodNode, Optional<ComposeShape>> shapes = new HashMap<>();
        private final List<String> labelled = new ArrayList<>();
        private ClassTree clazz;

        ChangedLines(Set<String> lines, ClassByteArraySource bytes, Path labels) {
            this.lines = lines;
            this.bytes = bytes;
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
            return lines.contains(path(mutation.getClassName().asInternalName(), mutation.getFilename()) + mutation.getLineNumber());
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
                || description.contains("kotlin/jvm/internal/InlineMarker")
                || description.contains("kotlin/ResultKt")
                // Kotlin's guard for an index or count past Int.MAX_VALUE. A list never holds that many items, so it never runs.
                || description.contains("kotlin/collections/CollectionsKt::throwIndexOverflow")
                || description.contains("kotlin/collections/CollectionsKt::throwCountOverflow")
                || description.contains("androidx/compose/runtime/Composer")
                || description.contains("androidx/compose/runtime/ComposerKt")
                || AppMutationExclusions.ignore(mutation)
                || clazz.method(mutation.getId().getLocation()).map(method -> ignored(method.rawNode(), mutation)).orElse(false);
        }

        private boolean ignored(MethodNode method, MutationDetails mutation) {
            // PIT does not count a bridge as covered even when it hands arguments on to the app's method.
            if (GeneratedCode.bridge(method) || inlineTemplate(method) || alreadyEmpty(mutation, method)) return true;
            if (emptyCatalogueReply(mutation, method)) return true;
            if (noWindowDisposal(method, mutation)) return true;
            // MusicBrainz asks for the minimum date string, not its object. Either copy of an equal date is the same answer.
            if (mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/MusicBrainz") && method.name.equals("albumOf") &&
                mutation.getDescription().equals("changed conditional boundary") && GeneratedCode.minimumDateTie(method.instructions.get(mutation.getInstructionIndex()))) return true;
            if (equivalentCutoff(method, mutation)) return true;
            if (equivalentDownload(method, mutation)) return true;
            if (linePlayerPageDirection(method, mutation)) return true;
            if (readingProgressGuard(method, mutation)) return true;
            if (fftLoweredStrideGuard(method, mutation)) return true;
            if (sameLinesEntry(method, mutation)) return true;
            if (lyricsEffectKey(method, mutation)) return true;
            if (menuSwitchDefaults(method, mutation)) return true;
            if (mutation.getDescription().equals("negated conditional") &&
                GeneratedCode.parameterOnlyDefaults(method.instructions.get(mutation.getInstructionIndex()))) return true;
            return methods.computeIfAbsent(method, node -> Optional.ofNullable(GeneratedCode.of(clazz.name().asInternalName(), clazz.rawNode().superName, node)))
                .map(generated -> generated.at(mutation.getInstructionIndex()) ||
                    mutation.getDescription().startsWith("replaced return value with null for ") &&
                        generated.returnsOnlyNull(mutation.getInstructionIndex()) ||
                    mutation.getDescription().startsWith("replaced boolean return with false for ") &&
                        generated.returnsOnlyFalse(mutation.getInstructionIndex()))
                .orElse(false);
        }

        private static boolean fftLoweredStrideGuard(MethodNode method, MutationDetails mutation) {
            var change = mutation.getDescription();
            boolean boundary = change.equals("changed conditional boundary");
            return (boundary || change.equals("negated conditional")) &&
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/Fft") &&
                method.name.equals("transform") && method.desc.equals("([D[D[D)V") &&
                GeneratedCode.fftRangeDirection(method.instructions.get(mutation.getInstructionIndex()), boundary);
        }

        /** Skipping the table for one line on a side leaves at most one pair, and both callers need six: no answer changes. */
        private static boolean sameLinesEntry(MethodNode method, MutationDetails mutation) {
            return mutation.getDescription().equals("changed conditional boundary") &&
                mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/LyricsFinder") &&
                method.name.equals("sameLines") && method.desc.equals("(Ljava/util/List;Ljava/util/List;)Ljava/util/List;") &&
                GeneratedCode.reversedIndicesEntry(method.instructions.get(mutation.getInstructionIndex()));
        }

        private static boolean equivalentCutoff(MethodNode method, MutationDetails mutation) {
            if (!mutation.getDescription().equals("changed conditional boundary")) return false;
            return switch (mutation.getClassName().asInternalName()) {
                // Two scripts with the same count cannot both have more than half the letters.
                case "com/astrovm/crosstune/Readings" -> method.name.equals("mostlyIn") &&
                    method.desc.equals("(Ljava/lang/String;)Lcom/astrovm/crosstune/Script;") &&
                    GeneratedCode.maximumCountTie(method.instructions.get(mutation.getInstructionIndex()));
                // The only caller trims each line. Every remainder is trimmed too, so the last space cannot be at zero.
                case "com/astrovm/crosstune/SettingsScreenKt" -> method.name.equals("cutLicenseLine") &&
                    method.desc.equals("(Ljava/lang/String;)Ljava/util/List;") &&
                    GeneratedCode.lastSpaceInTrimmedLine(method.instructions.get(mutation.getInstructionIndex()));
                case "com/astrovm/crosstune/SavedLinesKt" -> savedLineCutoff(method, mutation);
                // With real spectra, all powers are finite. Adding later neighbors cannot make a tied peak win.
                case "com/astrovm/crosstune/ShazamSignature" -> method.name.equals("pickPeaks") &&
                    method.desc.equals("([[D[[DIILjava/util/Map;)V") &&
                    GeneratedCode.shazamFirstPeakTie(method.instructions.get(mutation.getInstructionIndex()));
                // At equality no silence is missing. TapRecording.take of an empty array adds no sample and makes none ready.
                case "com/astrovm/crosstune/PlayedSound$TapRecording" -> method.name.equals("ingest") && method.desc.equals("(IJ)V") &&
                    GeneratedCode.emptyOutputMixGap(method.instructions.get(mutation.getInstructionIndex()));
                default -> false;
            };
        }

        private static boolean equivalentDownload(MethodNode method, MutationDetails mutation) {
            if (!mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/FetchedKt")) return false;
            var instruction = method.instructions.get(mutation.getInstructionIndex());
            return switch (mutation.getDescription()) {
                case "changed conditional boundary" -> method.name.equals("copyWithDigest") &&
                    method.desc.equals("(Ljava/io/InputStream;Ljava/io/OutputStream;Ljava/security/MessageDigest;)V") &&
                    GeneratedCode.downloadEofBoundary(instruction);
                case "removed call to kotlin/io/CloseableKt::closeFinally" -> method.name.equals("fetchChecked") &&
                    method.desc.equals("(Lokhttp3/OkHttpClient;Ljava/lang/String;Ljava/lang/String;Ljava/io/File;Lkotlin/jvm/functions/Function1;)Z") &&
                    GeneratedCode.downloadCloseAfterValidation(instruction);
                default -> false;
            };
        }

        private static boolean savedLineCutoff(MethodNode method, MutationDetails mutation) {
            if ((method.access & Opcodes.ACC_PRIVATE) == 0) return false;
            return switch (method.name) {
                // Exact matches return first. A non-exact match to a two-letter line scores at most 2/3, below 0.7.
                case "likeness" -> method.desc.equals("(Ljava/lang/String;Ljava/lang/String;)D") &&
                    GeneratedCode.shortWordPair(method.instructions.get(mutation.getInstructionIndex()));
                // With only one target letter, both alignment and the unique-text fallback carry the first usable reading for it.
                case "lettersMoved" -> method.desc.equals("(Ljava/lang/String;Ljava/lang/String;)[I") &&
                    GeneratedCode.singleTargetLetter(method.instructions.get(mutation.getInstructionIndex()));
                default -> false;
            };
        }

        /** Compose skips a null disposal. That is equivalent only if the returned object does nothing. */
        private boolean noWindowDisposal(MethodNode method, MutationDetails mutation) {
            return bytes != null && mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/LyricsScreenKt") &&
                (method.name.equals("KeepScreenOn$lambda$0$0") || method.name.equals("HiddenSystemBars$lambda$0$0")) &&
                mutation.getDescription().startsWith("replaced return value with null for ") &&
                GeneratedCode.emptyDisposal(method.instructions.get(mutation.getInstructionIndex()), bytes);
        }

        /** Whether a song is followed, or the words are empty, is only a key that starts the lyrics screen's effects again. */
        private static boolean lyricsEffectKey(MethodNode method, MutationDetails mutation) {
            return mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/LyricsScreenKt") &&
                method.name.equals("LyricsScreen") && mutation.getDescription().equals("negated conditional") &&
                GeneratedCode.effectKeyOnly(method.instructions.get(mutation.getInstructionIndex()));
        }

        /** A menu switch's one worked-out default is the app's fixed body type, so working it out again or keeping it gives the same. */
        private static boolean menuSwitchDefaults(MethodNode method, MutationDetails mutation) {
            return mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/LyricsScreenKt") &&
                method.name.equals("MenuSwitch") && mutation.getDescription().equals("negated conditional") &&
                GeneratedCode.defaultsInvalidTest(method.instructions.get(mutation.getInstructionIndex()));
        }

        /** Page IDs are only compared for equality. Counting backward gives exactly the same equal pairs, even across wraparound. */
        private static boolean linePlayerPageDirection(MethodNode method, MutationDetails mutation) {
            String owner = "com/astrovm/crosstune/YouTubeLinePlayer";
            return mutation.getClassName().asInternalName().equals(owner) && method.name.equals("show") &&
                mutation.getDescription().equals("Replaced long addition with subtraction") &&
                GeneratedCode.incrementsLongField(method.instructions.get(mutation.getInstructionIndex()), owner, "page");
        }

        /** These guards catch a different broken mutation, not a state a real reading can reach. */
        private static boolean readingProgressGuard(MethodNode method, MutationDetails mutation) {
            if (!mutation.getDescription().equals("changed conditional boundary")) return false;
            String owner = mutation.getClassName().asInternalName();
            if (owner.equals("com/astrovm/crosstune/Furigana") && method.name.equals("byRule")) {
                // Every spelling rule consumes one letter or a nonempty contraction; no rule consumes zero.
                return GeneratedCode.progressGuard(method.instructions.get(mutation.getInstructionIndex()), Opcodes.IFLE,
                    "A kana change must consume at least one letter");
            }
            if (owner.equals("com/astrovm/crosstune/Furigana$Aligner") && method.name.equals("parts")) {
                // A written part consumes its run. A kanji part ends after that run or a later one.
                return GeneratedCode.progressGuard(method.instructions.get(mutation.getInstructionIndex()), Opcodes.IF_ICMPLE,
                    "A reading part must advance to another run");
            }
            return false;
        }

        /** Private or JVM-synthetic inline bodies are used by Kotlin at the call site, not called by Java. */
        private static boolean inlineTemplate(MethodNode method) {
            return (method.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC)) != 0 &&
                method.localVariables != null && method.localVariables.stream().anyMatch(local -> local.name.equals("$i$f$" + method.name));
        }

        /** Every caller of these two private lookups treats an absent reply as an empty list, including Hong Kong's search. */
        private static boolean emptyCatalogueReply(MutationDetails mutation, MethodNode method) {
            if (!mutation.getClassName().asInternalName().equals("com/astrovm/crosstune/SongSearcher") ||
                !mutation.getDescription().startsWith("replaced return value with null for ")) return false;
            String parameters = switch (method.name) {
                case "deezer" -> "Ljava/lang/String;";
                case "itunes" -> "Ljava/lang/String;Ljava/lang/String;";
                default -> null;
            };
            if (parameters == null || (method.access & Opcodes.ACC_PRIVATE) == 0 ||
                !method.desc.equals("(" + parameters + "Lkotlin/coroutines/Continuation;)Ljava/lang/Object;")) return false;
            AbstractInsnNode returned = method.instructions.get(mutation.getInstructionIndex());
            // A nonempty result or a coroutine suspension is still observable and stays in scope.
            return returned.getOpcode() == Opcodes.ARETURN && kotlinEmptyList(returned.getPrevious());
        }

        /** The caller gets the same value when the source already returns null or a read-only empty collection. */
        private static boolean alreadyEmpty(MutationDetails mutation, MethodNode method) {
            String description = mutation.getDescription();
            boolean list = description.startsWith("replaced return value with Collections.emptyList for ");
            boolean map = description.startsWith("replaced return value with Collections.emptyMap for ");
            boolean nil = description.startsWith("replaced return value with null for ");
            if (!list && !map && !nil) return false;
            AbstractInsnNode returned = method.instructions.get(mutation.getInstructionIndex());
            if (returned.getOpcode() != Opcodes.ARETURN) return false;
            AbstractInsnNode value = returned.getPrevious();
            if (nil) return value != null && value.getOpcode() == Opcodes.ACONST_NULL;
            if (!(value instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKESTATIC) return false;
            return list
                ? kotlinEmptyList(call)
                : call.owner.equals("kotlin/collections/MapsKt") && call.name.equals("emptyMap") && call.desc.equals("()Ljava/util/Map;");
        }

        private static boolean kotlinEmptyList(AbstractInsnNode value) {
            return value instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC &&
                call.owner.equals("kotlin/collections/CollectionsKt") && call.name.equals("emptyList") && call.desc.equals("()Ljava/util/List;");
        }
    }
}
