package com.chronopulse.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class StepSpecTest {

    @Test
    void fillsDefaultsForOmittedFields() {
        StepSpec step = new StepSpec("extract", null, null, null, null, null);

        assertThat(step.dependsOn()).isEmpty();
        assertThat(step.executionMode()).isEqualTo(ExecutionMode.HTTP_CALLBACK);
        assertThat(step.targetEndpoint()).isEqualTo(StepSpec.DEFAULT_TARGET_ENDPOINT);
        assertThat(step.timeoutMs()).isEqualTo(StepSpec.DEFAULT_TIMEOUT_MS);
        assertThat(step.maxRetries()).as("null means: inherit the workflow's value").isNull();
    }

    @Test
    void kafkaStepsGetNoHttpDefaultEndpoint() {
        StepSpec step = new StepSpec("publish", List.of(), ExecutionMode.KAFKA_COMMAND, null, 2, 5_000);

        assertThat(step.targetEndpoint()).as("a Kafka step must name its topic explicitly").isNull();
        assertThat(step.maxRetries()).isEqualTo(2);
        assertThat(step.timeoutMs()).isEqualTo(5_000);
    }

    @Test
    void dependsOnIsDefensivelyCopiedAndImmutable() {
        List<String> deps = new ArrayList<>(List.of("extract"));
        StepSpec step = new StepSpec("transform", deps, null, null, null, null);
        deps.add("sneaky");

        assertThat(step.dependsOn()).containsExactly("extract");
        assertThatThrownBy(() -> step.dependsOn().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void httpFactoryBuildsADependentStep() {
        StepSpec step = StepSpec.http("load", "transform");

        assertThat(step.stepKey()).isEqualTo("load");
        assertThat(step.dependsOn()).containsExactly("transform");
    }
}
