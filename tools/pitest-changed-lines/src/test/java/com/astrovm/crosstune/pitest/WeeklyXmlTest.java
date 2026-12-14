package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Properties;
import java.util.ServiceLoader;
import org.junit.Test;
import org.pitest.classinfo.ClassName;
import org.pitest.mutationtest.ClassMutationResults;
import org.pitest.mutationtest.DetectionStatus;
import org.pitest.mutationtest.ListenerArguments;
import org.pitest.mutationtest.MutationResult;
import org.pitest.mutationtest.MutationResultListener;
import org.pitest.mutationtest.MutationResultListenerFactory;
import org.pitest.mutationtest.MutationStatusTestPair;
import org.pitest.mutationtest.config.ReportOptions;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;
import org.pitest.util.ResultOutputStrategy;

public class WeeklyXmlTest {
    private MutationResultListener listener(String format, ResultOutputStrategy output) {
        MutationResultListenerFactory factory = ServiceLoader.load(MutationResultListenerFactory.class).stream()
            .map(ServiceLoader.Provider::get).filter(f -> f.name().equals(format)).findFirst().orElseThrow();
        assertFalse(factory.description().isBlank());
        ListenerArguments args = new ListenerArguments(output, null, null, null, 0, false, new ReportOptions(), List.of());
        return factory.getListener(new Properties(), args);
    }

    private ClassMutationResults uncovered(String owner) {
        Location at = Location.location(ClassName.fromString(owner), "read", "()V");
        MutationIdentifier id = new MutationIdentifier(at, 7, "VOID_METHOD_CALLS");
        MutationDetails details = new MutationDetails(id, "Words.kt", "removed call to updateScope", 8, 2);
        return new ClassMutationResults(List.of(new MutationResult(details, MutationStatusTestPair.notAnalysed(0, DetectionStatus.NO_COVERAGE))));
    }

    @Test
    public void aPartCanReadEachFinishedClassBeforeTheNextEvenWhenThereWasNoTestToRun() {
        StringWriter xml = new StringWriter();
        MutationResultListener weekly = listener("WEEKLYXML", name -> {
            assertEquals("mutations.xml", name);
            return new BufferedWriter(xml);
        });
        StringWriter complete = new StringWriter();
        MutationResultListener standard = listener("XML", name -> new BufferedWriter(complete));
        weekly.runStart();
        standard.runStart();
        for (String owner : List.of("sample.Words", "sample.Lines")) {
            ClassMutationResults result = uncovered(owner);
            weekly.handleMutationResult(result);
            standard.handleMutationResult(result);
            assertTrue(xml.toString(), xml.toString().contains(owner));
            assertTrue(xml.toString(), xml.toString().contains("NO_COVERAGE"));
            assertTrue(xml.toString().stripTrailing().endsWith("</mutation>"));
            assertEquals("", complete.toString());
        }
        weekly.runEnd();
        standard.runEnd();
        assertEquals(complete.toString(), xml.toString());
    }

    @Test
    public void aFailedFlushFailsTheRun() {
        MutationResultListener weekly = listener("WEEKLYXML", name -> new BufferedWriter(new StringWriter()) {
            @Override public void flush() throws IOException {
                throw new IOException("full");
            }
        });
        weekly.runStart();
        UncheckedIOException error = assertThrows(UncheckedIOException.class, () -> weekly.handleMutationResult(uncovered("sample.Words")));
        assertEquals("full", error.getCause().getMessage());
    }
}
