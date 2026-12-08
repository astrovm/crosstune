package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.BlockJUnit4ClassRunner;
import org.junit.runners.Suite;
import org.junit.runners.model.FrameworkMethod;
import org.junit.runners.model.InitializationError;
import org.pitest.junit.JUnitCompatibleConfiguration;
import org.pitest.mutationtest.config.ClientPluginServices;
import org.pitest.mutationtest.config.MinionSettings;
import org.pitest.mutationtest.config.TestPluginArguments;
import org.pitest.testapi.Description;
import org.pitest.testapi.ResultCollector;
import org.pitest.testapi.TestGroupConfig;
import org.pitest.testapi.TestPluginFactory;
import org.pitest.testapi.TestUnit;
import org.pitest.testapi.TestUnitFinder;

/**
 * Each case of a test class whose runner keeps its tests a level down, as ParameterizedRobolectricTestRunner does,
 * found and run one at a time by PIT the way a minion finds them, through the plugins on its classpath (Issue #1560).
 */
public class NestedTestsPluginTest {

    private static final String SAMPLE = Sample.class.getName();

    @Test
    public void pitsOwnJUnitFinderFindsNoneOfTheCases() {
        assertEquals(List.of(), names(junit().testUnitFinder(), Sample.class));
    }

    @Test
    public void asAMinionFindsThemEachTestOfEachCaseIsOneToRun() {
        assertEquals(
            List.of("first[a](" + SAMPLE + ")", "first[b](" + SAMPLE + ")", "second[a](" + SAMPLE + ")", "second[b](" + SAMPLE + ")"),
            names(minion(), Sample.class).stream().sorted().collect(Collectors.toList()));
    }

    @Test
    public void eachRunsItsOwnCaseAndTestAlone() {
        TestUnit secondOfB = minion().findTestUnits(Sample.class, null).stream()
            .filter(unit -> unit.getDescription().getName().startsWith("second[b]"))
            .findFirst()
            .orElseThrow();
        Collector results = new Collector();
        Sample.RAN.clear();
        secondOfB.execute(results);
        assertEquals(List.of("second b"), Sample.RAN);
        assertEquals(List.of("second[b](" + SAMPLE + ")"), results.passed);
    }

    @Test
    public void aClassWithItsTestsRightUnderItsRunnerIsSplitAsBefore() {
        assertEquals(List.of("only(" + Plain.class.getName() + ")"), names(minion(), Plain.class));
    }

    @Test
    public void itIsAskedOnlyAfterPitsOwnJUnitFinder() {
        assertTrue(new NestedTestsPlugin.NestedTests().priority() > junit().priority());
    }

    @Test
    public void aClassWithNoTestsHasNone() {
        assertEquals(List.of(), names(new NestedTestsPlugin.NestedTests(), NoTests.class));
    }

    /** PIT runs the classes a suite names as themselves, through the suite finder of its JUnit 4 configuration. */
    @Test
    public void aSuiteOfOtherClassesLeavesTheirTestsToThem() {
        assertEquals(List.of(), names(new NestedTestsPlugin.NestedTests(), OfOthers.class));
        assertEquals(List.of(Plain.class), minionSettings().getTestFrameworkPlugin(TestPluginArguments.defaults(), null).testSuiteFinder().apply(OfOthers.class));
        assertEquals(List.of(), new NestedTestsPlugin.NestedTests().testSuiteFinder().apply(OfOthers.class));
    }

    @Test
    public void itIsOnPitsListOfTestPlugins() {
        List<TestPluginFactory> nested = StreamSupport.stream(new ClientPluginServices(getClass().getClassLoader()).findTestFrameworkPlugins().spliterator(), false)
            .filter(NestedTestsPlugin.class::isInstance)
            .collect(Collectors.toList());
        assertEquals(List.of("nested-junit4"), nested.stream().map(TestPluginFactory::name).collect(Collectors.toList()));
        assertTrue(nested.get(0).description().contains("parameterized Robolectric"));
    }

    @Test
    public void groupsRunnersOrTestMethodsToPickAreRefused() {
        NestedTestsPlugin plugin = new NestedTestsPlugin();
        assertThrows(IllegalArgumentException.class, () -> plugin.createTestFrameworkConfiguration(new TestGroupConfig().withIncludedGroups("Slow"), null, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> plugin.createTestFrameworkConfiguration(new TestGroupConfig().withExcludedGroups("Slow"), null, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> plugin.createTestFrameworkConfiguration(new TestGroupConfig(), null, List.of(Suite.class.getName()), List.of()));
        assertThrows(IllegalArgumentException.class, () -> plugin.createTestFrameworkConfiguration(new TestGroupConfig(), null, List.of(), List.of("first")));
    }

    private static JUnitCompatibleConfiguration junit() {
        return new JUnitCompatibleConfiguration(new TestGroupConfig(), List.of(), List.of());
    }

    private static MinionSettings minionSettings() {
        return new MinionSettings(new ClientPluginServices(NestedTestsPluginTest.class.getClassLoader()));
    }

    /** What a minion finds tests with: every test plugin on its classpath, by their priority. */
    private static TestUnitFinder minion() {
        return minionSettings().getTestFrameworkPlugin(TestPluginArguments.defaults(), null).testUnitFinder();
    }

    private static List<String> names(TestUnitFinder finder, Class<?> clazz) {
        return finder.findTestUnits(clazz, null).stream().map(unit -> unit.getDescription().getName()).collect(Collectors.toList());
    }

    /** Like ParameterizedRobolectricTestRunner: a runner for each case, each running the class's tests, named "test[case]". */
    public static final class EachCase extends Suite {
        public EachCase(Class<?> klass) throws InitializationError {
            super(klass, List.of(new Case(klass, "a"), new Case(klass, "b")));
        }
    }

    private static final class Case extends BlockJUnit4ClassRunner {
        private final String word;

        Case(Class<?> klass, String word) throws InitializationError {
            super(klass);
            this.word = word;
        }

        @Override
        protected void validateConstructor(List<Throwable> errors) {
            validateOnlyOneConstructor(errors);
        }

        @Override
        protected Object createTest() throws Exception {
            return getTestClass().getOnlyConstructor().newInstance(word);
        }

        @Override
        protected String getName() {
            return "[" + word + "]";
        }

        @Override
        protected String testName(FrameworkMethod method) {
            return method.getName() + getName();
        }
    }

    @RunWith(EachCase.class)
    public static class Sample {
        static final List<String> RAN = Collections.synchronizedList(new ArrayList<>());
        private final String word;

        public Sample(String word) {
            this.word = word;
        }

        @Test
        public void first() {
            RAN.add("first " + word);
        }

        @Test
        public void second() {
            RAN.add("second " + word);
        }
    }

    public static class Plain {
        @Test
        public void only() {
            // Found, never run.
        }
    }

    public static class NoTests {
        public void helper() {
            // Not a test.
        }
    }

    @RunWith(Suite.class)
    @Suite.SuiteClasses(Plain.class)
    public static class OfOthers {
    }

    private static final class Collector implements ResultCollector {
        final List<String> passed = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void notifyEnd(Description description, Throwable t) {
            throw new AssertionError(description.getName(), t);
        }

        @Override
        public void notifyEnd(Description description) {
            passed.add(description.getName());
        }

        @Override
        public void notifyStart(Description description) {
            // Only the end says how it went.
        }

        @Override
        public void notifySkipped(Description description) {
            throw new AssertionError("skipped " + description.getName());
        }

        @Override
        public boolean shouldExit() {
            return false;
        }
    }
}
