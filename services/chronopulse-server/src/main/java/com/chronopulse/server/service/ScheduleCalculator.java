package com.chronopulse.server.service;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * Cron arithmetic with Spring's {@link CronExpression}: six fields, seconds first
 * ({@code second minute hour day-of-month month day-of-week}), evaluated in the workflow's timezone
 * so that "every day at 09:00" means 09:00 local time across daylight-saving changes.
 *
 * <p>When the clocks go back, an hour of local time happens twice. A cron that fires less often than
 * hourly (a daily 01:30, say) fires only the first time that local time comes round, like Unix cron
 * does; without that, Spring's {@link CronExpression} would fire it at 01:30 summer time and again at
 * 01:30 winter time. Crons that fire at least hourly keep firing through the repeated hour, because
 * "every 10 minutes" means every 10 real minutes.
 */
@Component
public class ScheduleCalculator {

    /** Describes what is wrong with a cron/timezone pair, or empty when both are usable. */
    public Optional<String> problem(String cronExpression, String timezone) {
        ZoneId zone;
        try {
            zone = ZoneId.of(timezone);
        } catch (DateTimeException | NullPointerException e) {
            return Optional.of("timezone '%s' is not a valid zone id, e.g. UTC or Asia/Kolkata".formatted(timezone));
        }
        if (cronExpression == null) {
            return Optional.empty();
        }
        String[] fields = cronExpression.trim().split("\\s+");
        if (fields.length == 5) {
            return Optional.of(("cronExpression '%s' has 5 fields; Spring cron needs 6 "
                    + "(second minute hour day-of-month month day-of-week). Did you mean '0 %s'?")
                    .formatted(cronExpression, cronExpression));
        }
        try {
            if (CronExpression.parse(cronExpression).next(ZonedDateTime.now(zone)) == null) {
                return Optional.of("cronExpression '%s' never fires".formatted(cronExpression));
            }
        } catch (IllegalArgumentException e) {
            return Optional.of("cronExpression '%s' is invalid: %s".formatted(cronExpression, e.getMessage()));
        }
        return Optional.empty();
    }

    /** The first fire time strictly after {@code after}, skipping a local time that repeats when clocks go back. */
    public Instant next(String cronExpression, String timezone, Instant after) {
        CronExpression cron = CronExpression.parse(cronExpression);
        ZonedDateTime from = after.atZone(ZoneId.of(timezone));
        ZonedDateTime next = cron.next(from);
        // Local time not moving forward means a second pass through a repeated hour: skip it.
        while (next != null && !next.toLocalDateTime().isAfter(from.toLocalDateTime())
                && !firesHourlyOrMore(cron, next)) {
            next = cron.next(next);
        }
        if (next == null) {
            throw new IllegalStateException("cron '" + cronExpression + "' never fires after " + after);
        }
        return next.toInstant();
    }

    private static boolean firesHourlyOrMore(CronExpression cron, ZonedDateTime fire) {
        ZonedDateTime following = cron.next(fire);
        return following != null && Duration.between(fire, following).compareTo(Duration.ofHours(1)) <= 0;
    }
}
