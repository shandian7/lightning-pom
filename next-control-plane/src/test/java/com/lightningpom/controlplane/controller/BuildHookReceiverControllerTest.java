package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.error.ErrorView;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildHook;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.BuildHookSignature;
import com.lightningpom.core.build.BuildHookStore;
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

    private static final String SECRET = "0123456789abcdef";

    @Test
    void anUnknownConfigurationOrAMissingHookAnswersTheSameNotFound() {
        BuildRunControllerTest.World world = new BuildRunControllerTest.World();
        BuildHookReceiverController controller = controller(world, new Hooks());

        var unknown = controller.receive(UUID.randomUUID().toString(), "1", "sha256=00", "{}");
        assertEquals(404, unknown.getStatusCode().value());

        var noHook = controller.receive(world.configs.row.id().toString(), "1", "sha256=00", "{}");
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
                "{}");

        assertEquals(401, response.getStatusCode().value());
        assertTrue(world.runs.rows.isEmpty());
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
                world.configs.row.id().toString(), Long.toString(at), BuildHookSignature.sign(SECRET, at, body), body);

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
        return new BuildHookReceiverController(world.configs, hooks, new Cipher(), world.start, Clock.systemUTC());
    }

    /** The tenant's hooks: one row per configuration, sealed with a cipher the test also owns. */
    private static final class Hooks implements BuildHookStore {

        private final Map<UUID, BuildHook> rows = new HashMap<>();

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
