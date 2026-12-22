package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentLabel;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.DeleteAgentLabelUseCase;
import com.lightningpom.core.usecase.ListAgentLabelsUseCase;
import com.lightningpom.core.usecase.SetAgentLabelUseCase;
import java.time.Clock;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Machine labels (M15-8): the fleet filter reads all of them, a machine card reads and edits its own.
 * Labels are inventory metadata, so writes sit with {@code MANAGE_AGENT_LABELS} (OWNER/OPERATOR) and reads
 * reuse {@code READ_AGENTS}.
 */
@RestController
@RequestMapping("/api/v1")
public class AgentLabelController {

    private final ListAgentLabelsUseCase list;
    private final SetAgentLabelUseCase set;
    private final DeleteAgentLabelUseCase remove;
    private final Clock clock;

    public AgentLabelController(
            ListAgentLabelsUseCase list, SetAgentLabelUseCase set, DeleteAgentLabelUseCase remove, Clock clock) {
        this.list = list;
        this.set = set;
        this.remove = remove;
        this.clock = clock;
    }

    @GetMapping("/agent-labels")
    public List<AgentLabelView> all(@AuthenticationPrincipal Principal caller) {
        return list.all(caller, caller.tenant()).stream()
                .map(AgentLabelView::of)
                .toList();
    }

    @GetMapping("/agents/{agentId}/labels")
    public List<AgentLabelView> labels(@AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        return list.of(caller, caller.tenant(), AgentId.parse(agentId)).stream()
                .map(AgentLabelView::of)
                .toList();
    }

    @PutMapping("/agents/{agentId}/labels/{key}")
    public AgentLabelView put(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String key,
            @RequestBody LabelBody body) {
        if (body == null || body.value() == null) {
            throw new IllegalArgumentException("a label needs a value");
        }
        AgentLabel label = set.set(caller, caller.tenant(), AgentId.parse(agentId), key, body.value(), clock.instant());
        return AgentLabelView.of(label);
    }

    @DeleteMapping("/agents/{agentId}/labels/{key}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @PathVariable String key) {
        remove.delete(caller, caller.tenant(), AgentId.parse(agentId), key);
        return ResponseEntity.noContent().build();
    }

    public record LabelBody(String value) {}

    public record AgentLabelView(String agentId, String key, String value, long updatedAtEpochMillis) {

        static AgentLabelView of(AgentLabel label) {
            return new AgentLabelView(
                    label.agentId().toString(),
                    label.key(),
                    label.value(),
                    label.updatedAt().toEpochMilli());
        }
    }
}
