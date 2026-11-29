package com.growloop.engagement;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** GrowLoop engagement-service (Person B, ADR-015). See services/engagement-service/README.md. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class EngagementServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(EngagementServiceApplication.class, args);
    }
}
