package com.chronopulse.starter;

import static org.assertj.core.api.Assertions.assertThat;

import com.chronopulse.api.TaskDispatchRequest;
import com.chronopulse.starter.annotation.ChronoTask;
import com.chronopulse.starter.config.ChronoClientAutoConfiguration;
import com.chronopulse.starter.registry.ChronoTaskRegistry;
import com.chronopulse.starter.registry.TaskHandler;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

class ChronoTaskScannerTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ChronoClientAutoConfiguration.class, JacksonAutoConfiguration.class))
            .withPropertyValues(
                    "spring.application.name=svc",
                    "chronopulse.client.server-url=http://localhost:8080",
                    "chronopulse.client.callback-base-url=http://svc:8081",
                    "chronopulse.client.hmac-secret=s");

    static class Etl {
        @ChronoTask(workflow = "etl", step = "load", dependsOn = "extract")
        void load() {
        }

        @ChronoTask(workflow = "etl", step = "extract")
        private Map<String, Object> extract() { // private is fine on an unproxied bean
            return Map.of("rows", 1);
        }
    }

    @Test
    void groupsStepsByWorkflowSortedByKey() {
        runner.withBean(Etl.class).run(context -> {
            ChronoTaskRegistry registry = context.getBean(ChronoTaskRegistry.class);
            assertThat(registry.workflows()).containsOnlyKeys("etl");
            assertThat(registry.workflows().get("etl")).extracting(h -> h.spec().step()).containsExactly("extract", "load");
            assertThat(registry.find("etl", "extract").orElseThrow().invoke(context())).isEqualTo(Map.of("rows", 1));
        });
    }

    public static class Audited {
        @ChronoTask(workflow = "audited", step = "only")
        public Map<String, Object> only() {
            return Map.of("ok", true);
        }
    }

    @Test
    void findsStepsBehindAProxyAndKeepsTheProxysBehaviour() {
        AtomicInteger interceptions = new AtomicInteger();
        runner.withBean("audited", Audited.class, () -> {
            ProxyFactory factory = new ProxyFactory(new Audited());
            factory.setProxyTargetClass(true); // a CGLIB subclass, like @Transactional produces
            factory.addAdvice((MethodInterceptor) invocation -> {
                interceptions.incrementAndGet();
                return invocation.proceed();
            });
            return (Audited) factory.getProxy();
        }).run(context -> {
            TaskHandler handler = context.getBean(ChronoTaskRegistry.class).find("audited", "only").orElseThrow();
            assertThat(handler.invoke(context())).isEqualTo(Map.of("ok", true));
            assertThat(interceptions).as("the call went through the proxy").hasValue(1);
        });
    }

    public static class PrivateOnProxy {
        @ChronoTask(workflow = "w", step = "s")
        private void hidden() {
        }
    }

    @Test
    void refusesPrivateStepsOnProxiedBeans() {
        runner.withBean("p", PrivateOnProxy.class, () -> {
            ProxyFactory factory = new ProxyFactory(new PrivateOnProxy());
            factory.setProxyTargetClass(true);
            return (PrivateOnProxy) factory.getProxy();
        }).run(context -> assertStartupFailed(context, "is private on a proxied bean"));
    }

    static class TwoCrons {
        @ChronoTask(workflow = "report", step = "a", cron = "0 0 1 * * *")
        void a() {
        }

        @ChronoTask(workflow = "report", step = "b", dependsOn = "a", cron = "0 0 2 * * *")
        void b() {
        }
    }

    @Test
    void conflictingCronsFailStartup() {
        runner.withBean(TwoCrons.class).run(context -> assertStartupFailed(context,
                "different crons [0 0 1 * * *, 0 0 2 * * *]"));
    }

    static class DanglingDependency {
        @ChronoTask(workflow = "w", step = "b", dependsOn = "a")
        void b() {
        }
    }

    @Test
    void unknownDependenciesFailStartup() {
        runner.withBean(DanglingDependency.class).run(context -> assertStartupFailed(context,
                "step 'b'", "depends on unknown step 'a'"));
    }

    static class First {
        @ChronoTask(workflow = "w", step = "same")
        void one() {
        }
    }

    static class Second {
        @ChronoTask(workflow = "w", step = "same")
        void two() {
        }
    }

    @Test
    void aStepDeclaredTwiceFailsStartup() {
        runner.withBean(First.class).withBean(Second.class).run(context -> assertStartupFailed(context,
                "step 'same' is declared twice"));
    }

    static class WrongParameters {
        @ChronoTask(workflow = "w", step = "s")
        void run(String unexpected) {
        }
    }

    @Test
    void unsupportedParametersFailStartup() {
        runner.withBean(WrongParameters.class).run(context -> assertStartupFailed(context,
                "must take no parameters or one TaskContext"));
    }

    /** Startup failed, and some exception in the cause chain says all of {@code fragments}. */
    private static void assertStartupFailed(AssertableWebApplicationContext context, String... fragments) {
        assertThat(context).hasFailed();
        StringBuilder messages = new StringBuilder();
        for (Throwable t = context.getStartupFailure(); t != null; t = t.getCause()) {
            messages.append(t.getMessage()).append('\n');
        }
        assertThat(messages.toString()).contains(fragments);
    }

    private static TaskContext context() {
        return new TaskContext(new TaskDispatchRequest(UUID.randomUUID(), UUID.randomUUID(), "w", "s", 1, Map.of(), Map.of()),
                JsonMapper.builder().build());
    }
}
