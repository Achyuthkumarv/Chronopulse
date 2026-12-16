package com.chronopulse.server.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class ScheduleCalculatorTest {

    private final ScheduleCalculator schedule = new ScheduleCalculator();

    @Test
    void evaluatesTheCronInTheWorkflowsTimezone() {
        // 09:00 in India is 03:30 UTC.
        assertThat(schedule.next("0 0 9 * * *", "Asia/Kolkata", Instant.parse("2026-11-23T00:00:00Z")))
                .isEqualTo(Instant.parse("2026-11-23T03:30:00Z"));
        assertThat(schedule.next("0 0 9 * * *", "Asia/Kolkata", Instant.parse("2026-11-23T04:00:00Z")))
                .isEqualTo(Instant.parse("2026-11-24T03:30:00Z"));
    }

    @Test
    void nextIsStrictlyAfterTheGivenInstant() {
        Instant tick = Instant.parse("2026-11-23T10:00:10Z");
        assertThat(schedule.next("*/10 * * * * *", "UTC", tick)).isEqualTo(Instant.parse("2026-11-23T10:00:20Z"));
    }

    @Test
    void aDailyCronFiresOnceOnTheNightTheClocksGoBack() {
        // New York leaves daylight-saving time on 2026-11-01: 01:00 to 01:59 happens twice.
        String cron = "0 30 1 * * *";
        Instant t = Instant.parse("2026-10-31T00:00:00Z");
        java.util.List<Instant> fires = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            t = schedule.next(cron, "America/New_York", t);
            fires.add(t);
        }
        assertThat(fires).containsExactly(
                Instant.parse("2026-10-31T05:30:00Z"),  // Oct 31, 01:30 EDT
                Instant.parse("2026-11-01T05:30:00Z"),  // Nov 1, the first 01:30 (EDT)
                Instant.parse("2026-11-02T06:30:00Z")); // Nov 2, 01:30 EST: the second 01:30 of Nov 1 is skipped
    }

    @Test
    void aFrequentCronKeepsFiringThroughTheRepeatedHour() {
        // 01:50 EDT is 05:50Z; ten real minutes later it is 01:00 EST (06:00Z).
        assertThat(schedule.next("0 */10 * * * *", "America/New_York", Instant.parse("2026-11-01T05:50:00Z")))
                .isEqualTo(Instant.parse("2026-11-01T06:00:00Z"));
    }

    @Test
    void acceptsValidExpressionsAndMacros() {
        assertThat(schedule.problem("*/10 * * * * *", "UTC")).isEmpty();
        assertThat(schedule.problem("@daily", "Europe/Berlin")).isEmpty();
        assertThat(schedule.problem(null, "UTC")).as("no cron means trigger-only").isEmpty();
    }

    @Test
    void explainsFiveFieldUnixCrons() {
        assertThat(schedule.problem("0 9 * * *", "UTC")).hasValueSatisfying(problem -> assertThat(problem)
                .contains("needs 6").contains("Did you mean '0 0 9 * * *'?"));
    }

    @Test
    void rejectsGarbageAndUnknownZones() {
        assertThat(schedule.problem("every day please", "UTC")).hasValueSatisfying(p -> assertThat(p).contains("invalid"));
        assertThat(schedule.problem("0 0 9 * * *", "Mars/Olympus")).hasValueSatisfying(p -> assertThat(p).contains("timezone"));
    }
}
