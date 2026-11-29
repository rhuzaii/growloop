package com.growloop.rewards;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/** GrowLoop rewards-service (Person B). See services/rewards-service/README.md. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class RewardsServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(RewardsServiceApplication.class, args);
    }
}
