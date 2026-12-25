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
package com.lightningpom.pipeline.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.BuildHookStore;
import com.lightningpom.pipeline.core.build.BuildHookSignature;
import com.lightningpom.platform.controlplane.error.ErrorView;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The public door: what a caller without a session may learn, and what it may cause.
 *
 * <p>The refusals matter as much as the acceptance. A configuration that does not exist and one whose hook was
 * never set answer identically, so knocking cannot tell an outsider which doors are installed. A wrong
 * signature and a stale timestamp are both 401 with the same shape - the sender's operator gets a reason, the
 * guesser gets nothing. A valid delivery starts exactly one run and its audit actor is the door.
 */
class BuildHookReceiverControllerTest {

    /** No tenant row here; the port's default answers ACTIVE, which is what these cases need. */
    private static final com.lightningpom.core.identity.TenantStore ACTIVE_TENANTS =
            new com.lightningpom.core.identity.TenantStore() {
                @Override
                public void create(TenantId tenant, String displayName, java.time.Instant at) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public java.util.Optional<String> displayNameOf(TenantId tenant) {
                    return java.util.Optional.empty();
                }
            };

    private static final String SECRET = "0123456789abcdef";

    @Test
    void anUnknownConfigurationOrAMissingHookAnswersTheSameNotFound() {
        BuildRunControllerTest.World world = new BuildRunControllerTest.World();
        BuildHookReceiverController controller = controller(world, new Hooks());

        var unknown = controller.receive(UUID.randomUUID().toString(), "1", "sha256=00", null, "{}");
        assertEquals(404, unknown.getStatusCode().value());

        var noHook = controller.receive(world.configs.row.id().toString(), "1", "sha256=00", null, "{}");
        assertEquals(404, noHook.getStatusCode().value(), "a configuration without a door is not a different answer");
    }

    @Test
    void aSignatureThatDoesNotMatchTheSecretIsRefused() {
        BuildRunControllerTest.World world = new BuildRunControllerTest.World();
        Hooks hooks = new Hooks();
        hooks.put(world.configs.row.tenant(), world.configs.row.id());
        BuildHookReceiverController controller = controller(world, hooks);
        long at = Instant.now().getEpochSecond();
        String body = "{\"ref\":\"refs/heads/main\"}";

        var response = controller.receive(
                world.configs.row.id().toString(),
                Long.toString(at),
                BuildHookSignature.sign("another-secret-000", at, body),
                null,
                body);

        assertEquals(401, response.getStatusCode().value());
        assertEquals("BUILD_HOOK_REJECTED", ((ErrorView) response.getBody()).code());
        assertTrue(world.runs.rows.isEmpty(), "a refused delivery starts nothing");
    }

    @Test
    void aReplayOutsideTheWindowIsRefused() {
        BuildRunControllerTest.World world = new BuildRunControllerTest.World();
        Hooks hooks = new Hooks();
        hooks.put(world.configs.row.tenant(), world.configs.row.id());
        BuildHookReceiverController controller = controller(world, hooks);
        long stale = Instant.now().getEpochSecond() - BuildHookSignature.WINDOW_SECONDS - 5;

        var response = controller.receive(
                world.configs.row.id().toString(),
                Long.toString(stale),
                BuildHookSignature.sign(SECRET, stale, "{}"),
                null,
                "{}");

        assertEquals(401, response.getStatusCode().value());
        assertTrue(world.runs.rows.isEmpty());
    }

    /**
     * A paused tenant's anonymous door closes with it. The answer is the same 404 an unknown address gives,
     * so a caller cannot learn that a hook exists behind a suspended tenant.
     */
    @Test
    void aSuspendedTenantAnswersLikeAnUnknownAddress() {
        BuildRunControllerTest.World world = new BuildRunControllerTest.World();
        Hooks hooks = new Hooks();
        hooks.put(world.configs.row.tenant(), world.configs.row.id());
        BuildHookReceiverController controller = new BuildHookReceiverController(
                world.configs,
                hooks,
                new Cipher(),
                world.start,
                new com.lightningpom.core.identity.TenantStore() {
                    @Override
                    public void create(TenantId tenant, String displayName, java.time.Instant at) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public java.util.Optional<String> displayNameOf(TenantId tenant) {
                        return java.util.Optional.empty();
                    }

                    @Override
                    public com.lightningpom.core.identity.TenantStatus statusOf(TenantId tenant) {
                        return com.lightningpom.core.identity.TenantStatus.SUSPENDED;
                    }
                },
                Clock.systemUTC());
        long at = Instant.now().getEpochSecond();
        String body = "{}";

        var response = controller.receive(
                world.configs.row.id().toString(),
                Long.toString(at),
                BuildHookSignature.sign(SECRET, at, body),
                null,
                body);

        assertEquals(404, response.getStatusCode().value());
        assertTrue(world.runs.rows.isEmpty(), "a paused tenant's door starts nothing");
    }

