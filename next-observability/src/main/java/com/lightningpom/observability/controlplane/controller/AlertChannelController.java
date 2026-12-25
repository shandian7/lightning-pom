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
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.observability.core.usecase.CreateAlertChannelUseCase;
import com.lightningpom.observability.core.usecase.DeleteAlertChannelUseCase;
import com.lightningpom.observability.core.usecase.ListAlertChannelsUseCase;
import com.lightningpom.observability.core.usecase.TestAlertChannelUseCase;
import com.lightningpom.observability.core.usecase.UpdateAlertChannelUseCase;
import java.time.Clock;
import java.util.Locale;
import java.util.UUID;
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
 * The tenant's notification channels. Five routes: a channel is a credential, so a config change is a full
 * replacement; the answer never carries the sealed envelope or a decrypted field.
 */
@RestController
@RequestMapping("/api/v1/alert-channels")
public class AlertChannelController {

    private final CreateAlertChannelUseCase create;
    private final UpdateAlertChannelUseCase update;
    private final ListAlertChannelsUseCase list;
    private final DeleteAlertChannelUseCase delete;
    private final TestAlertChannelUseCase test;
    private final Clock clock;

    public AlertChannelController(
            CreateAlertChannelUseCase create,
            UpdateAlertChannelUseCase update,
            ListAlertChannelsUseCase list,
            DeleteAlertChannelUseCase delete,
            TestAlertChannelUseCase test,
            Clock clock) {
        this.create = create;
        this.update = update;
        this.list = list;
        this.delete = delete;
        this.test = test;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ChannelView create(@AuthenticationPrincipal Principal caller, @RequestBody ChannelBody body) {
        AlertChannel channel = create.create(
                caller,
                caller.tenant(),
                body.name(),
                config(body),
                body.enabled() == null || body.enabled(),
                clock.instant());
        return view(channel);
    }

    @GetMapping
    public PageResult<ChannelView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "q", required = false) String query) {
        return list.page(caller, caller.tenant(), query, PageRequest.of(current, size))
                .map(AlertChannelController::view);
    }

    @PutMapping("/{channelId}")
    public ChannelView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String channelId, @RequestBody ChannelBody body) {
        AlertChannel channel = update.update(
                caller,
                caller.tenant(),
                Uuids.alertChannel(channelId),
                body.name(),
                config(body),
                body.enabled() == null || body.enabled(),
                clock.instant());
        return view(channel);
    }

    @DeleteMapping("/{channelId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String channelId) {
        delete.delete(caller, caller.tenant(), Uuids.alertChannel(channelId), clock.instant());
    }

    @PostMapping("/{channelId}/test")
    public TestView test(@AuthenticationPrincipal Principal caller, @PathVariable String channelId) {
        AlertChannelSender.Delivery delivery =
                test.test(caller, caller.tenant(), Uuids.alertChannel(channelId), clock.instant());
        return new TestView(delivery.sent(), delivery.detail());
    }

    private static AlertChannelConfig config(ChannelBody body) {
        if (body == null || body.kind() == null || body.kind().isBlank()) {
            throw new IllegalArgumentException("a channel kind is required");
        }
        AlertChannelKind kind;
        try {
            kind = AlertChannelKind.valueOf(body.kind().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("a channel kind must be EMAIL or WEBHOOK");
        }
        return switch (kind) {
            case EMAIL -> {
                if (body.email() == null) {
                    throw new IllegalArgumentException("an email channel needs its config");
                }
                if (body.provider() != null && !body.provider().isBlank()) {
                    throw new IllegalArgumentException("an email channel has no provider");
                }
                EmailBody email = body.email();
                AlertChannelConfig.Security security =
                        email.security() == null || email.security().isBlank()
                                ? AlertChannelConfig.Security.STARTTLS
                                : AlertChannelConfig.Security.valueOf(
                                        email.security().trim().toUpperCase(Locale.ROOT));
                if (security == AlertChannelConfig.Security.NONE) {
                    // Cleartext SMTP sends the password and the alert body over the wire; a channel that names
                    // it is refused here rather than accepted with a warning nobody reads.
                    throw new IllegalArgumentException(
                            "an email channel must use STARTTLS or TLS; cleartext SMTP is refused");
                }
                yield new AlertChannelConfig.Email(
                        email.host(),
                        email.port() == null ? 587 : email.port(),
                        email.username(),
                        email.password(),
                        email.fromAddress(),
                        email.fromName(),
                        email.toAddress(),
                        security,
                        email.timeoutMillis() == null ? 10_000 : email.timeoutMillis());
            }
            case WEBHOOK -> {
                if (body.webhook() == null) {
                    throw new IllegalArgumentException("a webhook channel needs its config");
                }
                WebhookBody webhook = body.webhook();
                String providerText = webhook.provider() != null ? webhook.provider() : body.provider();
                AlertChannelProvider provider = providerText == null || providerText.isBlank()
                        ? AlertChannelProvider.GENERIC
                        : AlertChannelProvider.valueOf(providerText.trim().toUpperCase(Locale.ROOT));
                yield new AlertChannelConfig.Webhook(
                        webhook.url(),
                        provider,
                        webhook.signingSecret(),
                        webhook.timeoutMillis() == null ? 10_000 : webhook.timeoutMillis());
            }
        };
    }

    private static ChannelView view(AlertChannel channel) {
        return new ChannelView(
                channel.id(),
                channel.name(),
                channel.kind(),
                channel.provider(),
                channel.endpointHint(),
                channel.enabled(),
                channel.createdBy(),
                channel.createdAt().toEpochMilli(),
                channel.updatedBy(),
                channel.updatedAt().toEpochMilli());
    }

    public record ChannelBody(
            String name, String kind, String provider, Boolean enabled, EmailBody email, WebhookBody webhook) {}

    public record EmailBody(
            String host,
            Integer port,
            String username,
            String password,
            String fromAddress,
            String fromName,
            String toAddress,
            String security,
            Integer timeoutMillis) {}

    public record WebhookBody(String url, String provider, String signingSecret, Integer timeoutMillis) {}

    public record ChannelView(
            UUID id,
            String name,
            AlertChannelKind kind,
            AlertChannelProvider provider,
            String endpointHint,
            boolean enabled,
            String createdBy,
            long createdAtEpochMillis,
            String updatedBy,
            long updatedAtEpochMillis) {}

    public record TestView(boolean sent, String detail) {}
}
