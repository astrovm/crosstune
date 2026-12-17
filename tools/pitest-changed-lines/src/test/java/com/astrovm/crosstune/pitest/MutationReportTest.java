package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.Test;
import org.pitest.classinfo.ClassName;
import org.pitest.coverage.CoverageResult;
import org.pitest.coverage.TestStatListener;
import org.pitest.mutationtest.EngineArguments;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.gregor.config.GregorEngineFactory;
import org.pitest.testapi.Description;

public class MutationReportTest {
    @Test
    public void onlyTheUpperBoundOfTheKanaRangeIsLeftOutOfTheReport() throws IOException {
        // Swapping the two comparisons would still leave one boundary in the census on this line.
        var place = AppMutationExclusions.PLACES.stream()
            .filter(it -> it.owner().equals("Readings") && it.method().equals("longMarkLookup"))
            .findFirst().orElseThrow();
        var owner = ClassName.fromString("com.astrovm.crosstune.Readings");
        byte[] bytes = Files.readAllBytes(Path.of(System.getProperty("appClasses"), owner.asInternalName() + ".class"));
        var pit = new GregorEngineFactory().createEngine(EngineArguments.arguments())
            .createMutator(name -> ClassName.fromString(name).equals(owner) ? Optional.of(bytes) : Optional.empty());
        var bounds = pit.findMutations(owner).stream()
            .filter(place::holds)
            .filter(change -> change.getDescription().equals("changed conditional boundary"))
            .sorted(Comparator.comparingInt(MutationDetails::getFirstIndex))
            .map(AppMutationExclusions::ignore)
            .toList();
        assertEquals(List.of(false, true), bounds);
    }

    private static TestStatListener withFailedTest(Writer writer) {
        var listener = new FailingTests().createTestListener(file -> {
            assertEquals("failing-tests.txt", file);
            return writer;
        });
        listener.accept(new CoverageResult(new Description("lyrics(song.PlayerTest)", "song.PlayerTest"), 1, false, List.of()));
        return listener;
    }

    @Test
    public void theFileOfFailedTestsIsCompleteAndClosedWhenTheListenerEnds() {
        var file = new StringWriter();
        var writer = new BufferedWriter(file);
        withFailedTest(writer).end();
        assertEquals("song.PlayerTest.lyrics\n", file.toString());
        assertThrows(IOException.class, () -> writer.write("more"));
    }

    @Test
    public void anInterruptedWriteStillClosesTheFileAndKeepsBothFailures() {
        var interrupted = new InterruptedIOException("write interrupted");
        var closeFailed = new IOException("close failed");
        var listener = withFailedTest(new Writer() {
            @Override
            public void write(char[] text, int from, int length) throws IOException {
                throw interrupted;
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() throws IOException {
                throw closeFailed;
            }
        });
        var failure = assertThrows(UncheckedIOException.class, listener::end);
        assertSame(interrupted, failure.getCause());
        assertArrayEquals(new Throwable[] {closeFailed}, interrupted.getSuppressed());
    }

    @Test
    public void reportsToTheSameLogDistinguishAWeeklyPartFromAnOrdinaryRun() {
        List<String> lines = new ArrayList<>();
        Consumer<String> log = lines::add;
        var weekly = new UncoveredChanges.Report(true, log);
        var ordinary = new UncoveredChanges.Report(false, log);
        assertSame(log, weekly.write());
        assertEquals(weekly, new UncoveredChanges.Report(true, log));
        assertNotEquals(weekly, ordinary);
        assertNotEquals(weekly.hashCode(), ordinary.hashCode());
        assertNotEquals(weekly.toString(), ordinary.toString());
    }
}
