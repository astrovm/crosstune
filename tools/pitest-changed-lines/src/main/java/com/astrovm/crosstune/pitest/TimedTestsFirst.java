package com.astrovm.crosstune.pitest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.function.Function;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.pitest.classinfo.ClassName;
import org.pitest.classpath.CodeSource;
import org.pitest.coverage.CoverageDatabase;
import org.pitest.coverage.TestInfo;
import org.pitest.mutationtest.build.DefaultTestPrioritiserFactory;
import org.pitest.mutationtest.build.TestPrioritiser;
import org.pitest.mutationtest.build.TestPrioritiserFactory;

/**
 * Runs a test that fails on its own time limit before the other tests that reach a mutant, which keep PIT's order, the
 * fastest first. A change that loops for good then fails that test in seconds, and PIT counts it caught; run first by any
 * other test, it waits out PIT's far longer limit, and PIT counts it timed out, which the weekly run reports as lived.
 * A test's limit fails a test that loops when its class has a {@code Timeout} rule, or its JUnit 4 {@code @Test} gives a
 * timeout and Robolectric doesn't run it. Robolectric's runner only interrupts a test past that timeout, which ends a wait
 * but not a loop, so those tests run next, and the tests with no limit last. A failed test's loop still runs on, in the
 * background of the same minion, as Java can't stop a thread: so a loop a change can make is best written to end or fail
 * on its own.
 */
public final class TimedTestsFirst implements TestPrioritiserFactory {

    @Override
    public TestPrioritiser makeTestPrioritiser(Properties props, CodeSource code, CoverageDatabase coverage) {
        TestPrioritiser fastest = new DefaultTestPrioritiserFactory().makeTestPrioritiser(props, code, coverage);
        return order(fastest, new Limits(name -> code.fetchClassBytes(ClassName.fromString(name))));
    }

    static TestPrioritiser order(TestPrioritiser fastest, Limits limits) {
        return mutation -> {
            List<TestInfo> tests = new ArrayList<>(fastest.assignTests(mutation));
            // A stable sort: each group keeps PIT's own order.
            tests.sort(Comparator.comparingInt(limits::group));
            return tests;
        };
    }

    @Override
    public String description() {
        return "Runs the tests with a time limit of their own first, so a change that loops fails one";
    }

    /** Which tests have a time limit, read from their classes once each. */
    static final class Limits {
        private final Function<String, Optional<byte[]>> classes;
        private final Map<String, Timed> read = new HashMap<>();

        Limits(Function<String, Optional<byte[]>> classes) {
            this.classes = classes;
        }

        /** 0 when the test's limit fails a test that loops, 1 when it only ends a wait, and 2 when it has none. */
        synchronized int group(TestInfo test) {
            String owner = TestInfo.toDefiningClassName().apply(test).asJavaName();
            Timed timed = read.computeIfAbsent(owner, name -> classes.apply(name).map(Timed::of).orElse(Timed.NONE));
            if (timed.wholeClass) return 0;
            if (!timed.methods.contains(method(test.getName()))) return 2;
            return timed.robolectric ? 1 : 0;
        }

        /** The method of JUnit 4's "com.example.SomeTest.itWorks(com.example.SomeTest)", or of one case of it, "itWorks[2]". */
        static String method(String name) {
            // Up to the case's bracket or the class's parenthesis, as a case's own name may hold a dot.
            String path = name.split("[\\[(]", 2)[0];
            return path.substring(path.lastIndexOf('.') + 1);
        }
    }

    /** A test class's limits: on the whole class, by a Timeout rule, or on the methods whose @Test gives one, and its runner. */
    static final class Timed {
        static final Timed NONE = new Timed();
        private static final String TEST = "Lorg/junit/Test;";
        private static final String RULE = "Lorg/junit/Rule;";
        private static final String TIMEOUT = "Lorg/junit/rules/Timeout;";
        private static final String RUN_WITH = "Lorg/junit/runner/RunWith;";

        boolean wholeClass;
        boolean robolectric;
        final Set<String> methods = new HashSet<>();

        static Timed of(byte[] bytes) {
            Timed timed = new Timed();
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                    if (!annotation.equals(RUN_WITH)) return null;
                    return new AnnotationVisitor(Opcodes.ASM9) {
                        @Override
                        public void visit(String element, Object runner) {
                            // Its one element, the runner's class, which ASM gives as a Type.
                            timed.robolectric = ((Type) runner).getInternalName().startsWith("org/robolectric/");
                        }
                    };
                }

                @Override
                public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                    return new FieldVisitor(Opcodes.ASM9) {
                        @Override
                        public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                            if (annotation.equals(RULE) && descriptor.equals(TIMEOUT)) timed.wholeClass = true;
                            return null;
                        }
                    };
                }

                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                    // Kotlin's @get:Rule marks the property's getter.
                    boolean returnsTimeout = Type.getReturnType(descriptor).getDescriptor().equals(TIMEOUT);
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                            if (annotation.equals(RULE) && returnsTimeout) timed.wholeClass = true;
                            if (!annotation.equals(TEST)) return null;
                            return new AnnotationVisitor(Opcodes.ASM9) {
                                @Override
                                public void visit(String element, Object value) {
                                    if (element.equals("timeout") && value instanceof Long limit && limit > 0) timed.methods.add(name);
                                }
                            };
                        }
                    };
                }
            }, ClassReader.SKIP_CODE);
            return timed;
        }
    }
}
