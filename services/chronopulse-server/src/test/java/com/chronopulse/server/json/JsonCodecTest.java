package com.chronopulse.server.json;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.ExecutionMode;
import com.chronopulse.api.StepSpec;
import com.chronopulse.server.support.IntegrationTest;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Steps are stored as JSON; what goes in must come back out identical, with no extra properties. */
class JsonCodecTest extends IntegrationTest {

    @Autowired
    JsonCodec json;

    @Autowired
    JsonMapper mapper;

    @Test
    void stepsRoundTripExactly() {
        List<StepSpec> steps = List.of(
                StepSpec.http("extract"),
                new StepSpec("publish", List.of("extract"), ExecutionMode.KAFKA_COMMAND, "billing.commands", 5, 1_000));

        String text = json.write(steps);

        assertThat(json.readSteps(text)).isEqualTo(steps);
        List<Map<String, Object>> raw = mapper.readValue(text, new TypeReference<>() {
        });
        assertThat(raw.getFirst()).containsOnlyKeys(
                "stepKey", "dependsOn", "executionMode", "targetEndpoint", "maxRetries", "timeoutMs");
    }
}
