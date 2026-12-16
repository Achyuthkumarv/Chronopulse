package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

class BackoffPolicyTest {

    // RandomGenerator.nextDouble() is derived from nextLong(): these pin it to 0.0, 0.5 and just under 1.0.
    private static final RandomGenerator LOWEST = () -> 0L;
    private static final RandomGenerator MIDDLE = () -> Long.MIN_VALUE;
    private static final RandomGenerator HIGHEST = () -> -1L;

    private static BackoffPolicy policy(RandomGenerator random) {
        return new BackoffPolicy(Duration.ofSeconds(2), Duration.ofMinutes(5), 0.2, random);
    }

    @Test
    void doublesWithEveryFailedAttempt() {
        BackoffPolicy noJitter = policy(MIDDLE);

        assertThat(noJitter.delayAfter(1)).isEqualTo(Duration.ofSeconds(2));
        assertThat(noJitter.delayAfter(2)).isEqualTo(Duration.ofSeconds(4));
        assertThat(noJitter.delayAfter(3)).isEqualTo(Duration.ofSeconds(8));
        assertThat(noJitter.delayAfter(4)).isEqualTo(Duration.ofSeconds(16));
    }

    @Test
    void neverExceedsTheCap() {
        assertThat(policy(MIDDLE).delayAfter(30)).isEqualTo(Duration.ofMinutes(5));
        // Attempt 8: 2 s x 2^7 = 256 s, under the 300 s cap. +20 % would be 307 s.
        assertThat(policy(HIGHEST).delayAfter(8)).as("jitter cannot push a wait past the cap")
                .isEqualTo(Duration.ofMinutes(5));
        assertThat(policy(LOWEST).delayAfter(8)).as("but still spreads waits below it")
                .isEqualTo(Duration.ofMillis(204_800));
    }

    @Test
    void jitterSpreadsDelaysByAtMostTwentyPercent() {
        assertThat(policy(LOWEST).delayAfter(3)).isEqualTo(Duration.ofMillis(6_400));
        assertThat(policy(HIGHEST).delayAfter(3)).isBetween(Duration.ofMillis(9_599), Duration.ofMillis(9_600));
    }

    @Test
    void rejectsJitterThatCouldProduceZeroOrNegativeDelays() {
        assertThatThrownBy(() -> new BackoffPolicy(Duration.ofSeconds(1), Duration.ofSeconds(2), 1.0, MIDDLE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
