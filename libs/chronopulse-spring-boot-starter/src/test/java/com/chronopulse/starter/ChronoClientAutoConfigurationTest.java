package com.chronopulse.starter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.starter.annotation.ChronoTask;
import com.chronopulse.starter.client.ChronoServerClient;
import com.chronopulse.starter.kafka.ChronoKafkaCommandListener;
import com.chronopulse.starter.config.ChronoClientAutoConfiguration;
import com.chronopulse.starter.config.MissingChronoPropertyException;
import com.chronopulse.starter.config.MissingChronoPropertyFailureAnalyzer;
import com.chronopulse.starter.registry.ChronoTaskRegistry;
import com.chronopulse.starter.registry.WorkflowRegistrar;
import com.chronopulse.starter.web.ChronoExecutionEndpoint;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.client.RestClient;

/** The auto-configuration's switches, tested without starting a server. */
class ChronoClientAutoConfigurationTest {

    private static final AutoConfigurations CONFIGURATIONS = AutoConfigurations.of(
            ChronoClientAutoConfiguration.class, JacksonAutoConfiguration.class, RestClientAutoConfiguration.class);

    private final WebApplicationContextRunner web = new WebApplicationContextRunner()
            .withConfiguration(CONFIGURATIONS)
            .withPropertyValues(
                    "spring.application.name=billing",
                    "chronopulse.client.server-url=http://localhost:8080",
                    "chronopulse.client.callback-base-url=http://billing:8081",
                    "chronopulse.client.hmac-secret=s3cret");

    @Test
    void createsTheClientInAServletApplication() {
        web.run(context -> assertThat(context)
                .hasSingleBean(ChronoTaskRegistry.class)
                .hasSingleBean(WorkflowRegistrar.class)
                .hasSingleBean(ChronoExecutionEndpoint.class)
                .hasSingleBean(ChronoServerClient.class)
                .hasBean("chronoExecutionRoute"));
    }

    @Test
    void stepsAsideWhenDisabled() {
        web.withPropertyValues("chronopulse.client.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ChronoTaskRegistry.class));
    }

    @Test
    void stepsAsideOutsideServletApplications() {
        new ApplicationContextRunner().withConfiguration(CONFIGURATIONS)
                .run(context -> assertThat(context).doesNotHaveBean(ChronoTaskRegistry.class));
    }

    @Test
    void letsTheApplicationReplaceTheServerClient() {
        ChronoServerClient custom = new ChronoServerClient(RestClient.builder(), "http://elsewhere");
        web.withBean(ChronoServerClient.class, () -> custom)
                .run(context -> assertThat(context.getBean(ChronoServerClient.class)).isSameAs(custom));
    }

    @Test
    void explainsWhichRequiredPropertiesAreMissing() {
        new WebApplicationContextRunner().withConfiguration(CONFIGURATIONS).run(context -> {
            assertThat(context).hasFailed();
            Throwable failure = context.getStartupFailure();
            MissingChronoPropertyException cause = findCause(failure);
            assertThat(cause.missing()).containsExactly(
                    "chronopulse.client.server-url",
                    "chronopulse.client.callback-base-url",
                    "chronopulse.client.hmac-secret",
                    "chronopulse.client.service-name (or spring.application.name)");

            FailureAnalysis analysis = new MissingChronoPropertyFailureAnalyzer().analyze(failure);
            assertThat(analysis.getDescription()).contains("chronopulse.client.server-url");
            assertThat(analysis.getAction()).contains("chronopulse.client.enabled=false");
        });
    }

    static class KafkaStep {
        @ChronoTask(workflow = "w", step = "s", mode = ExecutionMode.KAFKA_COMMAND)
        void run() {
        }
    }

    @Test
    void aKafkaStepWithoutACommandTopicFailsStartup() {
        web.withBean(KafkaStep.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasMessageContaining("chronopulse.client.kafka.command-topic");
        });
    }

    @Test
    void theKafkaListenerExistsOnlyWhenACommandTopicIsConfigured() {
        // Never reach a real broker from here (a local one may be running): no topic creation, no consumers.
        WebApplicationContextRunner withKafka = web.withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
                .withPropertyValues("spring.kafka.bootstrap-servers=127.0.0.1:1", "spring.kafka.admin.auto-create=false",
                        "spring.kafka.listener.auto-startup=false");
        withKafka.run(context -> assertThat(context).doesNotHaveBean(ChronoKafkaCommandListener.class));
        withKafka.withPropertyValues("chronopulse.client.kafka.command-topic=billing.commands")
                .run(context -> assertThat(context).hasSingleBean(ChronoKafkaCommandListener.class));
    }

    private static MissingChronoPropertyException findCause(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof MissingChronoPropertyException missing) {
                return missing;
            }
        }
        throw new AssertionError("no MissingChronoPropertyException in " + failure);
    }
}
