package com.astrovm.crosstune.pitest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import org.junit.Test;
import org.pitest.classinfo.ClassName;
import org.pitest.coverage.TestInfo;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.InterceptorType;
import org.pitest.mutationtest.build.ProjectMutationInterceptorFactory;
import org.pitest.mutationtest.config.ReportOptions;
import org.pitest.mutationtest.engine.Location;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.mutationtest.engine.MutationIdentifier;

public class UncoveredChangesTest {
    private MutationDetails mutation(int index) {
        Location at = Location.location(ClassName.fromString("song.Lyrics"), "read", "()V");
        MutationIdentifier id = new MutationIdentifier(at, index, "VOID_METHOD_CALLS");
        return new MutationDetails(id, "Words.kt", "removed call to updateScope", 8, 2);
    }

    @Test
    public void theReporterFollowsTheWeeklySettingAndNeverFiltersAnyChange() {
        var factory = ServiceLoader.load(ProjectMutationInterceptorFactory.class).stream()
            .map(ServiceLoader.Provider::get).filter(UncoveredChanges.class::isInstance).findFirst().orElseThrow();
        assertFalse(factory.description().isBlank());
        assertTrue(factory.provides().isOnByDefault());
        for (boolean weekly : List.of(true, false)) {
            ReportOptions options = new ReportOptions();
            options.setSkipFailingTests(weekly);
            var reporter = factory.createInterceptor(new InterceptorParameters(null, options, null, null, null, null, null));
            assertEquals(InterceptorType.REPORT, reporter.type());
            assertEquals(weekly, ((UncoveredChanges.Report) reporter).weekly());
            var changes = List.of(mutation(7));
            assertSame(changes, reporter.intercept(changes));
        }
    }

    @Test
    public void onlyAWeeklyPartLogsTheChangesWithNoTestsBeforeAnyChangeRuns() {
        MutationDetails reached = mutation(5);
        reached.addTestsInOrder(List.of(new TestInfo("song.Test", "song.Test.words", 1, Optional.empty(), 1)));
        MutationDetails first = mutation(7);
        MutationDetails second = mutation(9);
        var changes = List.of(first, reached, second);
        List<String> log = new ArrayList<>();
        new UncoveredChanges.Report(false, log::add).intercept(changes);
        assertTrue(log.isEmpty());
        assertSame(changes, new UncoveredChanges.Report(true, log::add).intercept(changes));
        assertEquals(List.of("No coverage for mutation " + first, "No coverage for mutation " + second), log);
    }
}
