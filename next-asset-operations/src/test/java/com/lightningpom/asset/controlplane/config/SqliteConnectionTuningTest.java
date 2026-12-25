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
package com.lightningpom.asset.controlplane.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * The standalone datasource's SQLite connection settings, read the way the application reads them.
 *
 * <p>These are deployment defaults that only exist as YAML: deleting a key does not fail to compile, it silently
 * changes what a fresh install does. WAL is what a single-writer SQLite deployment wants (a commit appends
 * instead of rewriting the rollback journal, and a reader does not block the writer), {@code synchronous=NORMAL}
 * is its documented companion (only checkpoints fsync, and a power loss can drop the latest commit but not
 * corrupt the database), and the busy handler is a bounded wait so a lock held by another process is not an
 * instant request failure.
 *
 * <p>Both keys are SQLite-only, and the base document is loaded by the cluster delivery too, so they live in a
 * second document activated by {@code on-profile: "!cluster"}. The profile expression is evaluated with Spring's
 * own {@link Profiles} class - the same one config data uses - instead of a hand-copied rule; a cluster start is
 * asserted to see neither key, because sending a WAL pragma to MySQL would be a connection that fails at startup.
 *
 * <p>The YAML is loaded through Spring Boot's own loader rather than searched as text, so a key moved under a
 * different parent or renamed is a red here rather than a match on a sibling comment.
 */
class SqliteConnectionTuningTest {

    @Test
    void theStandaloneDeliveryStartsWithWalAndABoundedBusyHandler() throws IOException {
        List<PropertySource<?>> documents = documents("application.yml");
        Set<String> standalone = Set.of();

        assertEquals(
                "1",
                activeValue(documents, standalone, "spring.datasource.hikari.maximum-pool-size"),
                "WAL is not a licence for a second writer; the pool must stay at one connection");
        assertEquals(
                "PRAGMA journal_mode = WAL",
                activeValue(documents, standalone, "spring.datasource.hikari.connection-init-sql"),
                "the single-writer standalone connection no longer starts in WAL mode");
        assertEquals(
                "${LIGHTNINGPOM_DB_BUSY_TIMEOUT_MILLIS:5000}",
                activeValue(documents, standalone, "spring.datasource.hikari.data-source-properties.busy_timeout"),
                "the busy handler is back to the driver default, or lost its environment override");
        assertEquals(
                "NORMAL",
                activeValue(documents, standalone, "spring.datasource.hikari.data-source-properties.synchronous"),
                "WAL lost its synchronous=NORMAL companion and is paying an fsync per commit under FULL");
    }

    @Test
    void aClusterStartNeverSeesTheSqliteConnectionSettings() throws IOException {
        List<PropertySource<?>> documents = documents("application.yml");
        Set<String> cluster = Set.of("cluster");

        assertNull(
                activeValue(documents, cluster, "spring.datasource.hikari.connection-init-sql"),
                "the SQLite WAL pragma would be sent to MySQL as its connection init statement");
        assertNull(
                activeValue(documents, cluster, "spring.datasource.hikari.data-source-properties.busy_timeout"),
                "the SQLite driver property has no meaning to Connector/J and must not be inherited");
        assertNull(
                activeValue(documents, cluster, "spring.datasource.hikari.data-source-properties.synchronous"),
                "the SQLite driver property has no meaning to Connector/J and must not be inherited");
        assertEquals(
                "1",
                activeValue(documents, cluster, "spring.datasource.hikari.maximum-pool-size"),
                "the pool ceiling is not profile conditioned; the cluster file overrides it to ten");

        for (PropertySource<?> document : documents("application-cluster.yml")) {
            assertNull(document.getProperty("spring.datasource.hikari.connection-init-sql"));
            assertNull(document.getProperty("spring.datasource.hikari.data-source-properties.busy_timeout"));
            assertNull(document.getProperty("spring.datasource.hikari.data-source-properties.synchronous"));
        }
    }

    /**
     * The shared session store is not a cluster-only concern any more. The split made every delivery one of
     * eight processes, so a request routed off the instance that signed the operator in has to find the session;
     * excluding the auto-configuration outside the cluster profile left standalone with a container session
     * nobody else could read. What stays out of both profiles is Boot's own schema initializer - Flyway owns
     * the tables ({@code V45} on SQLite and MySQL, the PostgreSQL baseline), and the initializer would run as
     * the runtime account whose DDL grant the deployment deliberately withholds.
     */
    @Test
    void theSharedSessionStoreIsWiredInBothProfilesAndNeverSelfInitializes() throws IOException {
        List<PropertySource<?>> documents = documents("application.yml");

        for (Set<String> profiles : List.<Set<String>>of(Set.of(), Set.of("cluster"))) {
            assertNull(
                    activeValue(documents, profiles, "spring.autoconfigure.exclude[0]"),
                    "a session store exclusion is back, so a request routed off the signing instance finds no"
                            + " session - the split made that a standalone problem too");
            assertEquals(
                    "never",
                    activeValue(documents, profiles, "spring.session.jdbc.initialize-schema"),
                    "Boot's initializer would create the session tables as the runtime account, whose DDL grant"
                            + " db/deploy/mysql-privileges.sql withholds; Flyway owns them");
        }
    }

    /** The value the application would resolve for one active-profile set, from the shipped documents. */
    private static String activeValue(List<PropertySource<?>> documents, Set<String> activeProfiles, String key) {
        for (PropertySource<?> document : documents) {
            Object condition = document.getProperty("spring.config.activate.on-profile");
            if (condition != null && !Profiles.of(String.valueOf(condition)).matches(activeProfiles::contains)) {
                continue;
            }
            Object value = document.getProperty(key);
            if (value != null) {
                return String.valueOf(value);
            }
        }
        return null;
    }

    private static List<PropertySource<?>> documents(String file) throws IOException {
        List<PropertySource<?>> documents = new YamlPropertySourceLoader().load(file, new ClassPathResource(file));
        assertFalse(documents.isEmpty(), file + " carries no property source");
        return documents;
    }
}