    /**
     * The signature proves who sent the delivery, not that they sent it once. Inside the five-minute window
     * the same signed pair is still valid, so the ledger is what stops it from starting a second build.
     */
    @Test
    void theSameDeliveryPresentedTwiceStartsOneRun() {
        BuildRunControllerTest.World world = new BuildRunControllerTest.World();
        Hooks hooks = new Hooks();
        hooks.put(world.configs.row.tenant(), world.configs.row.id());
        BuildHookReceiverController controller = controller(world, hooks);
        long at = Instant.now().getEpochSecond();
        String body = "{\"ref\":\"refs/heads/main\"}";
        String signature = BuildHookSignature.sign(SECRET, at, body);

        var first = controller.receive(world.configs.row.id().toString(), Long.toString(at), signature, null, body);
        var second = controller.receive(world.configs.row.id().toString(), Long.toString(at), signature, null, body);

        assertEquals(202, first.getStatusCode().value());
        assertEquals(409, second.getStatusCode().value(), "the same delivery does not build twice");
        assertEquals("BUILD_HOOK_REPLAYED", ((ErrorView) second.getBody()).code());
        assertEquals(1, world.runs.rows.size(), "one delivery, one run");
    }

    /** A sender that names its own event is deduplicated by that name, not by the timestamp. */
    @Test
    void aNamedEventIsDeduplicatedEvenWhenTheTimestampMoves() {
        BuildRunControllerTest.World world = new BuildRunControllerTest.World();
        Hooks hooks = new Hooks();
        hooks.put(world.configs.row.tenant(), world.configs.row.id());
        BuildHookReceiverController controller = controller(world, hooks);
        long at = Instant.now().getEpochSecond();
        String body = "{}";
        String eventId = "delivery-7f3a";

        var first = controller.receive(
                world.configs.row.id().toString(),
                Long.toString(at),
                BuildHookSignature.sign(SECRET, at, body),
                eventId,
                body);
        // One second later, re-signed: a fresh signature over the same event.
        var second = controller.receive(
                world.configs.row.id().toString(),
                Long.toString(at + 1),
                BuildHookSignature.sign(SECRET, at + 1, body),
                eventId,
                body);

        assertEquals(202, first.getStatusCode().value());
        assertEquals(409, second.getStatusCode().value());
        assertEquals(1, world.runs.rows.size());
    }

    @Test
    void aValidDeliveryStartsOneRunAndTheChainNamesTheDoor() {
        BuildRunControllerTest.World world = new BuildRunControllerTest.World();
        Hooks hooks = new Hooks();
        hooks.put(world.configs.row.tenant(), world.configs.row.id());
        BuildHookReceiverController controller = controller(world, hooks);
        long at = Instant.now().getEpochSecond();
        String body = "{}";

        var response = controller.receive(
                world.configs.row.id().toString(),
                Long.toString(at),
                BuildHookSignature.sign(SECRET, at, body),
                null,
                body);

        assertEquals(202, response.getStatusCode().value());
        UUID runId = (UUID) ((BuildHookReceiverController.HookAccepted) response.getBody()).runId();
        assertNotNull(world.runs.find(world.configs.row.tenant(), runId).orElse(null), "the run is a row");
        assertEquals(1, world.audit.events.size());
        assertTrue(
                world.audit.events.getFirst().actor().startsWith("build-hook:"),
                "the actor is the door, not a user who was never there: "
                        + world.audit.events.getFirst().actor());
    }

    private static BuildHookReceiverController controller(BuildRunControllerTest.World world, Hooks hooks) {
        return new BuildHookReceiverController(
                world.configs, hooks, new Cipher(), world.start, ACTIVE_TENANTS, Clock.systemUTC());
    }

    /** The tenant's hooks: one row per configuration, sealed with a cipher the test also owns. */
    private static final class Hooks implements BuildHookStore {

        private final Map<UUID, BuildHook> rows = new HashMap<>();
        private final java.util.Set<String> claimed = new java.util.HashSet<>();

        void put(TenantId tenant, UUID configId) {
            rows.put(
                    configId,
                    new BuildHook(tenant, configId, new SealedSecret("sealed-hook", 1), Instant.now(), "owner-1"));
        }

        @Override
        public Optional<BuildHook> find(TenantId tenant, UUID configId) {
            return Optional.ofNullable(rows.get(configId));
        }

        @Override
        public void save(BuildHook hook) {
            rows.put(hook.configId(), hook);
        }

        @Override
        public boolean delete(TenantId tenant, UUID configId) {
            return rows.remove(configId) != null;
        }

        @Override
        public boolean reserveRequest(
                TenantId tenant,
                UUID configId,
                String idempotencyKey,
                long timestampSeconds,
                String bodySha256,
                Instant now) {
            return claimed.add(configId + ":" + idempotencyKey);
        }

        @Override
        public void releaseRequest(TenantId tenant, UUID configId, String idempotencyKey) {
            claimed.remove(configId + ":" + idempotencyKey);
        }

        @Override
        public int cleanupRequests(Instant before) {
            return 0;
        }
    }

    private static final class Cipher implements BuildHookCipher {

        @Override
        public SealedSecret seal(String secret) {
            return new SealedSecret("sealed-hook", 1);
        }

        @Override
        public String open(SealedSecret sealed) {
            return SECRET;
        }
    }
}
