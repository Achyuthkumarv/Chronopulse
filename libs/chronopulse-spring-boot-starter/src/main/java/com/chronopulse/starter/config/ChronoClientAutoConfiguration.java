package com.chronopulse.starter.config;

import com.chronopulse.starter.client.ChronoServerClient;
import com.chronopulse.starter.kafka.ChronoKafkaCommandListener;
import com.chronopulse.starter.registry.ChronoTaskRegistry;
import com.chronopulse.starter.registry.ChronoTaskScanner;
import com.chronopulse.starter.registry.TaskInvoker;
import com.chronopulse.starter.registry.WorkflowRegistrar;
import com.chronopulse.starter.web.ChronoExecutionEndpoint;
import com.chronopulse.starter.web.HmacRequestVerifier;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires the ChronoPulse client into any servlet application that has this starter on its classpath.
 * Discovered through
 * {@code META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports}, so the
 * application needs no {@code @Import} or component scan of this package.
 */
@AutoConfiguration(after = {JacksonAutoConfiguration.class, RestClientAutoConfiguration.class})
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnBooleanProperty(name = "chronopulse.client.enabled", matchIfMissing = true)
@EnableConfigurationProperties(ChronoClientProperties.class)
public class ChronoClientAutoConfiguration {

    private static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    /**
     * {@code static}, so creating the post-processor does not require this configuration class (or
     * anything it depends on) to exist yet. Post-processors must be created before ordinary beans.
     */
    @Bean
    static ChronoTaskScanner chronoTaskScanner() {
        return new ChronoTaskScanner();
    }

    @Bean
    ChronoTaskRegistry chronoTaskRegistry(ChronoTaskScanner scanner) {
        return scanner.registry();
    }

    @Bean
    ChronoClientSettings chronoClientSettings(ChronoClientProperties properties, Environment environment) {
        return ChronoClientSettings.from(properties, environment);
    }

    @Bean
    @ConditionalOnMissingBean
    ChronoServerClient chronoServerClient(ObjectProvider<RestClient.Builder> builder, ChronoClientSettings settings) {
        return new ChronoServerClient(builder.getIfAvailable(RestClient::builder), settings.serverUrl());
    }

    @Bean
    WorkflowRegistrar chronoWorkflowRegistrar(ChronoTaskRegistry registry, ChronoServerClient client,
                                              ChronoClientSettings settings) {
        return new WorkflowRegistrar(registry, client, settings);
    }

    @Bean
    HmacRequestVerifier chronoHmacRequestVerifier(ChronoClientSettings settings) {
        return new HmacRequestVerifier(settings.hmacSecret(), MAX_CLOCK_SKEW, Clock.systemUTC());
    }

    @Bean
    TaskInvoker chronoTaskInvoker(JsonMapper mapper) {
        return new TaskInvoker(mapper);
    }

    @Bean
    ChronoExecutionEndpoint chronoExecutionEndpoint(ChronoTaskRegistry registry, HmacRequestVerifier verifier,
                                                    TaskInvoker invoker, JsonMapper mapper) {
        return new ChronoExecutionEndpoint(registry, verifier, invoker, mapper);
    }

    @Bean
    RouterFunction<ServerResponse> chronoExecutionRoute(ChronoExecutionEndpoint endpoint, ChronoClientSettings settings) {
        return endpoint.routes(settings.executePath());
    }

    /**
     * KAFKA_COMMAND support, only when Kafka is on the classpath and a command topic is configured.
     * A nested class, so that this whole configuration still loads in applications without Kafka:
     * the Kafka types it mentions are only resolved when its conditions match.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(KafkaTemplate.class)
    @ConditionalOnProperty(prefix = "chronopulse.client.kafka", name = "command-topic")
    static class KafkaCommandConfiguration {

        @Bean
        ChronoKafkaCommandListener chronoKafkaCommandListener(ChronoTaskRegistry registry, TaskInvoker invoker,
                                                              ChronoServerClient server, JsonMapper mapper,
                                                              ChronoClientSettings settings) {
            return new ChronoKafkaCommandListener(registry, invoker, server, mapper, settings.kafkaHeartbeat());
        }

        /** This service consumes the topic, so it declares it. */
        @Bean
        NewTopic chronoCommandTopic(ChronoClientSettings settings) {
            return TopicBuilder.name(settings.kafkaCommandTopic()).partitions(3).replicas(1).build();
        }
    }
}
