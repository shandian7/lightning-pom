package com.lightningpom.controlplane.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpConfirmationStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.DeleteServiceUseCase;
import com.lightningpom.core.usecase.DispatchCommandUseCase;
import com.lightningpom.core.usecase.OpenDockerExecUseCase;
import com.lightningpom.core.usecase.RestartServiceUseCase;
import com.lightningpom.core.usecase.RunPipelineUseCase;
import com.lightningpom.core.usecase.StartBuildReleaseUseCase;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import com.lightningpom.core.usecase.StartServiceUseCase;
import com.lightningpom.core.usecase.StopServiceUseCase;
import com.lightningpom.core.usecase.WriteAgentFileUseCase;
import com.lightningpom.protocol.CommandExecutionSpec;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class McpWriteToolRegistryTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final CredentialKeyring KEYRING =
            new CredentialKeyring(Map.of(1, "0123456789abcdef0123456789abcdef".getBytes()), 1);

    @Test
    void previewDoesNotWriteAndConfirmExecutes() {
        Fixture fixture = fixture();
        Map<String, Object> args = Map.of(
                "agentId", UUID.randomUUID().toString(),
                "argv", List.of("echo", "ok"),
                "confirm", false);

        McpProtocol.CallResult preview = fixture.registry().call("dispatch_command", caller(), "cursor", args);
        assertFalse(preview.isError());
        verify(fixture.dispatch(), never()).dispatch(any(), any(), any(), any(), any());
        Map<String, Object> previewBody = McpJson.read(preview.content().get(0).text(), Map.class);
        String summary = String.valueOf(previewBody.get("summary"));
        assertTrue(summary.contains("echo"), "the confirmation shows the argv it would run: " + summary);
        assertTrue(summary.contains("ok"), "the confirmation shows the argv it would run: " + summary);
        String token = tokenOf(preview);

        Map<String, Object> confirmed = new java.util.LinkedHashMap<>(args);
        confirmed.put("confirm", true);
        confirmed.put("confirmationToken", token);
        fixture.registry().call("dispatch_command", caller(), "cursor", confirmed);

        verify(fixture.dispatch()).dispatch(any(), any(), any(), any(), any());
        assertEquals(2, fixture.audit().events.size());
        AuditEvent event = fixture.audit().events.get(1);
        assertEquals("mcp.call", event.action());
        assertTrue(event.detail().contains("kind=write"));
        assertTrue(event.detail().contains("status=OK"));
        assertTrue(event.detail().contains("tool=dispatch_command"));
    }

    @Test
    void aWaitBudgetOutsideTheAgentRangeIsClampedAtTheDoor() {
        Fixture fixture = fixture();
        Map<String, Object> args = Map.of(
                "agentId",
                UUID.randomUUID().toString(),
                "argv",
                List.of("echo", "ok"),
                "timeoutMillis",
                9_000_000,
                "confirm",
                false);
        String token = tokenOf(fixture.registry().call("dispatch_command", caller(), "cursor", args));
        Map<String, Object> confirmed = new java.util.LinkedHashMap<>(args);
        confirmed.put("confirm", true);
        confirmed.put("confirmationToken", token);
        fixture.registry().call("dispatch_command", caller(), "cursor", confirmed);

        ArgumentCaptor<CommandExecutionSpec> captor = ArgumentCaptor.forClass(CommandExecutionSpec.class);
        verify(fixture.dispatch()).dispatch(any(), any(), any(), captor.capture(), any());
        assertEquals(60_000, captor.getValue().timeoutMillis(), "a huge wait is clamped to the agent's ceiling");

        Fixture low = fixture();
        Map<String, Object> negative = Map.of(
                "agentId",
                UUID.randomUUID().toString(),
                "argv",
                List.of("echo", "ok"),
                "timeoutMillis",
                -5,
                "confirm",
                false);
        String lowToken = tokenOf(low.registry().call("dispatch_command", caller(), "cursor", negative));
        Map<String, Object> lowConfirmed = new java.util.LinkedHashMap<>(negative);
        lowConfirmed.put("confirm", true);
        lowConfirmed.put("confirmationToken", lowToken);
        low.registry().call("dispatch_command", caller(), "cursor", lowConfirmed);

        ArgumentCaptor<CommandExecutionSpec> lowCaptor = ArgumentCaptor.forClass(CommandExecutionSpec.class);
        verify(low.dispatch()).dispatch(any(), any(), any(), lowCaptor.capture(), any());
        assertEquals(1_000, lowCaptor.getValue().timeoutMillis(), "a negative wait is clamped to the floor");
    }

    @Test
    void aConfirmWithoutItsTokenIsRefusedBeforeTheUseCase() {
        Fixture fixture = fixture();
        Map<String, Object> args = Map.of(
                "agentId", UUID.randomUUID().toString(),
                "argv", List.of("echo", "ok"),
                "confirm", true);
        Principal caller = caller();

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.registry().call("dispatch_command", caller, "cursor", args));
        verify(fixture.dispatch(), never()).dispatch(any(), any(), any(), any(), any());
    }

    @Test
    void aConfirmationTokenExecutesOnceAndThenRefuses() {
        Fixture fixture = fixture();
        when(fixture.confirmations().consume(any(), any())).thenReturn(true, false);
        Map<String, Object> args = Map.of("serviceId", UUID.randomUUID().toString(), "action", "STOP");
        String token = tokenOf(fixture.registry().call("service_action", caller(), "cursor", args));

        assertFalse(
                fixture.registry()
                        .call("service_action", caller(), "cursor", withConfirm(args, token))
                        .isError(),
                "the first presentation spends the token");
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.registry().call("service_action", caller(), "cursor", withConfirm(args, token)),
                "a token whose signature is still valid must not execute twice");
    }

    private static Map<String, Object> withConfirm(Map<String, Object> args, String token) {
        Map<String, Object> confirmed = new java.util.LinkedHashMap<>(args);
        confirmed.put("confirm", true);
        confirmed.put("confirmationToken", token);
        return confirmed;
    }

    @Test
    void destructiveToolsPreviewWithoutSettingTheKind() {
        Fixture fixture = fixture();
        McpProtocol.CallResult preview = fixture.registry()
                .call(
                        "service_action",
                        caller(),
                        "cursor",
                        Map.of("serviceId", UUID.randomUUID().toString(), "action", "STOP", "confirm", false));

        assertFalse(preview.isError());
        assertTrue(tokenOf(preview).startsWith(McpConfirmation.PREFIX));
        verify(fixture.stopService(), never()).stop(any(), any(), any(), any());
    }

    /**
     * The preview is what a human approves on, so the write tool has to show the shape of a file without
     * printing its body: the count, a bounded head, no verbatim content, and an environment that is masked
     * rather than echoed.
     */
    @Test
    void aFileWritePreviewShowsTheShapeAndNeverTheBodyOrEnvironment() {
        Fixture fixture = fixture();
        // A distinct head and tail: the assertion is that the tail never survives into a preview.
        String body = "A".repeat(250) + "B".repeat(250);
        Map<String, Object> args = new java.util.LinkedHashMap<>();
        args.put("agentId", UUID.randomUUID().toString());
        args.put("rootId", UUID.randomUUID().toString());
        args.put("path", "notes/runbook.md");
        args.put("content", body);
        args.put("environment", Map.of("TOKEN", "do-not-print-me"));
        args.put("confirm", false);

        McpProtocol.CallResult preview = fixture.registry().call("write_file", caller(), "cursor", args);

        assertFalse(preview.isError());
        verify(fixture.files(), never()).writeText(any(), any(), any(), any(), any(), any(), any());
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>)
                McpJson.read(preview.content().get(0).text(), Map.class).get("summary");
        @SuppressWarnings("unchecked")
        Map<String, Object> shown = (Map<String, Object>) summary.get("arguments");
        assertEquals(500, shown.get("contentChars"), "the preview carries the size, not the secret itself");
        String head = String.valueOf(shown.get("contentPreview"));
        assertTrue(head.endsWith("…"), "the preview marks its truncation");
        assertFalse(head.contains("B"), "the body's tail is not echoed in a preview: " + head);
        assertFalse(shown.containsKey("content"), "the body itself must never appear in a preview");
        assertEquals("***", shown.get("environment"), "an environment value is masked, not echoed");
    }

    private static String tokenOf(McpProtocol.CallResult result) {
        @SuppressWarnings("unchecked")
        Map<String, Object> body = McpJson.read(result.content().get(0).text(), Map.class);
        return String.valueOf(body.get("confirmationToken"));
    }

    private static Principal caller() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static Fixture fixture() {
        RecordingAudit audit = new RecordingAudit();
        DispatchCommandUseCase dispatch = mock(DispatchCommandUseCase.class);
        StopServiceUseCase stopService = mock(StopServiceUseCase.class);
        WriteAgentFileUseCase files = mock(WriteAgentFileUseCase.class);
        McpConfirmationStore confirmations = mock(McpConfirmationStore.class);
        when(confirmations.remember(any(), any(), any())).thenReturn(true);
        when(confirmations.consume(any(), any())).thenReturn(true);
        McpWriteToolRegistry registry = new McpWriteToolRegistry(
                dispatch,
                files,
                mock(RunPipelineUseCase.class),
                mock(StartBuildRunUseCase.class),
                mock(ChangeContainerStateUseCase.class),
                mock(OpenDockerExecUseCase.class),
                mock(StartServiceUseCase.class),
                stopService,
                mock(RestartServiceUseCase.class),
                mock(DeleteServiceUseCase.class),
                mock(StartBuildReleaseUseCase.class),
                KEYRING,
                confirmations,
                audit,
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
        return new Fixture(registry, dispatch, stopService, files, audit, confirmations);
    }

    private record Fixture(
            McpWriteToolRegistry registry,
            DispatchCommandUseCase dispatch,
            StopServiceUseCase stopService,
            WriteAgentFileUseCase files,
            RecordingAudit audit,
            McpConfirmationStore confirmations) {}

    private static final class RecordingAudit implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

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
