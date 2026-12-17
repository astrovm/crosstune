package com.astrovm.crosstune.pitest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import org.pitest.coverage.CoverageResult;
import org.pitest.coverage.TestStatListener;
import org.pitest.coverage.TestStatListenerFactory;
import org.pitest.plugin.Feature;
import org.pitest.testapi.Description;
import org.pitest.util.ResultOutputStrategy;

/**
 * Names each test that failed before PIT changed anything, in failing-tests.txt beside the report, one a line. With
 * skipFailingTests, PIT leaves such a test out and goes on, and says nothing of it: the weekly run reads this file to say
 * which tests it left out, as what only they catch then reads as lived. The test's log, verbose, says why it failed.
 */
public final class FailingTests implements TestStatListenerFactory {

    static final String FILE = "failing-tests.txt";

    @Override
    public TestStatListener createTestListener(ResultOutputStrategy output) {
        return new Listener(output);
    }

    @Override
    public String description() {
        return "Names the tests that failed before any change, in " + FILE;
    }

    @Override
    public Feature provides() {
        return Feature.named("FAILING_TESTS").withOnByDefault(true).withDescription(description());
    }

    static final class Listener implements TestStatListener {
        private final ResultOutputStrategy output;
        private final List<String> failed = new ArrayList<>();

        Listener(ResultOutputStrategy output) {
            this.output = output;
        }

        @Override
        public void accept(CoverageResult result) {
            if (!result.isGreenTest()) {
                failed.add(name(result.getTestUnitDescription()));
            }
        }

        /**
         * As Gradle's --tests takes it, "com.astrovm.crosstune.SomeTest.itWorks", from JUnit's "itWorks(com.astrovm.crosstune.SomeTest)"
         * in the class's own.
         */
        static String name(Description test) {
            String suffix = "(" + test.getFirstTestClass() + ")";
            String method = test.getName().endsWith(suffix) ? test.getName().substring(0, test.getName().length() - suffix.length()) : test.getName();
            return test.getFirstTestClass() == null || method.equals(test.getFirstTestClass()) ? method : test.getFirstTestClass() + "." + method;
        }

        @Override
        public List<String> messages() {
            return failed.isEmpty() ? List.of() : List.of(failed.size() + " tests failed before any change: " + String.join(", ", failed));
        }

        /** The file is written each run, empty when every test passed, so one left from an earlier run is never read. */
        @Override
        public void end() {
            try (Writer writer = output.createWriterForFile(FILE)) {
                for (String test : failed) {
                    writer.write(test + "\n");
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
