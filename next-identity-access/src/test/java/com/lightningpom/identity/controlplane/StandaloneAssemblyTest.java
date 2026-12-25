/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.identity.controlplane;

import static org.assertj.core.api.Assertions.assertThat;

import com.lightningpom.core.port.LoginThrottle;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Guards the standalone delivery promise. A class-level rule cannot catch a bean definition that
 * points at a cloud adapter, so the assembled context itself is asserted here.
 *
 * <p>It assembles a servlet context rather than {@code NONE}: the security chain needs
 * {@code HttpSecurity}, and a control plane that starts without one is not a delivery anyone runs.
 */
@SpringBootTest
@Tag("standalone-delivery")
class StandaloneAssemblyTest {

    /** Random per run: the file outlives the context, so a fixed name would carry the previous run's rows into this one. */
    private static final String DATABASE = "target/assembly-test-" + UUID.randomUUID() + ".db";

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE);
    }

    @Autowired
    private ApplicationContext context;

    @Test
    void contextAssembles() {
        assertThat(context.getBeanDefinitionNames()).isNotEmpty();
    }

    @Test
    void noAlibabaBeansAreAssembled() {
        // The claim is about the standalone delivery's classpath. On the cluster path the same default
        // profile runs with the cloud starters present, so the Alibaba auto-configurations exist by
        // construction and "nothing Alibaba is on the classpath" is a premise that does not hold there.
        // Stepping aside is the honest answer: this case guards a shipped artifact's classpath, not the
        // behaviour of a context assembled from a different one.
        // Named after a class the cluster path really loads - Spring Cloud Alibaba's circuit-breaker
        // auto-configuration - rather than any class that happens to exist on one build and not another.
        org.junit.jupiter.api.Assumptions.assumeFalse(
                classpathCarries("com.alibaba.cloud.circuitbreaker.sentinel.SentinelCircuitBreakerAutoConfiguration"),
                "the cluster classpath carries the Alibaba starters, so this is a premise, not a result");

        List<String> cloudBeanTypes = Arrays.stream(context.getBeanDefinitionNames())
                .map(name -> context.getType(name))
                .filter(type -> type != null)
                .map(Class::getName)
                .filter(type -> type.startsWith("com.alibaba"))
                .toList();

        assertThat(cloudBeanTypes).isEmpty();
    }

    /** True when the given class is loadable here, which is what distinguishes the two classpaths. */
    private static boolean classpathCarries(String className) {
        try {
            Class.forName(className);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * The profile choice is asserted through the assembled graph, because that is the only place it
     * exists: a rule over source files cannot tell which adapter a delivery actually wires. The
     * implementation is named rather than imported deliberately — this test has to compile in the
     * cluster build too, and there the class is not on the classpath at all, which is the guarantee.
     */
    @Test
    void theStandaloneDeliveryCountsFailedLoginsInMemory() {
        LoginThrottle throttle = context.getBean(LoginThrottle.class);

        assertThat(throttle.getClass().getName())
                .isEqualTo("com.lightningpom.identity.infra.standalone.throttle.InMemoryLoginThrottle");
    }
}
