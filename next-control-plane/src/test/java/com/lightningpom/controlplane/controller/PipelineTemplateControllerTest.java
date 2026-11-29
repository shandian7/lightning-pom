package com.lightningpom.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineDefinition;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineTemplatePortability;
import com.lightningpom.core.pipeline.PipelineTemplatePortability.Binding;
import com.lightningpom.core.pipeline.PipelineTemplatePortability.ResourceType;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.ManagePipelineTemplateSharesUseCase;
import com.lightningpom.core.usecase.ManagePipelineTemplatesUseCase;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

@ExtendWith(MockitoExtension.class)
class PipelineTemplateControllerTest {

    @Mock
    private ManagePipelineTemplatesUseCase templates;

    @Mock
    private ManagePipelineTemplateSharesUseCase shares;

    @Test
    void sharedInstantiationFallsBackToTheApprovedShareAndMapsBindings() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        Principal caller = new Principal("owner", tenant, Set.of(Role.OWNER));
        UUID templateId = UUID.randomUUID();
        UUID buildId = UUID.randomUUID();
        UUID definitionId = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-29T10:00:00Z");
        when(templates.instantiate(
                        eq(caller), eq(tenant), eq(templateId), eq("copy"), isNull(), eq(true), eq(Map.of()), any()))
                .thenThrow(new PipelineNotFoundException("not mine"));
        PipelineDefinition created = mock(PipelineDefinition.class);
        when(created.id()).thenReturn(definitionId);
        when(shares.instantiateForTemplate(
                        eq(caller),
                        eq(tenant),
                        eq(templateId),
                        eq("copy"),
                        isNull(),
                        eq(true),
                        any(),
                        eq(Map.of()),
                        any()))
                .thenReturn(created);
        PipelineTemplateController controller =
                new PipelineTemplateController(templates, shares, Clock.fixed(now, ZoneOffset.UTC));

        ResponseEntity<PipelineTemplateController.PipelineDefinitionReference> response = controller.instantiate(
                caller,
                templateId.toString(),
                new PipelineTemplateController.InstantiatePipelineTemplate(
                        "copy",
                        null,
                        true,
                        List.of(new PipelineTemplateController.ResourceBindingPayload(
                                PipelineTemplatePortability.resource("build", "buildConfigId"),
                                ResourceType.BUILD_CONFIG,
                                buildId.toString())),
                        Map.of()));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals(definitionId, response.getBody().id());
        ArgumentCaptor<List<Binding>> bindings = ArgumentCaptor.forClass(List.class);
        verify(shares)
                .instantiateForTemplate(
                        eq(caller),
                        eq(tenant),
                        eq(templateId),
                        eq("copy"),
                        isNull(),
                        eq(true),
                        bindings.capture(),
                        eq(Map.of()),
                        eq(now));
        assertEquals(
                List.of(new Binding(
                        PipelineTemplatePortability.resource("build", "buildConfigId"),
                        ResourceType.BUILD_CONFIG,
                        buildId)),
                bindings.getValue());
    }
}
