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

import static com.lightningpom.core.pipeline.PipelineTemplateShare.Scope;
import static com.lightningpom.core.pipeline.PipelineTemplateShareStore.Direction;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTemplateShare;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** SQLite semantics for the owner-side share rows and the recipient-side approval/read column. */
class JdbcPipelineTemplateShareStoreTest {

    private static final Instant AT = Instant.parse("2026-11-29T10:00:00Z");

    @Test
    void shareRowsRoundTripAcrossBothSidesAndRespectTheCas(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("template-shares.db"))) {
            org.springframework.jdbc.core.JdbcTemplate jdbc = fixture.jdbc();
            PipelineTemplate template = template(jdbc, UUID.randomUUID());
            UUID owner = template.tenantId();
            UUID grantee = UUID.randomUUID();
            JdbcPipelineTemplateShareStore store = new JdbcPipelineTemplateShareStore(jdbc);

            PipelineTemplateShare share = new PipelineTemplateShare(
                    UUID.randomUUID(),
                    owner,
                    template.id(),
                    grantee,
                    Set.of(Scope.READ, Scope.INSTANTIATE),
                    true,
                    AT.plusSeconds(3600),
                    "owner",
                    null,
                    AT,
                    AT);
            store.create(share);
            assertEquals(1, store.countForTemplate(owner, template.id()));
            assertEquals(
                    share.id(),
                    store.findAcrossSides(owner, share.id()).orElseThrow().id());
            assertEquals(
                    share.id(),
                    store.findAcrossSides(grantee, share.id()).orElseThrow().id());
            assertEquals(
                    share.id(),
                    store.findReceived(grantee, share.id()).orElseThrow().id());
            assertTrue(store.findReceived(UUID.randomUUID(), share.id()).isEmpty());
            assertTrue(store.findVisibleForGrantee(grantee, template.id(), AT).isEmpty());
            assertThrows(PipelineConflictException.class, () -> store.create(share));

            assertTrue(store.approve(grantee, share.id(), "approver", AT.plusSeconds(1)));
            assertFalse(store.approve(grantee, share.id(), "approver", AT.plusSeconds(2)));
            PipelineTemplateShare approved = store.findVisibleForGrantee(grantee, template.id(), AT.plusSeconds(2))
                    .orElseThrow();
            assertTrue(approved.approved());
            assertEquals(Set.of(Scope.READ, Scope.INSTANTIATE), approved.scopes());

            assertEquals(1, store.shares(owner, Direction.OUTBOUND).size());
            assertEquals(0, store.shares(grantee, Direction.OUTBOUND).size());
            assertEquals(1, store.shares(grantee, Direction.INBOUND).size());
            assertEquals(0, store.shares(owner, Direction.INBOUND).size());

            assertTrue(store.revoke(grantee, share.id(), AT.plusSeconds(3)));
            assertFalse(store.revoke(owner, share.id(), AT.plusSeconds(4)));
            assertFalse(store.findAcrossSides(owner, share.id()).orElseThrow().enabled());
            assertTrue(store.findVisibleForGrantee(grantee, template.id(), AT.plusSeconds(4))
                    .isEmpty());
        }
    }

    @Test
    void anExpiredApprovedShareIsNotVisibleButStillListed(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("template-shares-expiry.db"))) {
            org.springframework.jdbc.core.JdbcTemplate jdbc = fixture.jdbc();
            PipelineTemplate template = template(jdbc, UUID.randomUUID());
            UUID grantee = UUID.randomUUID();
            JdbcPipelineTemplateShareStore store = new JdbcPipelineTemplateShareStore(jdbc);
            PipelineTemplateShare share = new PipelineTemplateShare(
                    UUID.randomUUID(),
                    template.tenantId(),
                    template.id(),
                    grantee,
                    Set.of(Scope.READ),
                    true,
                    AT.plusSeconds(60),
                    "owner",
                    null,
                    AT,
                    AT);
            store.create(share);
            assertTrue(store.approve(grantee, share.id(), "approver", AT));
            assertTrue(store.findVisibleForGrantee(grantee, template.id(), AT.plusSeconds(30))
                    .isPresent());
            assertTrue(store.findVisibleForGrantee(grantee, template.id(), AT.plusSeconds(61))
                    .isEmpty());
            assertEquals(1, store.shares(grantee, Direction.INBOUND).size());
            assertFalse(store.findAcrossSides(grantee, share.id()).orElseThrow().visibleAt(AT.plusSeconds(61)));
        }
    }

    private static PipelineTemplate template(org.springframework.jdbc.core.JdbcTemplate jdbc, UUID tenant) {
        PipelineTemplate template = new PipelineTemplate(
                UUID.randomUUID(),
                tenant,
                "shared-" + UUID.randomUUID().toString().substring(0, 8),
                "",
                1,
                List.of(new PipelineStageSnapshot(
                        "build",
                        PipelineStageKind.BUILD,
                        0,
                        1,
                        PipelineStageConfig.build(UUID.randomUUID()),
                        PipelineFailurePolicy.STOP_PIPELINE,
                        com.lightningpom.pipeline.core.pipeline.PipelineRunIf.ON_SUCCESS,
                        60,
                        true,
                        null,
                        List.of(),
                        PipelineStageOrchestration.empty())),
                "owner",
                "owner",
                AT,
                AT,
                null,
                new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null));
        new JdbcPipelineTemplateStore(jdbc).create(template);
        return template;
    }
}
