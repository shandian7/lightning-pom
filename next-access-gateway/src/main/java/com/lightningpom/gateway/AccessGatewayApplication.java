package com.lightningpom.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Entry point of the access-gateway service.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class AccessGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(AccessGatewayApplication.class, args);
    }
}
