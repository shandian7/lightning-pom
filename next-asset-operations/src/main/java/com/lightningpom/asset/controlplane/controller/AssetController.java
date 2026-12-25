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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.asset.core.usecase.CreateAssetUseCase;
import com.lightningpom.asset.core.usecase.DeleteAssetWithTerminalsUseCase;
import com.lightningpom.asset.core.usecase.GetAssetUseCase;
import com.lightningpom.asset.core.usecase.IssueTerminalTicketUseCase;
import com.lightningpom.asset.core.usecase.ProbeAssetUseCase;
import com.lightningpom.asset.core.usecase.ResetAssetHostKeyUseCase;
import com.lightningpom.asset.core.usecase.UpdateAssetUseCase;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
 * The asset routes. The secret travels in on create and update and never travels back: there is no
 * field for it in {@link AssetView}, so a response that tried to echo it would not compile.
 */
@RestController
@RequestMapping(path = "/api/v1/assets", produces = MediaType.APPLICATION_JSON_VALUE)
public class AssetController {

    private final CreateAssetUseCase createAsset;
    private final UpdateAssetUseCase updateAsset;
    private final DeleteAssetWithTerminalsUseCase deleteAsset;
    private final ListAssetsUseCase listAssets;
    private final GetAssetUseCase getAsset;
    private final ProbeAssetUseCase probeAsset;
    private final ResetAssetHostKeyUseCase resetHostKey;
    private final IssueTerminalTicketUseCase issueTerminal;
    private final long ticketTtlSeconds;
    private final Clock clock;

    public AssetController(
            CreateAssetUseCase createAsset,
            UpdateAssetUseCase updateAsset,
            DeleteAssetWithTerminalsUseCase deleteAsset,
            ListAssetsUseCase listAssets,
            GetAssetUseCase getAsset,
            ProbeAssetUseCase probeAsset,
            ResetAssetHostKeyUseCase resetHostKey,
            IssueTerminalTicketUseCase issueTerminal,
            @Value("${lightningpom.terminal.ticket-ttl-seconds:30}") long ticketTtlSeconds,
            Clock clock) {
        this.createAsset = createAsset;
        this.updateAsset = updateAsset;
        this.deleteAsset = deleteAsset;
        this.listAssets = listAssets;
        this.getAsset = getAsset;
        this.probeAsset = probeAsset;
        this.resetHostKey = resetHostKey;
        this.issueTerminal = issueTerminal;
        this.ticketTtlSeconds = ticketTtlSeconds;
        this.clock = clock;
    }

    @GetMapping
    public PageResult<AssetView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size,
            @RequestParam(name = "q", required = false) String query) {
        return listAssets.page(caller, query, PageRequest.of(current, size)).map(AssetView::of);
    }

    @GetMapping(path = "/{id}")
    public AssetView get(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return AssetView.of(getAsset.get(caller, id));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public AssetView create(@AuthenticationPrincipal Principal caller, @RequestBody CreateAsset body) {
        Asset asset = createAsset.create(
                caller,
                body.name(),
                body.host(),
                requirePort(body.port()),
                body.username(),
                credentials(body.password(), body.privateKey(), body.passphrase()),
                body.remark(),
                clock.instant());
        return AssetView.of(asset);
    }

    @PutMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AssetView update(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, @RequestBody UpdateAsset body) {
        Asset asset = updateAsset.update(
                caller,
                id,
                body.name(),
                body.host(),
                requirePort(body.port()),
                body.username(),
                optionalCredentials(body.password(), body.privateKey(), body.passphrase()),
                body.remark(),
                clock.instant());
        return AssetView.of(asset);
    }

    @DeleteMapping(path = "/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        // The use case removes the row and then closes the terminals this instance holds for it, in that
        // order: a refused delete leaves the shells alone, and a deleted asset does not leave this instance
        // holding its credential and shell behind a screen that no longer lists it.
        deleteAsset.delete(caller, id, clock.instant());
    }

    @PostMapping(path = "/{id}/probe")
    public ProbeView probe(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        var outcome = probeAsset.probe(caller, id, clock.instant());
        return new ProbeView(outcome.hostKeyFingerprint(), outcome.pinnedNow());
    }

    @PostMapping(path = "/{id}/host-key/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetHostKey(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        resetHostKey.reset(caller, id, clock.instant());
    }

    /**
     * The ticket carries the digest of this session, so the PTY can be closed when the session behind it is
     * evicted. The digest, not the token: the WebSocket URL is a credential and the registry is keyed the same way.
     */
    @PostMapping(path = "/{id}/terminal-ticket")
    public TerminalTicketView terminalTicket(
            @AuthenticationPrincipal Principal caller, @PathVariable UUID id, HttpSession session) {
        Object token = session.getAttribute(SessionTokens.ATTRIBUTE);
        String digest = token instanceof String value && !value.isBlank() ? SessionTokens.digestOf(value) : null;
        var issued = issueTerminal.issue(caller, id, Duration.ofSeconds(ticketTtlSeconds), digest, clock.instant());
        return new TerminalTicketView(
                issued.ticket(), issued.expiresAt().toEpochMilli(), "/api/v1/assets/" + id + "/terminal");
    }

    private static int requirePort(Integer port) {
        if (port == null) {
            throw new IllegalArgumentException("port is required");
        }
        return port;
    }

    private static AssetCredentials credentials(String password, String privateKey, String passphrase) {
        boolean byPassword = password != null && !password.isBlank();
        boolean byKey = privateKey != null && !privateKey.isBlank();
        if (byPassword == byKey) {
            throw new IllegalArgumentException("supply exactly one of password or privateKey");
        }
        return byPassword ? AssetCredentials.password(password) : AssetCredentials.privateKey(privateKey, passphrase);
    }

    /** Omitting both secret fields on an edit means "keep the stored credential". */
    private static AssetCredentials optionalCredentials(String password, String privateKey, String passphrase) {
        boolean byPassword = password != null && !password.isBlank();
        boolean byKey = privateKey != null && !privateKey.isBlank();
        if (!byPassword && !byKey) {
            return null;
        }
        return credentials(password, privateKey, passphrase);
    }

    public record CreateAsset(
            String name,
            String host,
            Integer port,
            String username,
            String password,
            String privateKey,
            String passphrase,
            String remark) {}

    public record UpdateAsset(
            String name,
            String host,
            Integer port,
            String username,
            String password,
            String privateKey,
            String passphrase,
            String remark) {}

    public record AssetView(
            String id,
            String name,
            String host,
            int port,
            String username,
            String authType,
            String hostKeyFingerprint,
            String remark,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {

        static AssetView of(Asset asset) {
            return new AssetView(
                    asset.id().toString(),
                    asset.name(),
                    asset.host(),
                    asset.port(),
                    asset.username(),
                    asset.authType().name(),
                    asset.hostKeyFingerprint(),
                    asset.remark(),
                    asset.createdAt().toEpochMilli(),
                    asset.updatedAt().toEpochMilli());
        }
    }

    public record ProbeView(String hostKeyFingerprint, boolean pinnedNow) {}

    public record TerminalTicketView(String ticket, long expiresAtEpochMillis, String wsPath) {}
}
