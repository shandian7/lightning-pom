package com.lightningpom.pipeline;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Entry point of the pipeline-build service.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class PipelineBuildApplication {

    public static void main(String[] args) {
        SpringApplication.run(PipelineBuildApplication.class, args);
    }
}
