package com.chronopulse.server;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A throwaway PostgreSQL 16 and Kafka 4.2 for integration tests.
 *
 * <p>{@code @ServiceConnection} hands the container's URL and credentials to the DataSource (and
 * Flyway), so no test properties file is needed. Spring caches the application context between test
 * classes that share the same configuration, so one container serves the whole test run.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return new PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"));
    }

    /** Same broker version as docker-compose.yml; {@code @ServiceConnection} points Spring Kafka at it. */
    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.2"));
    }
}
