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
package com.lightningpom.observability.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.observability.core.alert.AlertPredicates.Candidate;
import com.lightningpom.observability.core.alert.AlertRule;
import com.lightningpom.observability.core.alert.AlertRuleOwners;
import com.lightningpom.observability.core.alert.AlertRuleParams;
import com.lightningpom.observability.core.alert.AlertRulePreview;
import com.lightningpom.observability.core.alert.AlertRuleType;
import com.lightningpom.observability.core.alert.AlertSeverity;
import com.lightningpom.observability.core.usecase.CreateAlertRuleUseCase;
import com.lightningpom.observability.core.usecase.DeleteAlertRuleUseCase;
import com.lightningpom.observability.core.usecase.ListAlertRulesUseCase;
import com.lightningpom.observability.core.usecase.PreviewAlertRuleUseCase;
import com.lightningpom.observability.core.usecase.SilenceAlertRuleUseCase;
import com.lightningpom.observability.core.usecase.UpdateAlertRuleUseCase;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The tenant's alert rules. Five routes in this slice; the dry-run preview arrives with the shared predicate
 * core in the evaluator slice, so this controller never grows a second evaluation path.
 */
@RestController
@RequestMapping("/api/v1/alert-rules")
public class AlertRuleController {

    private final CreateAlertRuleUseCase create;
    private final UpdateAlertRuleUseCase update;
    private final ListAlertRulesUseCase list;
    private final DeleteAlertRuleUseCase delete;
    private final SilenceAlertRuleUseCase silence;
    private final PreviewAlertRuleUseCase preview;
    private final Clock clock;

    public AlertRuleController(
            CreateAlertRuleUseCase create,
            UpdateAlertRuleUseCase update,
            ListAlertRulesUseCase list,
            DeleteAlertRuleUseCase delete,
            SilenceAlertRuleUseCase silence,
            PreviewAlertRuleUseCase preview,
            Clock clock) {
        this.create = create;
        this.update = update;
        this.list = list;
        this.delete = delete;
        this.silence = silence;
        this.preview = preview;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RuleView create(@AuthenticationPrincipal Principal caller, @RequestBody RuleBody body) {
        AlertRule rule = create.create(
                caller,
                caller.tenant(),
                body.name(),
                severity(body.severity()),
                body.enabled() == null || body.enabled(),
                body.notifyOnResolve() == null || body.notifyOnResolve(),
                input(body),
                clock.instant());
        return view(rule);
    }

    @GetMapping
    public PageResult<RuleView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return list.page(caller, caller.tenant(), PageRequest.of(current, size)).map(AlertRuleController::view);
    }

