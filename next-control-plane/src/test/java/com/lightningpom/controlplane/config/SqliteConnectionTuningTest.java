package com.lightningpom.controlplane.config;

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
 * instead of rewriting the rollback journal, and a reader does not block the writer), and the busy handler is a
 * bounded wait so a lock held by another process is not an instant request failure.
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
        assertEquals(
                "1",
                activeValue(documents, cluster, "spring.datasource.hikari.maximum-pool-size"),
                "the pool ceiling is not profile conditioned; the cluster file overrides it to ten");

        for (PropertySource<?> document : documents("application-cluster.yml")) {
            assertNull(document.getProperty("spring.datasource.hikari.connection-init-sql"));
            assertNull(document.getProperty("spring.datasource.hikari.data-source-properties.busy_timeout"));
        }
    }

    /**
     * The distributed session store is a cluster-only concern. Its starter reaches the standalone build's test
     * classpath (so both Maven reactors compile the same cluster-delivery test sources), and the non-cluster
     * document excludes Boot's JDBC session auto-configuration, which is what keeps the delivered standalone
     * process on the container's own session. Named the way Boot reads it - a YAML list flattens to indexed
     * property keys - and asserted in both directions so a key that migrated into the base document (and would
     * therefore change what a standalone install does) is a red here rather than a runtime surprise.
     */
    @Test
    void theSessionStoreIsExcludedOnlyOutsideTheClusterProfile() throws IOException {
        List<PropertySource<?>> documents = documents("application.yml");

        assertEquals(
                "org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration",
                activeValue(documents, Set.of(), "spring.autoconfigure.exclude[0]"),
                "the non-cluster document no longer excludes the JDBC session auto-configuration, so a"
                        + " standalone start could pick up a distributed store the delivery does not ship");
        assertNull(
                activeValue(documents, Set.of("cluster"), "spring.autoconfigure.exclude[0]"),
                "a cluster start now excludes the JDBC session auto-configuration, which is the store this"
                        + " delivery exists to share");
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
