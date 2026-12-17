package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.pitest.classinfo.ClassName;
import org.pitest.classpath.CodeSource;
import org.pitest.coverage.CoverageDatabase;
import org.pitest.coverage.TestInfo;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;
import org.pitest.mutationtest.build.TestPrioritiser;
import org.pitest.mutationtest.build.TestPrioritiserFactory;

/** The tests that reach a mutant, with those that have a time limit of their own run first, as PIT finds the plugin. */
public class TimedTestsFirstTest {

    /** One test with a limit, one without. */
    public static class TimedMethod {
        @Test(timeout = 1_000)
        public void limited() {
        }

        @Test
        public void open() {
        }
    }

    /** A limit on every test, by a rule held in a field, as Java writes it. */
    public static class RuleField {
        @Rule
        public Timeout limit = Timeout.seconds(1);

        @Test
        public void any() {
        }
    }

    /** A limit on every test, by a rule its getter gives, as Kotlin's @get:Rule writes it. */
    public static class RuleGetter {
        @Rule
        public Timeout getLimit() {
            return Timeout.seconds(1);
        }

        @Test
        public void any() {
        }
    }

    /**
     * A rule of another kind, held in a field and given by a getter, a limit that is no rule, and tests that say their
     * timeout is none, or say only what they expect.
     */
    public static class NoLimit {
        @Rule
        public org.junit.rules.TestName name = new org.junit.rules.TestName();

        @Deprecated
        public Timeout unused = Timeout.seconds(1);

        @Rule
        public org.junit.rules.TestName getOther() {
            return name;
        }

        @Test(timeout = 0)
        public void any() {
        }

        @Test(expected = IllegalStateException.class)
        public void throwing() {
            throw new IllegalStateException();
        }
    }

