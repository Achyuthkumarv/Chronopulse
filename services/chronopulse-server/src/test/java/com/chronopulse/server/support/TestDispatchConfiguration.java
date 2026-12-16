package com.chronopulse.server.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

@TestConfiguration(proxyBeanMethods = false)
public class TestDispatchConfiguration {

    @Bean
    FakeDispatcher fakeDispatcher() {
        return new FakeDispatcher();
    }
}
