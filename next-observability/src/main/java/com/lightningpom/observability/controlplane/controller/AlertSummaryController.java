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

import com.lightningpom.core.security.Principal;
import com.lightningpom.observability.core.usecase.ReadAlertSummaryUseCase;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * One tenant's alert counts, in the same shape the console charts consume.
 *
 * <p>The bucket names are the wire vocabulary, not Java identifiers: {@code CRITICAL}, {@code WARNING} and
 * {@code INFO} are what the rules carry, and {@code PENDING}, {@code SENT} and {@code DEAD} are what the queue
 * carries. Naming the record components that way keeps the JSON contract and the generated TypeScript fields
 * identical; translating a lower-case Java name at the edge would have made a second spelling for the same
 * enum, which is exactly the drift the generated contract exists to catch.
 *
 * <p>The tenant is the session's own. The use case authorizes {@code READ_ALERTS} against it and both
 * aggregates filter on it, so this route cannot be turned into a cross-tenant count by a query parameter.
 */
@RestController
@RequestMapping("/api/v1/alerts")
public class AlertSummaryController {

    private final ReadAlertSummaryUseCase summary;

    public AlertSummaryController(ReadAlertSummaryUseCase summary) {
        this.summary = summary;
    }

    @GetMapping("/summary")
    public AlertSummaryView summary(@AuthenticationPrincipal Principal caller) {
        ReadAlertSummaryUseCase.AlertSummary counts = summary.summary(caller, caller.tenant());
        return new AlertSummaryView(
                new RuleSummaryView(
                        counts.rules().total(),
                        counts.rules().enabled(),
                        new SeverityBuckets(
                                counts.rules().bySeverity().critical(),
                                counts.rules().bySeverity().warning(),
                                counts.rules().bySeverity().info())),
                new DeliverySummaryView(
                        counts.deliveries().total(),
                        new StatusBuckets(
                                counts.deliveries().byStatus().pending(),
                                counts.deliveries().byStatus().sent(),
                                counts.deliveries().byStatus().dead())));
    }

    public record AlertSummaryView(RuleSummaryView rules, DeliverySummaryView deliveries) {}

    public record RuleSummaryView(int total, int enabled, SeverityBuckets bySeverity) {}

    /** The three rule severities, zero-filled by the store. */
    public record SeverityBuckets(int CRITICAL, int WARNING, int INFO) {}

    public record DeliverySummaryView(int total, StatusBuckets byStatus) {}

    /** The three delivery states, zero-filled by the store. */
    public record StatusBuckets(int PENDING, int SENT, int DEAD) {}
}
