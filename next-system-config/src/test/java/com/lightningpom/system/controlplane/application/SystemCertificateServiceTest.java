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
package com.lightningpom.system.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.system.SystemCertificate;
import com.lightningpom.core.system.SystemCertificateStore;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.system.core.system.SystemCertificateKey;
import com.lightningpom.system.core.usecase.RecordingAudit;
import com.lightningpom.system.infra.jdbc.system.JdbcSystemCertificateStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class SystemCertificateServiceTest {

    private static final String CERTIFICATE =
            "-----BEGIN CERTIFICATE-----\nMIIC6DCCAdCgAwIBAgIUQ4BGaMRPew78s3DR5K0OujjompEwDQYJKoZIhvcNAQEL\nBQAwFDESMBAGA1UEAwwJanBvbS10ZXN0MB4XDTI2MTExNjE2MjI1OVoXDTM2MTEx\nMzE2MjI1OVowFDESMBAGA1UEAwwJanBvbS10ZXN0MIIBIjANBgkqhkiG9w0BAQEF\nAAOCAQ8AMIIBCgKCAQEAvCNzlkOlKS+UmK8kDv+uGWyGh6DwbxOYviLQq1ttCYkl\ncBrNag+PSwLS0TLge5h4+ZCKxEDWkjGelajNreDLj5lp3zIp2wC/u3M/48rdthjj\n9iZR4zG/mqOiuzoJV4WPKs+Tk5vBgx9/VakheV2/ZoawZRbTtImHH8p9zVqsGhTv\npFoj298yNBqz/+pf1SfEg9XPSBVRmElYLl7uA9gQaJlrrXKSatMOUt5xJeSaPsG6\nyYwvx8Xr9KwuwRFiUsbxqgU4Rhr73o45m4JnQ2emVxOd4Ot/AncDmMZOvlZ2K7Uu\nfSXVIb5T93/87xGRA83SsT3TJJcwjTnAgcQWjdLlVwIDAQABozIwMDAdBgNVHQ4E\nFgQUzB53MLesxTuY6smjAvWD2l/3SBUwDwYDVR0TAQH/BAUwAwEB/zANBgkqhkiG\n9w0BAQsFAAOCAQEAUT5Aev0665R9yyS9BPQ4HtAWWToNCRRUsXp++5TF3E/c+sY1\nG7PJs4T/3qWLcoJe2XPLkMOGsRFOHKeu/tfAFYkrvhNaZOuhV1pRn6WKCrMgzC7l\nPnIYB/MQIlFxB/I8yD5KF9Bj8YMmzcjgDZZrROFQuMxCPLiDrL8HofTMjnvRs8gq\n5BjPEuY+1Xjwmom48JIpD4ETT1odtr/OcKr4WoDkCmPDSvunO4iCC51o+AcQpoDh\nx5qwMY0FMoLumYEkDwhF1JOGi2A3dC4ensUfO1kO5Fikd3TSYsksv3LAq7xKqjqH\nQyrBdLrKkUy7+Q56WmRuTiTyTpTUM/mpdSr3qA==\n-----END CERTIFICATE-----";
    private static final String PRIVATE_KEY =
            "-----BEGIN PRIVATE KEY-----\nMIIEvgIBADANBgkqhkiG9w0BAQEFAASCBKgwggSkAgEAAoIBAQC8I3OWQ6UpL5SY\nryQO/64ZbIaHoPBvE5i+ItCrW20JiSVwGs1qD49LAtLRMuB7mHj5kIrEQNaSMZ6V\nqM2t4MuPmWnfMinbAL+7cz/jyt22GOP2JlHjMb+ao6K7OglXhY8qz5OTm8GDH39V\nqSF5Xb9mhrBlFtO0iYcfyn3NWqwaFO+kWiPb3zI0GrP/6l/VJ8SD1c9IFVGYSVgu\nXu4D2BBomWutcpJq0w5S3nEl5Jo+wbrJjC/Hxev0rC7BEWJSxvGqBThGGvvejjmb\ngmdDZ6ZXE53g638CdwOYxk6+VnYrtS59JdUhvlP3f/zvEZEDzdKxPdMklzCNOcCB\nxBaN0uVXAgMBAAECggEAW7vheSwklO9pQgVrzJBogGcFNY6IjXB9sn/hRRxADz06\n7u1yqTtLACUxS+XFxR30JqOOteBzfzcIfyqelyCbwLnqAHVCKVG1Kx4n0dcxwb9j\nL7tBhEjWhv0wtJ+4vF8YDqTF7Vwtv9SUzty3wKiwUbpsue2mbkn8g8jFDGMgtVoV\n+1SrvgUISDkkcXqkFCAV94s1DM/2MdDUINUkp8Oc4oHhRvtGkKWfTfVFw/RA69mm\nfCkaEvs3iOvi6R54d0p3TrN09yRHY/Dz3NpcmuCO92vrK3gnBCsz9BSU2YeU+g6C\n/i+zvSkBQYTIuml710CsgfIOkbi7KGL57XrTUZSZMQKBgQD7bqZVODqMu5FNVub8\nLjn9PhcFY9WH5k9WvI3BXvomKgv2DKPXG2/kvsyX/7Wi1lNdVkGaa4iK6B+BRl1b\n/kZw86lIoOCTeJiRL33kwKuRPmCPIUPn19leyqlpeS4nvL1D4Vog5x1q3U7C2nHv\n2lmRD90TbHZXAOcERq1nFYlzjwKBgQC/jnAchOv332fuwCg4eSSjiYLcD50y/TPC\nYfPeBa5MgnMvK5D134Ius3H6Rh/NVwasK6p59gu0gmA3atBXAWTFYCTOJUEVvomU\nWOaj4C1CQZLnVo9uwUxFuaPKMv4RIlhCcEHGT8GeAi6lMIqGnV1xNE7bChjhKnj2\nZ6xcjM3tuQKBgQDeWv6SgwWUjBR2FxJzltYF1bE6PQ4L/2vOwzWB+2Kx+aFWWdtT\nUppj6zC4g5W4il5zPuMJk2vPnHSwOPA7eOYG4hWle1DgWlhinWNyt8mCy21NZxfM\noyFDKWslMdvVnJ6st1CjpIBpj4ol3FXCzpFDLopOsS7+xneHWpHjhjJmlQKBgA/c\nCSgzUR4anw5DVpEmZoQrtGvn1woLsKddWMV/DulCu6qiHsRclviq3rrr52Im3GSQ\n0PJ8DogJa1HrRAiQEvnMdf+jUfos5lMj8SSMQPMFXtZMcl+nHVuAfTEWe7aLc2c8\nyBVVMSCV6aq/lBiFGuFuhUDZWyn5TD6KYtjex4XxAoGBAKvxoUEmxtv95Yibxgv/\nqPC0hdrGukwmaw7m2AtarPfZUQxPrJWwATFv2trcWO5qpcD0e9OEX8UGK2rFOtQ/\nfBb0xhWt8p2wi1bQn2KRwKPS/T/WFFUwCqo+oc1W2Tl39msqW2wYV5MMfXp1d7jS\nfrUAitJpYzG5ofIpVdX4bfsb\n-----END PRIVATE KEY-----";

    @TempDir
    Path dir;

    @AfterEach
    void clear() {
        PermissionContext.clear();
    }

    @Test
    void aCertificateIsParsedSealedListedAndDeleted() {
        SystemCertificateService service = service(new SystemCertificateKey(new byte[32]));
        admin(true);

        SystemCertificateService.CertificateView created =
                service.create("admin", "tls", "TLS", CERTIFICATE, PRIVATE_KEY, Instant.now());

        assertEquals("tls", created.name());
        assertEquals(SystemCertificate.Expiry.VALID, created.expiry());
        assertTrue(created.certificatePem().contains("BEGIN CERTIFICATE"));
        assertEquals(1, service.list(Instant.now()).size());

        service.delete("admin", created.id(), Instant.now());
        assertTrue(service.list(Instant.now()).isEmpty());
    }

    @Test
    void anotherKeyIsTheOnlyKeyThatOpensTheRow() {
        SystemCertificateService service = service(new SystemCertificateKey(new byte[32]));
        admin(true);
        service.create("admin", "tls", "TLS", CERTIFICATE, PRIVATE_KEY, Instant.now());

        byte[] other = new byte[32];
        other[0] = 1;
        SystemCertificateService wrong = service(new SystemCertificateKey(other));

        assertThrows(IllegalStateException.class, () -> wrong.list(Instant.now()));
    }

    @Test
    void aMismatchedKeyAndANonAdminAreRefused() {
        SystemCertificateService service = service(new SystemCertificateKey(new byte[32]));
        admin(true);

        assertThrows(
                IllegalArgumentException.class,
                () -> service.create("admin", "tls", "TLS", CERTIFICATE, "not-a-key", Instant.now()));

        admin(false);
        assertThrows(AuthorizationException.class, () -> service.list(Instant.now()));
    }

    private SystemCertificateService service(SystemCertificateKey key) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("certs.db"));
        new FlywayMigrator(dataSource);
        SystemCertificateStore store = new JdbcSystemCertificateStore(new JdbcTemplate(dataSource));
        return new SystemCertificateService(store, key, new RecordingAudit(), new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                return work.get();
            }
        });
    }

    private static void admin(boolean platformAdmin) {
        PermissionContext.set(new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), platformAdmin, List.of()));
    }

    private static final class RecordingAudit implements AuditRecorder {
        @Override
        public void append(AuditEvent event) {}

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
