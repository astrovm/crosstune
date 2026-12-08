package com.astrovm.crosstune.pitest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.junit.internal.runners.ErrorReportingRunner;
import org.junit.runner.Description;
import org.junit.runner.Runner;
import org.junit.runner.manipulation.Filter;
import org.pitest.classinfo.ClassByteArraySource;
import org.pitest.help.PitHelpError;
import org.pitest.junit.adapter.AdaptedJUnitTestUnit;
import org.pitest.testapi.Configuration;
import org.pitest.testapi.TestGroupConfig;
import org.pitest.testapi.TestPluginFactory;
import org.pitest.testapi.TestSuiteFinder;
import org.pitest.testapi.TestUnit;
import org.pitest.testapi.TestUnitExecutionListener;
import org.pitest.testapi.TestUnitFinder;

/**
 * Finds the tests of a class whose runner keeps them a level down, the way Robolectric's
 * ParameterizedRobolectricTestRunner keeps a runner for each case and the class's tests in each, so
 * PIT runs them one at a time like any other. PIT's JUnit 4 finder splits a class only into the tests
 * right under its runner, so from one like this it found none and ran none, and a mutant only those
 * tests catch lived or had no test at all (Issue #1560). JUnit's own Parameterized PIT already knows.
 *
 * <p>PIT asks this one only for a class its JUnit 4 finder found nothing in.
 */
public final class NestedTestsPlugin implements TestPluginFactory {

    @Override
    public String description() {
        return "JUnit 4 tests kept a level down, like each case of a parameterized Robolectric test";
    }

    @Override
    public String name() {
        return "nested-junit4";
    }

    /**
     * It finds every test of a class it's asked about, so it can't leave out groups, runners or
     * test methods the way PIT's JUnit 4 finder does. The app's PIT sets none; one that does is told.
     */
    @Override
    public Configuration createTestFrameworkConfiguration(TestGroupConfig config, ClassByteArraySource source,
        Collection<String> excludedRunners, Collection<String> includedTestMethods) {
        if (!config.getIncludedGroups().isEmpty() || !config.getExcludedGroups().isEmpty()
            || !excludedRunners.isEmpty() || !includedTestMethods.isEmpty()) {
            throw new IllegalArgumentException(name() + " runs every test of a class, so PIT can't pick groups, runners or test methods with it");
        }
        return new NestedTests();
    }

    static final class NestedTests implements Configuration, TestUnitFinder {

        /** After PIT's JUnit 4 configuration, at DEFAULT_PRIORITY + 1, so it's asked only when that one found nothing. */
        @Override
        public int priority() {
            return DEFAULT_PRIORITY + 2;
        }

        @Override
        public TestUnitFinder testUnitFinder() {
            return this;
        }

        /** PIT's JUnit 4 configuration finds the classes a suite names. */
        @Override
        public TestSuiteFinder testSuiteFinder() {
            return clazz -> List.of();
        }

        /** PIT's JUnit 4 configuration checks JUnit is there, and new enough. */
        @Override
        public Optional<PitHelpError> verifyEnvironment() {
            return Optional.empty();
        }

        @Override
        public List<TestUnit> findTestUnits(Class<?> clazz, TestUnitExecutionListener listener) {
            Runner runner = AdaptedJUnitTestUnit.createRunner(clazz);
            List<TestUnit> units = new ArrayList<>();
            // What isn't a test class at all: a helper, or Kotlin's class for a companion object.
            if (!(runner instanceof ErrorReportingRunner)) {
                addTests(clazz, runner.getDescription(), units);
            }
            return units;
        }

        /** The class's own tests, however deep. Those a suite names of other classes PIT runs as those classes. */
        private static void addTests(Class<?> clazz, Description description, List<TestUnit> units) {
            if (!description.isTest()) {
                description.getChildren().forEach(child -> addTests(clazz, child, units));
            } else if (clazz.getName().equals(description.getClassName())) {
                units.add(new AdaptedJUnitTestUnit(clazz, Optional.of(new OneTest(description.toString()))));
            }
        }
    }

    /**
     * Keeps one test, named as JUnit names it, like "fits[de 200 dp](com.astrovm.crosstune.LyricsNarrowWindowTest)",
     * and the runners on the way down to it. PIT's own filter matches only the tests right under a runner.
     */
    static final class OneTest extends Filter {
        private final String test;

        OneTest(String test) {
            this.test = test;
        }

        @Override
        public boolean shouldRun(Description description) {
            return description.isTest() ? description.toString().equals(test) : description.getChildren().stream().anyMatch(this::shouldRun);
        }

        @Override
        public String describe() {
            return test;
        }
    }
}
