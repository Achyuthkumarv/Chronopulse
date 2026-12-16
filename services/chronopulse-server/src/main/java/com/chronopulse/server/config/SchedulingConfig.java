package com.chronopulse.server.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} loops unless {@code chronopulse.scheduling.enabled=false}.
 *
 * <p>With virtual threads enabled, Spring Boot schedules each loop on its own virtual thread, so a
 * slow loop never delays another and there is no scheduler pool size to tune.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnBooleanProperty(name = "chronopulse.scheduling.enabled", matchIfMissing = true)
class SchedulingConfig {
}