    @PutMapping("/{ruleId}")
    public RuleView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String ruleId, @RequestBody RuleBody body) {
        AlertRule rule = update.update(
                caller,
                caller.tenant(),
                Uuids.alertRule(ruleId),
                body.name(),
                severity(body.severity()),
                body.enabled() == null || body.enabled(),
                body.notifyOnResolve() == null || body.notifyOnResolve(),
                input(body),
                clock.instant());
        return view(rule);
    }

    @DeleteMapping("/{ruleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String ruleId) {
        delete.delete(caller, caller.tenant(), Uuids.alertRule(ruleId), clock.instant());
    }

    @PostMapping("/{ruleId}/preview")
    public PreviewView preview(@AuthenticationPrincipal Principal caller, @PathVariable String ruleId) {
        AlertRulePreview result = preview.preview(caller, caller.tenant(), Uuids.alertRule(ruleId), clock.instant());
        return new PreviewView(
                result.ruleId(), result.evaluatedAt().toEpochMilli(), result.complete(), result.candidates());
    }

    @PostMapping("/{ruleId}/silence")
    public RuleView silence(
            @AuthenticationPrincipal Principal caller, @PathVariable String ruleId, @RequestBody SilenceBody body) {
        Instant until = body == null || body.silentUntilEpochMillis() == null
                ? null
                : Instant.ofEpochMilli(body.silentUntilEpochMillis());
        return view(silence.silence(caller, caller.tenant(), Uuids.alertRule(ruleId), until, clock.instant()));
    }

    private static AlertRuleOwners.Values input(RuleBody body) {
        AlertRuleParams params = params(body.type(), body.params());
        return new AlertRuleOwners.Values(
                params,
                body.repeatMinutes() == null ? 60 : body.repeatMinutes(),
                body.resolveAfterClean() == null ? 2 : body.resolveAfterClean(),
                uuids(body.ownerUserIds(), Uuids::user),
                uuids(body.channelIds(), Uuids::alertChannel));
    }

    private static AlertRuleParams params(String typeText, ParamsBody params) {
        if (typeText == null || typeText.isBlank()) {
            throw new IllegalArgumentException("a rule type is required");
        }
        AlertRuleType type;
        try {
            type = AlertRuleType.valueOf(typeText.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("a rule type is not one this build knows");
        }
        if (params == null) {
            throw new IllegalArgumentException("a rule needs its parameters");
        }
        return switch (type) {
            case AGENT_STALE -> new AlertRuleParams.AgentStale(required(params.staleMinutes(), "staleMinutes"));
            case TRANSFER_STALLED ->
                new AlertRuleParams.TransferStalled(required(params.stalledMinutes(), "stalledMinutes"));
            case TRANSFER_FAILED ->
                new AlertRuleParams.TransferFailed(required(params.windowMinutes(), "windowMinutes"));
            case BUILD_FAILED ->
                new AlertRuleParams.BuildFailed(
                        required(params.windowMinutes(), "windowMinutes"), required(params.failures(), "failures"));
            case RELEASE_FAILED_OR_PARTIAL ->
                new AlertRuleParams.ReleaseFailed(required(params.windowMinutes(), "windowMinutes"));
            case AGENT_RESOURCE ->
                new AlertRuleParams.AgentResource(
                        required(params.cpuPercent(), "cpuPercent"),
                        required(params.memoryPercent(), "memoryPercent"),
                        required(params.diskPercent(), "diskPercent"),
                        required(params.load1(), "load1"));
            case SERVICE_FAILED -> new AlertRuleParams.ServiceFailed();
            case SERVICE_UNHEALTHY -> new AlertRuleParams.ServiceUnhealthy();
        };
    }

    private static int required(Integer value, String field) {
        if (value == null) {
            throw new IllegalArgumentException(field + " is required for this rule type");
        }
        return value;
    }

    private static AlertSeverity severity(String text) {
        if (text == null || text.isBlank()) {
            return AlertSeverity.WARNING;
        }
        return AlertSeverity.valueOf(text.trim().toUpperCase(Locale.ROOT));
    }

    private static List<UUID> uuids(List<String> values, Function<String, UUID> parse) {
        if (values == null) {
            return List.of();
        }
        return values.stream().map(parse).toList();
    }

    private static RuleView view(AlertRule rule) {
        return new RuleView(
                rule.id(),
                rule.name(),
                rule.type(),
                rule.severity(),
                rule.enabled(),
                rule.params(),
                rule.repeatMinutes(),
                rule.resolveAfterClean(),
                rule.notifyOnResolve(),
                ViewTimes.epochMilli(rule.silentUntil()),
                rule.ownerIds(),
                rule.channelIds(),
                rule.createdBy(),
                rule.createdAt().toEpochMilli(),
                rule.updatedBy(),
                rule.updatedAt().toEpochMilli());
    }

    public record RuleBody(
            String name,
            String type,
            String severity,
            Boolean enabled,
            ParamsBody params,
            Integer repeatMinutes,
            Integer resolveAfterClean,
            Boolean notifyOnResolve,
            List<String> ownerUserIds,
            List<String> channelIds) {}

    public record ParamsBody(
            Integer staleMinutes,
            Integer stalledMinutes,
            Integer windowMinutes,
            Integer failures,
            Integer cpuPercent,
            Integer memoryPercent,
            Integer diskPercent,
            Integer load1) {}

    public record SilenceBody(Long silentUntilEpochMillis) {}

    /** The dry-run answer: the shared predicate core's verdict with its instant as epoch millis. */
    public record PreviewView(UUID ruleId, long evaluatedAtEpochMillis, boolean complete, List<Candidate> candidates) {}
}
