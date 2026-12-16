package com.chronopulse.server.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * B5 in plan/phase-11: does a {@code @Scheduled} loop keep running while another bean is being
 * destroyed? The worker poller drains in-flight tasks in its {@code close()}, which runs during bean
 * destruction; if Spring has already stopped the scheduled loops by then, the heartbeat stops and
 * the leases of the draining tasks run out.
 */
class ScheduledLoopsAtShutdownTest {

    static final AtomicInteger beats = new AtomicInteger();
    static volatile int beatsSeenDuringDrain = -1;

    static class Beater {
        @Scheduled(fixedDelay = 20)
        void beat() {
            beats.incrementAndGet();
        }
    }

    static class Drainer implements DisposableBean {
        @Override
        public void destroy() throws InterruptedException {
            int before = beats.get();
            Thread.sleep(300);
            beatsSeenDuringDrain = beats.get() - before;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ImportAutoConfiguration(TaskSchedulingAutoConfiguration.class)
    static class App {
        @Bean
        Beater beater() {
            return new Beater();
        }

        @Bean
        Drainer drainer() {
            return new Drainer();
        }
    }

    @Test
    void springStopsScheduledLoopsBeforeBeansAreDestroyed() throws InterruptedException {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(App.class)
                .web(WebApplicationType.NONE)
                .properties("spring.threads.virtual.enabled=true", "spring.main.banner-mode=off")
                .run();
        Thread.sleep(200);
        assertThat(beats.get()).as("the loop runs while the context is up").isPositive();

        context.close();

        assertThat(beatsSeenDuringDrain)
                .as("no @Scheduled beat runs while a bean drains in destroy(): the heartbeat cannot rely on @Scheduled")
                .isZero();
    }
}
