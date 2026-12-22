package com.lightningpom.ai;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Entry point of the aigc service.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class AiKnowledgeApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiKnowledgeApplication.class, args);
    }
}
