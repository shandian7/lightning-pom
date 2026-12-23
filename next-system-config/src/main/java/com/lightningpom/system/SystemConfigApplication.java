package com.lightningpom.system;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Entry point of the system-config service.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class SystemConfigApplication {

    public static void main(String[] args) {
        SpringApplication.run(SystemConfigApplication.class, args);
    }
}
