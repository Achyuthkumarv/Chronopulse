package com.chronopulse.server.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.server.engine.BackoffPolicy;
import java.time.Duration;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

/** The retry jitter's random numbers must work on slimmed Java runtimes, such as the Docker JRE image. */
class EngineConfigRandomTest {

    @Test
    void doesNotNeedTheJdkRandomModule() {
        RandomGenerator random = EngineConfig.threadLocalRandom();

        // RandomGenerator.getDefault() returned a class from jdk.random, which the eclipse-temurin JRE image leaves
        // out: the server then failed at start with "No implementation of ... L32X64MixRandom is available".
        assertThat(random.getClass().getModule().getName()).isNotEqualTo("jdk.random");
    }

    @Test
    void givesJitterThatStaysInsideItsBand() {
        BackoffPolicy policy = new BackoffPolicy(Duration.ofSeconds(10), Duration.ofMinutes(5), 0.2,
                EngineConfig.threadLocalRandom());

        for (int i = 0; i < 1_000; i++) {
            assertThat(policy.delayAfter(1)).isBetween(Duration.ofSeconds(8), Duration.ofSeconds(12));
        }
    }
}
