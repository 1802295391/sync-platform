package com.sync.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ComponentScan(basePackages = {"com.sync"})
@EntityScan(basePackages = {"com.sync"})
@EnableJpaRepositories(basePackages = {"com.sync"})
@EnableAsync
@EnableScheduling
public class SyncApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(SyncApiApplication.class, args);
    }
}
