package com.astrovm.crosstune.pitest;

import java.util.Collection;
import java.util.function.Consumer;
import org.pitest.mutationtest.build.InterceptorParameters;
import org.pitest.mutationtest.build.InterceptorType;
import org.pitest.mutationtest.build.ProjectMutationInterceptor;
import org.pitest.mutationtest.build.ProjectMutationInterceptorFactory;
import org.pitest.mutationtest.engine.MutationDetails;
import org.pitest.plugin.Feature;
import org.pitest.util.Log;

/**
 * A weekly part can stop during the first class, before PIT writes any results. Once PIT assigns
 * tests, log every change no test reaches. These never run in a minion, so its log omits them.
 */
public final class UncoveredChanges implements ProjectMutationInterceptorFactory {
    @Override
    public Feature provides() {
        return Feature.named("UNCOVERED").withOnByDefault(true).withDescription(description());
    }

    @Override
    public String description() {
        return "Name changes with no tests in the verbose log of a weekly part";
    }

    @Override
    public ProjectMutationInterceptor createInterceptor(InterceptorParameters params) {
        return new Report(params.data().skipFailingTests(), Log.getLogger()::fine);
    }

    record Report(boolean weekly, Consumer<String> write) implements ProjectMutationInterceptor {
        @Override
        public InterceptorType type() {
            return InterceptorType.REPORT;
        }

        @Override
        public Collection<MutationDetails> intercept(Collection<MutationDetails> mutations) {
            if (weekly) {
                for (MutationDetails mutation : mutations) {
                    if (mutation.getTestsInOrder().isEmpty()) write.accept("No coverage for mutation " + mutation);
                }
            }
            return mutations;
        }
    }
}