    /** A class whose test gives its limit as an int, which no compiler writes for JUnit's long. */
    private static byte[] intLimit() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "com/example/IntLimit", null, "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, "any", "()V", null, null);
        AnnotationVisitor test = method.visitAnnotation("Lorg/junit/Test;", true);
        test.visit("timeout", 1_000);
        test.visitEnd();
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * A class run by [runner] with a test whose @Test gives a limit, as Kotlin writes it with its metadata, and a
     * Timeout rule too if [rule].
     */
    private static byte[] runBy(String runner, boolean rule) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "com/example/RunBy", null, "java/lang/Object", null);
        AnnotationVisitor metadata = writer.visitAnnotation("Lkotlin/Metadata;", true);
        metadata.visit("k", 1);
        metadata.visitEnd();
        AnnotationVisitor runWith = writer.visitAnnotation("Lorg/junit/runner/RunWith;", true);
        runWith.visit("value", Type.getObjectType(runner));
        runWith.visitEnd();
        if (rule) {
            MethodVisitor getter = writer.visitMethod(Opcodes.ACC_PUBLIC, "getTimeout", "()Lorg/junit/rules/Timeout;", null, null);
            getter.visitAnnotation("Lorg/junit/Rule;", true).visitEnd();
            getter.visitEnd();
        }
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, "any", "()V", null, null);
        AnnotationVisitor test = method.visitAnnotation("Lorg/junit/Test;", true);
        test.visit("timeout", 1_000L);
        test.visitEnd();
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static Optional<byte[]> bytes(String className) {
        String file = "/" + className.replace('.', '/') + ".class";
        try (InputStream in = TimedTestsFirstTest.class.getResourceAsStream(file)) {
            return in == null ? Optional.empty() : Optional.of(in.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static TestInfo test(Class<?> owner, String method, int ms) {
        return new TestInfo(owner.getName(), owner.getName() + "." + method + "(" + owner.getName() + ")", ms, Optional.empty(), 1);
    }

    /** The tests in the order run, each as its class's own name and its method. */
    private static List<String> order(List<TestInfo> fastestFirst) {
        TestPrioritiser fastest = mutation -> fastestFirst;
        TestPrioritiser timedFirst = TimedTestsFirst.order(fastest, new TimedTestsFirst.Limits(TimedTestsFirstTest::bytes));
        return names(timedFirst.assignTests(null));
    }

    private static List<String> names(List<TestInfo> tests) {
        return tests.stream().map(test -> {
            String owner = TestInfo.toDefiningClassName().apply(test).asJavaName();
            return owner.substring(Math.max(owner.lastIndexOf('$'), owner.lastIndexOf('.')) + 1) + "." + TimedTestsFirst.Limits.method(test.getName());
        }).collect(Collectors.toList());
    }

    /** [answer] as each method of [type] that answers [named], and null for the rest, which PIT doesn't ask here. */
    private static <T> T only(Class<T> type, String named, Function<Object[], Object> answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
            (proxy, method, args) -> method.getName().equals(named) ? answer.apply(args) : null));
    }

    @Test
    public void pitsOwnOrderIsTheFastestTestsFirstWithinEachGroup() {
        List<TestInfo> reach = List.of(test(NoLimit.class, "any", 30), test(TimedMethod.class, "limited", 20), test(TimedMethod.class, "open", 10));
        CoverageDatabase coverage = only(CoverageDatabase.class, "getTestsForBlockLocation", args -> reach);
        CodeSource code = only(CodeSource.class, "fetchClassBytes", args -> bytes(((ClassName) args[0]).asJavaName()));
        Location where = Location.location(ClassName.fromString("com.example.Code"), "run", "()V");
        MutationDetails mutation = new MutationDetails(new MutationIdentifier(where, 1, "NEGATE_CONDITIONALS"), "Code.java", "negated conditional", 1, 0);
        TestPrioritiser timedFirst = new TimedTestsFirst().makeTestPrioritiser(new Properties(), code, coverage);
        assertEquals(List.of("TimedMethod.limited", "TimedMethod.open", "NoLimit.any"), names(timedFirst.assignTests(mutation)));
    }

    @Test
    public void testsWithALimitRunFirstAndEachGroupKeepsPitsOrder() {
        List<TestInfo> tests = List.of(
            test(NoLimit.class, "any", 1), test(TimedMethod.class, "open", 2), test(RuleGetter.class, "any", 3),
            test(TimedMethod.class, "limited", 4), test(RuleField.class, "any", 5), test(TimedTestsFirstTest.class, "gone", 6)
        );
        assertEquals(
            List.of("RuleGetter.any", "TimedMethod.limited", "RuleField.any", "NoLimit.any", "TimedMethod.open", "TimedTestsFirstTest.gone"),
            order(tests)
        );
    }

    @Test
    public void onlyATimeoutRuleOrAPositiveLongTimeoutIsALimit() {
        TimedTestsFirst.Limits limits = new TimedTestsFirst.Limits(TimedTestsFirstTest::bytes);
        assertEquals(2, limits.group(test(NoLimit.class, "any", 1)));
        assertEquals(2, limits.group(test(NoLimit.class, "throwing", 1)));
        TimedTestsFirst.Limits odd = new TimedTestsFirst.Limits(name -> Optional.of(intLimit()));
        assertEquals(2, odd.group(new TestInfo("com.example.IntLimit", "com.example.IntLimit.any(com.example.IntLimit)", 1, Optional.empty(), 1)));
    }

    @Test
    public void underRobolectricATestsOwnLimitOnlyEndsAWaitSoItRunsAfterLimitsThatStopALoop() {
        TestInfo any = new TestInfo("com.example.RunBy", "com.example.RunBy.any(com.example.RunBy)", 1, Optional.empty(), 1);
        TestInfo other = new TestInfo("com.example.RunBy", "com.example.RunBy.other(com.example.RunBy)", 1, Optional.empty(), 1);
        TimedTestsFirst.Limits robolectric = new TimedTestsFirst.Limits(name -> Optional.of(runBy("org/robolectric/RobolectricTestRunner", false)));
        assertEquals(1, robolectric.group(any));
        assertEquals(2, robolectric.group(other));
        assertEquals(1, new TimedTestsFirst.Limits(name -> Optional.of(runBy("org/robolectric/ParameterizedRobolectricTestRunner", false))).group(any));
        // A rule's limit runs the test on a thread of its own, and stops waiting for it under Robolectric too.
        assertEquals(0, new TimedTestsFirst.Limits(name -> Optional.of(runBy("org/robolectric/RobolectricTestRunner", true))).group(other));
        assertEquals(0, new TimedTestsFirst.Limits(name -> Optional.of(runBy("org/junit/runners/JUnit4", false))).group(any));
        TestPrioritiser fastest = mutation -> List.of(test(NoLimit.class, "any", 1), any, test(TimedMethod.class, "limited", 3));
        Function<String, Optional<byte[]>> classes = name -> name.equals("com.example.RunBy")
            ? Optional.of(runBy("org/robolectric/RobolectricTestRunner", false)) : bytes(name);
        assertEquals(List.of("TimedMethod.limited", "RunBy.any", "NoLimit.any"),
            names(TimedTestsFirst.order(fastest, new TimedTestsFirst.Limits(classes)).assignTests(null)));
    }

    @Test
    public void aClassThatCantBeReadHasNoLimit() {
        TimedTestsFirst.Limits limits = new TimedTestsFirst.Limits(name -> Optional.empty());
        assertEquals(2, limits.group(test(TimedMethod.class, "limited", 1)));
        assertEquals(0, new TimedTestsFirst.Limits(TimedTestsFirstTest::bytes).group(test(TimedMethod.class, "limited", 1)));
    }

    @Test
    public void theMethodIsReadFromEachWayATestIsNamed() {
        assertEquals("itWorks", TimedTestsFirst.Limits.method("com.example.SomeTest.itWorks(com.example.SomeTest)"));
        assertEquals("itWorks", TimedTestsFirst.Limits.method("com.example.SomeTest.itWorks[2](com.example.SomeTest)"));
        assertEquals("itWorks", TimedTestsFirst.Limits.method("itWorks"));
        assertEquals("itWorks", TimedTestsFirst.Limits.method("itWorks[0]"));
        assertEquals("itWorks", TimedTestsFirst.Limits.method("com.example.SomeTest.itWorks[at 1.5x](com.example.SomeTest)"));
    }

    @Test
    public void pitFindsItOnItsToolClasspath() {
        // PIT looks for its test prioritiser as a service, and takes the one it finds.
        assertTrue(ServiceLoader.load(TestPrioritiserFactory.class, getClass().getClassLoader()).stream()
            .anyMatch(found -> found.type() == TimedTestsFirst.class));
        assertFalse(new TimedTestsFirst().description().isEmpty());
    }
}
