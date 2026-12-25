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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.pipeline.PipelineGrant;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

/** SQLite semantics for the two mirror rows of a cross-tenant grant and their CAS-free updates. */
class JdbcPipelineGrantStoreTest {

    private static final Instant AT = Instant.parse("2026-11-29T10:00:00Z");

    @Test
    void mirrorRowsRoundTripAndTheFourListFiltersStayTenantScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("grants.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            JdbcPipelineGrantStore store =
                    new JdbcPipelineGrantStore(jdbc, com.lightningpom.platform.infra.jdbc.DatabaseVendor.SQLITE);
            UUID upstream = UUID.randomUUID();
            UUID downstream = UUID.randomUUID();
            UUID upDefinition = UUID.randomUUID();
            UUID downDefinition = UUID.randomUUID();
            UUID grantId = UUID.randomUUID();
            PipelineGrant outbound = grant(
                    grantId,
                    upstream,
                    PipelineGrant.Direction.OUTBOUND,
                    downstream,
                    upDefinition,
                    downDefinition,
                    Set.of(PipelineGrant.Scope.TRIGGER, PipelineGrant.Scope.READ_STATUS),
                    true,
                    null,
                    "owner",
                    null);
            PipelineGrant inbound = grant(
                    grantId,
                    downstream,
                    PipelineGrant.Direction.INBOUND,
                    upstream,
                    upDefinition,
                    downDefinition,
                    Set.of(PipelineGrant.Scope.TRIGGER),
                    true,
                    null,
                    "owner-d",
                    null);
            store.create(outbound);
            store.create(inbound);

            assertEquals(outbound, store.find(upstream, grantId).orElseThrow());
            assertTrue(store.find(UUID.randomUUID(), grantId).isEmpty());
            assertEquals(
                    grantId,
                    store.findByScope(
                                    downstream, PipelineGrant.Direction.INBOUND, upstream, upDefinition, downDefinition)
                            .orElseThrow()
                            .id());
            assertEquals(
                    grantId,
                    store.findByCounterparty(downstream, grantId).orElseThrow().id());
            assertEquals(
                    1, store.grants(upstream, null, null, PageRequest.of(1, 10)).total());
            assertEquals(
                    1,
                    store.grants(upstream, PipelineGrant.Direction.OUTBOUND, null, PageRequest.of(1, 10))
                            .total());
            assertEquals(
                    0,
                    store.grants(upstream, PipelineGrant.Direction.INBOUND, null, PageRequest.of(1, 10))
                            .total());
            assertEquals(
                    1,
                    store.grants(upstream, null, downstream, PageRequest.of(1, 10))
                            .total());
            assertEquals(
                    1,
                    store.grants(upstream, PipelineGrant.Direction.OUTBOUND, downstream, PageRequest.of(1, 10))
                            .total());

            assertThrows(
                    PipelineGrantInvalidException.class,
                    () -> store.create(grant(
                            UUID.randomUUID(),
                            upstream,
                            PipelineGrant.Direction.OUTBOUND,
                            downstream,
                            upDefinition,
                            downDefinition,
                            Set.of(PipelineGrant.Scope.TRIGGER),
                            true,
                            null,
                            "owner",
                            null)));
        }
    }

    @Test
    void approvingAndRevokingUpdateBothMirrorsAndUnknownRowsReturnFalse(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("grants-cas.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            JdbcPipelineGrantStore store =
                    new JdbcPipelineGrantStore(jdbc, com.lightningpom.platform.infra.jdbc.DatabaseVendor.SQLITE);
            UUID upstream = UUID.randomUUID();
            UUID downstream = UUID.randomUUID();
            UUID grantId = UUID.randomUUID();
            PipelineGrant outbound = grant(
                    grantId,
                    upstream,
                    PipelineGrant.Direction.OUTBOUND,
                    downstream,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    Set.of(PipelineGrant.Scope.TRIGGER),
                    true,
                    null,
                    "owner",
                    null);
            store.create(outbound);
            PipelineGrant approved = new PipelineGrant(
                    outbound.id(),
                    outbound.tenantId(),
                    outbound.direction(),
                    outbound.counterpartyTenantId(),
                    outbound.upstreamDefinitionId(),
                    outbound.downstreamDefinitionId(),
                    outbound.scopes(),
                    true,
                    null,
                    outbound.createdBy(),
                    "approver",
                    outbound.createdAt(),
                    AT.plusSeconds(1));
            assertTrue(store.update(approved));
            assertEquals("approver", store.find(upstream, grantId).orElseThrow().approvedBy());
            assertFalse(store.update(new PipelineGrant(
                    UUID.randomUUID(),
                    upstream,
                    PipelineGrant.Direction.OUTBOUND,
                    downstream,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    Set.of(PipelineGrant.Scope.TRIGGER),
                    true,
                    null,
                    "owner",
                    null,
                    AT,
                    AT)));
        }
    }

    @Test
    void aMalformedScopeDocumentIsUnreadableRatherThanSilentlyEmpty(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("grants-bad-json.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            UUID tenant = UUID.randomUUID();
            UUID id = UUID.randomUUID();
            jdbc.update(
                    "INSERT INTO pipeline_grant (tenant_id, id, direction, counterparty_tenant_id,"
                            + " upstream_definition_id, downstream_definition_id, scopes_json, enabled,"
                            + " expires_at_epoch_millis, created_by, approved_by, created_at_epoch_millis,"
                            + " updated_at_epoch_millis) VALUES (?, ?, 'OUTBOUND', ?, ?, ?, ?, 1, NULL, 'owner',"
                            + " NULL, ?, ?)",
                    tenant.toString(),
                    id.toString(),
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(),
                    "not-json",
                    AT.toEpochMilli(),
                    AT.toEpochMilli());
            JdbcPipelineGrantStore store =
                    new JdbcPipelineGrantStore(jdbc, com.lightningpom.platform.infra.jdbc.DatabaseVendor.SQLITE);
            assertThrows(PipelineGrantInvalidException.class, () -> store.find(tenant, id));
        }
    }

    private static PipelineGrant grant(
            UUID id,
            UUID tenant,
            PipelineGrant.Direction direction,
            UUID counterparty,
            UUID upstream,
            UUID downstream,
            Set<PipelineGrant.Scope> scopes,
            boolean enabled,
            Instant expiresAt,
            String createdBy,
            String approvedBy) {
        return new PipelineGrant(
                id,
                tenant,
                direction,
                counterparty,
                upstream,
                downstream,
                scopes,
                enabled,
                expiresAt,
                createdBy,
                approvedBy,
                AT,
                AT);
    }
}
