package com.chronopulse.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Entry point for the ChronoPulse control plane and execution engine. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class ChronopulseServerApplication {

    public static void main(String[] args) {
        SpringApplication.run(ChronopulseServerApplication.class, args);
    }
}
