package com.lightningpom.gateway.controlplane;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * {@code UserDetailsServiceAutoConfiguration} is excluded rather than left to back off on its own
 * conditions: when it activates it generates a password and prints it to the log, which is the exact
 * behaviour this project was started to stop having.
 */
@SpringBootApplication(
        scanBasePackages = "com.lightningpom.gateway",
        exclude = UserDetailsServiceAutoConfiguration.class)
public class ControlPlaneApplication {

    public static void main(String[] args) {
        SpringApplication.run(ControlPlaneApplication.class, args);
    }
}
