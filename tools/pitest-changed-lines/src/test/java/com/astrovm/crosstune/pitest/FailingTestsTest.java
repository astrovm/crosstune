package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.Test;
import org.pitest.coverage.CoverageResult;
import org.pitest.coverage.TestStatListener;
import org.pitest.coverage.TestStatListenerFactory;
import org.pitest.mutationtest.config.PluginServices;
import org.pitest.testapi.Description;
import org.pitest.util.ResultOutputStrategy;

/** The tests that failed before any change, named beside the report, as PIT finds the listener on its tool classpath. */
public class FailingTestsTest {

    private static final String TEST = "com.astrovm.crosstune.SomeTest";

    private final Map<String, StringWriter> written = new HashMap<>();

    private TestStatListener listener() {
        return listener(file -> written.computeIfAbsent(file, f -> new StringWriter()));
    }

    private static TestStatListener listener(ResultOutputStrategy output) {
        TestStatListenerFactory factory = PluginServices.makeForLoader(FailingTestsTest.class.getClassLoader()).findTestStatListeners().stream()
            .filter(FailingTests.class::isInstance)
            .findFirst()
            .orElseThrow();
        assertTrue(factory.provides().isOnByDefault());
        // PIT lists each feature it runs by what it says it does: this one names the file it writes.
        assertTrue(factory.description().contains(FailingTests.FILE));
        return factory.createTestListener(output);
    }

    private static CoverageResult result(String name, String testClass, boolean green) {
        return new CoverageResult(new Description(name, testClass), 10, green, List.of());
    }

    @Test
    public void eachTestThatFailedIsNamedAsGradleTakesItAndNoneThatPassed() {
        TestStatListener listener = listener();
        listener.accept(result("passes(" + TEST + ")", TEST, true));
        listener.accept(result("fails(" + TEST + ")", TEST, false));
        listener.accept(result("fits[de 200 dp](" + TEST + ")", TEST, false));
        listener.end();
        assertEquals(TEST + ".fails\n" + TEST + ".fits[de 200 dp]\n", written.get(FailingTests.FILE).toString());
        assertEquals(List.of("2 tests failed before any change: " + TEST + ".fails, " + TEST + ".fits[de 200 dp]"), listener.messages());
    }

    @Test
    public void withEveryTestPassingTheFileIsWrittenEmptyAndNothingIsSaid() {
        TestStatListener listener = listener();
        listener.accept(result("passes(" + TEST + ")", TEST, true));
        listener.end();
        assertEquals("", written.get(FailingTests.FILE).toString());
        assertEquals(List.of(), listener.messages());
    }

    @Test
    public void aFileThatCantBeWrittenStopsTheRun() {
        // Left unsaid, the tests left out would read as none: the part's script then stops, as it finds no file.
        TestStatListener listener = listener(file -> new Writer() {
            @Override
            public void write(char[] text, int from, int length) throws IOException {
                throw new IOException("disk full");
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        listener.accept(result("fails(" + TEST + ")", TEST, false));
        assertEquals("disk full", assertThrows(UncheckedIOException.class, listener::end).getCause().getMessage());
    }

    @Test
    public void aNameNotEndingInItsOwnClassIsKeptWhole() {
        String other = "com.astrovm.crosstune.OtherTest";
        assertEquals(List.of(other + ".other(" + TEST + ")", TEST + ".alone", "plain", TEST),
            List.of(new Description("other(" + TEST + ")", other), new Description("alone", TEST), new Description("plain"), new Description(TEST, TEST))
                .stream()
                .map(FailingTests.Listener::name)
                .collect(Collectors.toList()));
    }
}
