package com.chronopulse.server.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.StepSpec;
import java.util.List;
import org.junit.jupiter.api.Test;

class DagValidatorTest {

    private final DagValidator validator = new DagValidator();

    @Test
    void acceptsADiamond() {
        assertThat(validator.validate(List.of(
                StepSpec.http("A"), StepSpec.http("B", "A"), StepSpec.http("C", "A"), StepSpec.http("D", "B", "C"))))
                .isEmpty();
    }

    @Test
    void requiresAtLeastOneStep() {
        assertThat(validator.validate(List.of())).containsExactly("steps: at least one step is required");
    }

    @Test
    void reportsDuplicateKeys() {
        assertThat(validator.validate(List.of(StepSpec.http("A"), StepSpec.http("A"))))
                .containsExactly("steps: duplicate stepKey 'A'");
    }

    @Test
    void reportsUnknownAndSelfDependenciesTogether() {
        assertThat(validator.validate(List.of(StepSpec.http("A", "A"), StepSpec.http("B", "X"))))
                .containsExactlyInAnyOrder(
                        "step 'A' depends on itself",
                        "step 'B' depends on unknown step 'X'");
    }

    @Test
    void namesOnlyTheStepsOnTheCycle() {
        // R is a fine root, A -> B -> C -> A is the cycle, D merely depends on the cycle.
        assertThat(validator.validate(List.of(
                StepSpec.http("R"),
                StepSpec.http("A", "R", "C"),
                StepSpec.http("B", "A"),
                StepSpec.http("C", "B"),
                StepSpec.http("D", "C"))))
                .containsExactly("dependency cycle among steps: A, B, C");
    }

    @Test
    void aGraphWithNoRootIsACycle() {
        assertThat(validator.validate(List.of(StepSpec.http("A", "B"), StepSpec.http("B", "A"))))
                .containsExactly("dependency cycle among steps: A, B");
    }
}
