package com.chronopulse.starter.annotation;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.OverlapPolicy;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method as one step of a ChronoPulse workflow (spec 3.4). All methods that name the same
 * {@code workflow} form its DAG; the starter registers it with the server at startup and runs the
 * method whenever the server dispatches that step.
 *
 * <p>The method takes either no parameter or one {@link com.chronopulse.starter.TaskContext}, and
 * returns a {@code Map}, any object Jackson can turn into a JSON object, or nothing. Throwing an
 * exception fails the attempt; the server retries it with backoff.
 *
 * <pre>{@code
 * @ChronoTask(workflow = "nightly-report", step = "extract", cron = "0 0 2 * * *")
 * Map<String, Object> extract(TaskContext ctx) { ... }
 *
 * @ChronoTask(workflow = "nightly-report", step = "render", dependsOn = "extract")
 * Report render(TaskContext ctx) { ... ctx.upstream("extract", Rows.class) ... }
 * }</pre>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface ChronoTask {

    /** Workflow name, lower-case kebab-case. */
    String workflow();

    /** Step key, unique within the workflow. */
    String step();

    /** Steps that must complete first; empty for root steps. */
    String[] dependsOn() default {};

    /** Spring 6-field cron for the whole workflow. Declare it on one step, or identically on several. */
    String cron() default "";

    /** Zone the cron is evaluated in; empty means UTC. Same rule as {@link #cron()}. */
    String timezone() default "";

    /**
     * What a cron tick does while an earlier run of this workflow is still going. {@code SKIP} on any
     * step makes the whole workflow skip such ticks; the default lets runs overlap. Manual triggers
     * always run.
     */
    OverlapPolicy overlap() default OverlapPolicy.ALLOW;

    /** Retries after the first attempt, so 3 allows up to four attempts. */
    int maxRetries() default 3;

    /**
     * For HTTP steps, the per-attempt timeout enforced by the server's dispatcher. For
     * {@code KAFKA_COMMAND} steps, how long the command may wait in the topic before a service picks it
     * up; after that the server retries the step and this copy is skipped as stale.
     */
    int timeoutMs() default 30_000;

    /**
     * How the server hands this step over. {@code KAFKA_COMMAND} delivers it through
     * {@code chronopulse.client.kafka.command-topic}; the starter then renews the lease while the
     * method runs and reports the result back. Needs spring-boot-starter-kafka on the classpath.
     */
    ExecutionMode mode() default ExecutionMode.HTTP_CALLBACK;
}
