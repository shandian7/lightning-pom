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
package com.lightningpom.audit.core.geo;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.security.Digests;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;
import java.util.Optional;

/**
 * The read-side IP geo capability: a derived place label for a recorded source address, and the two ways
 * the dataset behind it is maintained (manual import, remote refresh).
 *
 * <p>The lookup table is held in memory and re-read from the store whenever the stored revision moves, so
 * a single instance can serve lookups without touching the dataset content on every call while an upload
 * on any instance becomes visible everywhere on the next read. Nothing here writes to the audit chain's
 * events: the address stays in {@code detail} as recorded and the place label is computed per read, which
 * is what lets a newer dataset re-label older rows without touching their hashes.
 */
public final class IpGeoService {

    /** The dataset is installation-wide, so its maintenance is a platform-administrator operation. */
    private static final String TARGET = "ip_geo/default";

    public static final String IMPORT_ACTION = "system.ip_geo.import";
    public static final String REFRESH_ACTION = "system.ip_geo.refresh";

    private final IpGeoStore store;
    private final AuditRecorder audit;
    private final PlatformAdminStore platformAdmins;
    private final String remoteUrl;
    private final boolean remoteEnabled;

    private volatile Cache cache = new Cache(null, IpGeoTable.empty());

    public IpGeoService(
            IpGeoStore store,
            AuditRecorder audit,
            PlatformAdminStore platformAdmins,
            String remoteUrl,
            boolean remoteEnabled) {
        this.store = store;
        this.audit = audit;
        this.platformAdmins = platformAdmins;
        this.remoteUrl = remoteUrl == null ? "" : remoteUrl.trim();
        this.remoteEnabled = remoteEnabled;
    }

    private record Cache(String revision, IpGeoTable table) {}

    /** The derived answer for one recorded address; never throws and never consults the network. */
    public IpGeoView resolve(String ip) {
        if (ip == null || ip.isBlank()) {
            return IpGeoView.none();
        }
        ensureCurrent();
        return cache.table().resolve(ip);
    }

    /** The current state of the stored dataset, for the maintenance screen. */
    public IpGeoStatusView status(Principal caller) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        ensureCurrent();
        return statusView();
    }

    /** Replaces the dataset with an uploaded CSV text. Throws a readable reason when the text is malformed. */
    public IpGeoStatusView importManual(Principal caller, String fileName, String content, Instant now) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        IpGeoCsv.Dataset dataset = IpGeoCsv.parse(content);
        String name = safeName(fileName, "upload.csv");
        store("MANUAL", name, content, dataset.rows(), caller.id(), now);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                IMPORT_ACTION,
                TARGET,
                AuditDetails.of("source", "manual", "count", dataset.rows(), "bytes", content.length(), "name", name),
                now));
        return statusView();
    }

    /** Downloads the dataset from the configured remote URL and replaces the stored one. */
    public IpGeoStatusView refreshRemote(Principal caller, IpGeoDatasetFetcher fetcher, Instant now) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        String content = fetchRemote(fetcher);
        IpGeoCsv.Dataset dataset = IpGeoCsv.parse(content);
        store("REMOTE", remoteFileName(), content, dataset.rows(), caller.id(), now);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                REFRESH_ACTION,
                TARGET,
                AuditDetails.of("source", "remote", "count", dataset.rows(), "bytes", content.length()),
                now));
        return statusView();
    }

    /** The scheduler's path: no caller, the actor is the system itself. */
    public int importRemote(String content, Instant now) {
        IpGeoCsv.Dataset dataset = IpGeoCsv.parse(content);
        store("REMOTE", remoteFileName(), content, dataset.rows(), "system", now);
        audit.append(AuditEvent.of(
                com.lightningpom.core.TenantId.STANDALONE,
                "system",
                REFRESH_ACTION,
                TARGET,
                AuditDetails.of("source", "remote", "count", dataset.rows(), "bytes", content.length()),
                now));
        return dataset.rows();
    }

    public boolean remoteConfigured() {
        return remoteEnabled && !remoteUrl.isBlank();
    }

    /** Fetches and validates the remote dataset without storing it; used by both refresh paths. */
    public String fetchRemote(IpGeoDatasetFetcher fetcher) {
        if (remoteUrl.isBlank()) {
            throw new IllegalStateException("no ip geo update url is configured (lightningpom.ip-geo.auto-update.url)");
        }
        return fetcher.fetch(remoteUrl);
    }

    public IpGeoStatusView statusView() {
        ensureCurrent();
        Optional<IpGeoStore.Meta> meta = store.meta();
        if (meta.isEmpty()) {
            return new IpGeoStatusView(null, null, 0, 0, null, null, null, remoteConfigured(), remoteUrl);
        }
        IpGeoStore.Meta m = meta.get();
        return new IpGeoStatusView(
                m.source(),
                m.fileName(),
                m.rowCount(),
                m.sizeBytes(),
                m.revision(),
                m.updatedBy(),
                m.updatedAtEpochMillis(),
                remoteConfigured(),
                remoteUrl);
    }

    /** Parses a stored or fetched text into the lookup table, never throwing out of a lookup path. */
    public static IpGeoTable parseSafely(String content) {
        try {
            return IpGeoCsv.parse(content).table();
        } catch (RuntimeException _) {
            return IpGeoTable.empty();
        }
    }

    private String store(String source, String fileName, String content, int rows, String actor, Instant now) {
        String revision = Digests.sha256Hex(content);
        store.save(
                new IpGeoStore.Meta(revision, source, fileName, rows, content.length(), actor, now.toEpochMilli()),
                content);
        cache = new Cache(revision, parseSafely(content));
        return revision;
    }

    private synchronized void ensureCurrent() {
        Optional<IpGeoStore.Meta> meta = store.meta();
        if (meta.isEmpty()) {
            cache = new Cache(null, IpGeoTable.empty());
            return;
        }
        String revision = meta.get().revision();
        Cache current = cache;
        if (revision.equals(current.revision())) {
            return;
        }
        Optional<String> content = store.contentFor(revision);
        cache = content.map(text -> new Cache(revision, parseSafely(text)))
                .orElseGet(() -> new Cache(null, IpGeoTable.empty()));
    }

    private static String safeName(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < raw.length() && out.length() < 120; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c < 0x7f && c != ',' && c != '=') {
                out.append(c);
            }
        }
        return out.isEmpty() ? fallback : out.toString();
    }

    private String remoteFileName() {
        int slash = remoteUrl.lastIndexOf('/');
        String tail = slash >= 0 ? remoteUrl.substring(slash + 1) : remoteUrl;
        int query = tail.indexOf('?');
        if (query >= 0) {
            tail = tail.substring(0, query);
        }
        return safeName(tail, "remote-dataset.csv");
    }

    /** What the maintenance screen shows; null fields mean "no dataset stored yet". */
    public record IpGeoStatusView(
            String source,
            String fileName,
            int rowCount,
            long sizeBytes,
            String revision,
            String updatedBy,
            Long updatedAtEpochMillis,
            boolean autoUpdateConfigured,
            String autoUpdateUrl) {}
}
