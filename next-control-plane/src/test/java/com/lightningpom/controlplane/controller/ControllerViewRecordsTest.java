package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.lightningpom.core.script.ScriptKind;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * The view records the controllers hand to Jackson are their own contract: renaming or dropping a component
 * changes a JSON field without touching a route. These assertions keep the common ones non-empty and named, and
 * they run on both delivery paths (no standalone-only tag), so a bundle that only starts the edge still holds
 * the record shapes it serializes.
 */
class ControllerViewRecordsTest {

    private static final long AT = Instant.parse("2026-01-02T03:04:05Z").toEpochMilli();

    @Test
    void theAgentViewKeepsItsSerializedFields() {
        AgentController.AgentView view =
                new AgentController.AgentView("agent-1", "node-1", "SHA-256:abc", "1.2.3", AT, AT, null, true);

        assertEquals("agent-1", view.id());
        assertEquals("node-1", view.name());
        assertEquals("SHA-256:abc", view.publicKeyFingerprint());
        assertEquals("1.2.3", view.agentVersion());
        assertEquals(AT, view.enrolledAtEpochMillis());
        assertEquals(AT, view.lastSeenAtEpochMillis());
        assertEquals(null, view.revokedAtEpochMillis());
    }

    @Test
    void theAssetAndTerminalViewsKeepTheirSerializedFields() {
        AssetController.AssetView view = new AssetController.AssetView(
                "asset-1", "host-1", "127.0.0.1", 22, "root", "PASSWORD", "SHA256:fp", "note", AT, AT);
        assertEquals("asset-1", view.id());
        assertEquals("127.0.0.1", view.host());
        assertEquals(22, view.port());
        assertEquals("PASSWORD", view.authType());
        assertEquals("SHA256:fp", view.hostKeyFingerprint());
        assertEquals("note", view.remark());
        assertEquals(AT, view.createdAtEpochMillis());
        assertEquals(AT, view.updatedAtEpochMillis());

        AssetController.ProbeView probe = new AssetController.ProbeView("SHA256:fp", true);
        assertEquals("SHA256:fp", probe.hostKeyFingerprint());
        assertEquals(true, probe.pinnedNow());

        AssetController.TerminalTicketView ticket = new AssetController.TerminalTicketView("ticket", AT, "/ws");
        assertEquals("ticket", ticket.ticket());
        assertEquals(AT, ticket.expiresAtEpochMillis());
        assertEquals("/ws", ticket.wsPath());
    }

    @Test
    void theTransferViewKeepsItsSerializedFields() {
        TransferController.TransferView view = new TransferController.TransferView(
                "t-1", "PUSH", "COMPLETED", "digest", 10L, 9L, "sha", AT, AT, AT, "detail");
        assertEquals("t-1", view.transferId());
        assertEquals("PUSH", view.direction());
        assertEquals("COMPLETED", view.state());
        assertEquals("digest", view.pathDigest());
        assertEquals(10L, view.sizeBytes());
        assertEquals(9L, view.bytesTransferred());
        assertEquals("sha", view.sha256());
        assertEquals(AT, view.openedAtEpochMillis());
        assertEquals(AT, view.updatedAtEpochMillis());
        assertEquals(AT, view.progressAtEpochMillis());
        assertEquals("detail", view.detail());
    }

    @Test
    void theScriptViewKeepsItsSerializedFields() {
        ScriptController.ScriptView view = new ScriptController.ScriptView(
                "s-1",
                "name",
                "description",
                "echo",
                ScriptKind.SHELL,
                "--flag",
                AT,
                "owner",
                "Owner Name",
                AT,
                "editor",
                "Editor Name");
        assertEquals("s-1", view.id());
        assertEquals("name", view.name());
        assertEquals("description", view.description());
        assertEquals("echo", view.body());
        assertEquals(ScriptKind.SHELL, view.kind());
        assertEquals("--flag", view.defaultArgs());
        assertEquals(AT, view.createdAtEpochMillis());
        assertEquals("owner", view.createdBy());
        assertEquals("Owner Name", view.createdByName());
        assertEquals(AT, view.updatedAtEpochMillis());
        assertEquals("editor", view.updatedBy());
        assertEquals("Editor Name", view.updatedByName());
    }

    @Test
    void theDockerViewsKeepTheirSerializedFields() {
        DockerController.ContainerView container =
                new DockerController.ContainerView("c-1", "name", "image", "running", "Up");
        assertEquals("c-1", container.id());
        assertEquals("name", container.name());
        assertEquals("image", container.image());
        assertEquals("running", container.state());
        assertEquals("Up", container.status());

        DockerController.ImageView image = new DockerController.ImageView("i-1", List.of("repo:tag"), 42L, 7L);
        assertEquals("i-1", image.id());
        assertEquals(List.of("repo:tag"), image.repoTags());
        assertEquals(42L, image.sizeBytes());
        assertEquals(7L, image.createdEpochSeconds());

        DockerController.NetworkView network = new DockerController.NetworkView("n-1", "net", "bridge", "local");
        assertEquals("n-1", network.id());
        assertEquals("net", network.name());
        assertEquals("bridge", network.driver());
        assertEquals("local", network.scope());
    }

    @Test
    void theOidcBindingRefusesAMalformedOwner() {
        UserController.OidcBinding binding =
                new UserController.OidcBinding("00000000-0000-0000-0000-000000000001", "issuer");
        assertEquals("00000000-0000-0000-0000-000000000001", binding.userId());
        assertEquals("issuer", binding.issuer());

        IllegalArgumentException malformed = Assertions.assertThrows(
                IllegalArgumentException.class, () -> new UserController.OidcBinding("not-a-uuid", "issuer"));
        assertFalse(malformed.getMessage().contains("not-a-uuid"), "the refusal must not echo the input");
    }
}
