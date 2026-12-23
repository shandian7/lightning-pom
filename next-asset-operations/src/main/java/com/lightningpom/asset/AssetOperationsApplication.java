package com.lightningpom.asset;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Entry point of the asset-operations service.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class AssetOperationsApplication {

    public static void main(String[] args) {
        SpringApplication.run(AssetOperationsApplication.class, args);
    }
}
