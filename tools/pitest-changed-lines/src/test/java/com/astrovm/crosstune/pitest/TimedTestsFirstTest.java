package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.stream.Collectors;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.Timeout;
import org.pitest.coverage.TestInfo;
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

    /** A rule of another kind, and a test that says its timeout is none. */
    public static class NoLimit {
        @Rule
        public org.junit.rules.TestName name = new org.junit.rules.TestName();

        @Test(timeout = 0)
        public void any() {
        }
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
        return timedFirst.assignTests(null).stream().map(test -> {
            String owner = TestInfo.toDefiningClassName().apply(test).asJavaName();
            return owner.substring(Math.max(owner.lastIndexOf('$'), owner.lastIndexOf('.')) + 1) + "." + TimedTestsFirst.Limits.method(test.getName());
        }).collect(Collectors.toList());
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
    public void aClassThatCantBeReadHasNoLimit() {
        TimedTestsFirst.Limits limits = new TimedTestsFirst.Limits(name -> Optional.empty());
        assertFalse(limits.timed(test(TimedMethod.class, "limited", 1)));
        assertTrue(new TimedTestsFirst.Limits(TimedTestsFirstTest::bytes).timed(test(TimedMethod.class, "limited", 1)));
    }

    @Test
    public void theMethodIsReadFromEachWayATestIsNamed() {
        assertEquals("itWorks", TimedTestsFirst.Limits.method("com.example.SomeTest.itWorks(com.example.SomeTest)"));
        assertEquals("itWorks", TimedTestsFirst.Limits.method("com.example.SomeTest.itWorks[2](com.example.SomeTest)"));
        assertEquals("itWorks", TimedTestsFirst.Limits.method("itWorks"));
    }

    @Test
    public void pitFindsItOnItsToolClasspath() {
        // PIT looks for its test prioritiser as a service, and takes the one it finds.
        assertTrue(ServiceLoader.load(TestPrioritiserFactory.class, getClass().getClassLoader()).stream()
            .anyMatch(found -> found.type() == TimedTestsFirst.class));
        assertFalse(new TimedTestsFirst().description().isEmpty());
    }
}
