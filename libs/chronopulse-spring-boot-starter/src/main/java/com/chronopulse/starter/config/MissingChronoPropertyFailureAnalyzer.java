package com.chronopulse.starter.config;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a missing-property startup failure into Spring Boot's "APPLICATION FAILED TO START /
 * Description / Action" report instead of a stack trace. Registered in {@code META-INF/spring.factories}.
 */
public class MissingChronoPropertyFailureAnalyzer extends AbstractFailureAnalyzer<MissingChronoPropertyException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, MissingChronoPropertyException cause) {
        String description = "The ChronoPulse client needs these properties, which are not set:\n    "
                + String.join("\n    ", cause.missing());
        String action = """
                Set them, for example in application.yml:

                    chronopulse:
                      client:
                        server-url: http://localhost:8080
                        callback-base-url: http://localhost:8081
                        hmac-secret: ${CHRONOPULSE_HMAC_SECRET}

                or switch the client off with chronopulse.client.enabled=false.""";
        return new FailureAnalysis(description, action, cause);
    }
}
