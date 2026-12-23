package com.lightningpom.observability.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.observability.core.alert.AlertEvent;
import com.lightningpom.observability.core.alert.AlertEventState;
import com.lightningpom.observability.core.usecase.ListAlertEventsUseCase;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The alert transition log. Reads carry no secret and write nothing, so no audit row. */
@RestController
@RequestMapping("/api/v1/alert-events")
public class AlertEventController {

    private final ListAlertEventsUseCase list;

    public AlertEventController(ListAlertEventsUseCase list) {
        this.list = list;
    }

    @GetMapping
    public PageResult<AlertEventView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "ruleId", required = false) String ruleId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        UUID filter = ruleId == null || ruleId.isBlank() ? null : Uuids.alertRule(ruleId);
        return list.page(caller, caller.tenant(), filter, PageRequest.of(current, size))
                .map(AlertEventView::of);
    }

    /** The wire shape of a transition: the domain row with its instant as epoch millis. */
    public record AlertEventView(
            UUID id,
            TenantId tenant,
            UUID ruleId,
            String targetKey,
            AlertEventState state,
            String value,
            String threshold,
            boolean dataUntrusted,
            long evaluatedAtEpochMillis,
            String evaluatorInstance) {

        static AlertEventView of(AlertEvent event) {
            return new AlertEventView(
                    event.id(),
                    event.tenant(),
                    event.ruleId(),
                    event.targetKey(),
                    event.state(),
                    event.value(),
                    event.threshold(),
                    event.dataUntrusted(),
                    event.evaluatedAt().toEpochMilli(),
                    event.evaluatorInstance());
        }
    }
}
