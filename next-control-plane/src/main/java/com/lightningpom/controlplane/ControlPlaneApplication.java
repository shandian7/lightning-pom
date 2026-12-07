package com.lightningpom.controlplane;

import com.lightningpom.controlplane.ai.AiProperties;
import com.lightningpom.controlplane.config.LoginTenantProperties;
import com.lightningpom.controlplane.config.TenantSelfServeProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * {@code UserDetailsServiceAutoConfiguration} is excluded rather than left to back off on its own
 * conditions: when it activates it generates a password and prints it to the log, which is the exact
 * behaviour this project was started to stop having.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@EnableConfigurationProperties({LoginTenantProperties.class, AiProperties.class, TenantSelfServeProperties.class})
public class ControlPlaneApplication {

    public static void main(String[] args) {
        SpringApplication.run(ControlPlaneApplication.class, args);
    }
}
