package com.chronopulse.server.metrics;

import com.chronopulse.server.dag.FailureOutcome;
import com.chronopulse.server.dispatch.DispatchResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Engine metrics, exported at {@code /actuator/prometheus}. Workflow and step names are tags: their
 * number is bounded by what is registered, which keeps the series count under control.
 */
@Component
public class ChronoMetrics {

    private final MeterRegistry registry;

    public ChronoMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** One dispatch attempt: {@code chronopulse_dispatch_seconds{workflow,step,outcome}}. */
    public void dispatched(String workflow, String step, DispatchResult result) {
        Timer.builder("chronopulse.dispatch")
                .description("Time to dispatch one task attempt to its owning service")
                .tag("workflow", workflow)
                .tag("step", step)
                .tag("outcome", switch (result.outcome()) {
                    case SUCCEEDED -> "success";
                    case FAILED -> "failure";
                    case ACCEPTED -> "accepted";
                })
                .register(registry)
                .record(Duration.ofMillis(result.durationMs()));
    }

    public void completed(String workflow, String step) {
        counter("chronopulse.tasks.completed", workflow, step).increment();
    }

    public void failed(String workflow, String step, FailureOutcome outcome) {
        counter(outcome == FailureOutcome.DEAD_LETTERED ? "chronopulse.tasks.dead_lettered" : "chronopulse.tasks.retried",
                workflow, step).increment();
    }

    public void staleResult() {
        Counter.builder("chronopulse.results.stale")
                .description("Results discarded because their lease had been reassigned")
                .register(registry)
                .increment();
    }

    public void leasesReaped(int requeued, int deadLettered) {
        if (requeued > 0) {
            Counter.builder("chronopulse.leases.reaped").tag("outcome", "requeued").register(registry).increment(requeued);
        }
        if (deadLettered > 0) {
            Counter.builder("chronopulse.leases.reaped").tag("outcome", "dead_lettered").register(registry)
                    .increment(deadLettered);
        }
    }

    private Counter counter(String name, String workflow, String step) {
        return Counter.builder(name).tag("workflow", workflow).tag("step", step).register(registry);
    }
}
