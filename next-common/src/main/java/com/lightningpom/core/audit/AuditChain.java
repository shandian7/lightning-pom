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
package com.lightningpom.core.audit;

import com.lightningpom.core.security.Digests;
import java.util.List;
import java.util.OptionalLong;

/**
 * SHA-256 chain over the audit trail: every row's hash covers its own fields and the previous
 * row's hash, so rewriting or deleting one event breaks everything after it.
 *
 * <p>Since the split, the chain is keyed by service as well as tenant: each service owns its own
 * sequence and its own head row, and the hash covers the service name so a row cannot be moved from
 * one service's chain into another without breaking verification. There is no longer a single global
 * order for a tenant's events; a tenant trajectory is the per-service chains read together.
 *
 * <p>Rows written before the split carry the reserved {@link #LEGACY_SERVICE} marker and were hashed
 * with the pre-split algorithm, which did not include the service. {@link #hashOf(long, String,
 * AuditEvent, String)} keeps that algorithm for those rows so a historical chain still verifies
 * without renumbering. No live service uses the marker, so the two cases cannot be confused.
 */
public final class AuditChain {

    public static final String GENESIS = "0000000000000000000000000000000000000000000000000000000000000000";

    /**
     * The service marker backfilled onto rows written before the split. Reserved: a live deployment's
     * {@code spring.application.name} is never this value, so "legacy hash" and "service-aware hash"
     * stay unambiguous.
     */
    public static final String LEGACY_SERVICE = "control-plane";

    private AuditChain() {}

    /**
     * The pre-split hash, without a service. Kept as the compatibility entry point: it is what a
     * historical row was built with, and callers that assert a legacy row's hash still want it.
     */
    public static String hashOf(long seq, AuditEvent event, String prevHash) {
        return legacyHashOf(seq, event, prevHash);
    }

    /**
     * The hash for a row in a service chain. Legacy-marked rows are deliberately hashed with the old
     * algorithm - their stored hashes predate the service column and must keep verifying - while every
     * other service binds its name into the preimage.
     */
    public static String hashOf(long seq, String service, AuditEvent event, String prevHash) {
        if (LEGACY_SERVICE.equals(service)) {
            return legacyHashOf(seq, event, prevHash);
        }
        return Digests.sha256Hex(service + "|" + seq + "|" + event.id() + "|" + event.tenant() + "|"
                + event.actor() + "|" + event.action() + "|" + event.target() + "|" + event.detail() + "|"
                + event.occurredAt().getEpochSecond() + "|" + prevHash);
    }

    private static String legacyHashOf(long seq, AuditEvent event, String prevHash) {
        return Digests.sha256Hex(seq + "|" + event.id() + "|" + event.tenant() + "|" + event.actor() + "|"
                + event.action() + "|" + event.target() + "|" + event.detail() + "|"
                + event.occurredAt().getEpochSecond() + "|" + prevHash);
    }

    /**
     * Returns the sequence number of the first entry that no longer matches its own hash or its
     * predecessor, or empty when the whole chain is intact.
     */
    public static OptionalLong firstViolation(List<AuditChainEntry> chain) {
        return firstViolationAfter(chain, GENESIS);
    }

    /**
     * Same check for a page that continues an earlier one: the first entry of page two is only valid
     * against the last hash of page one, so verifying a long chain a page at a time needs the
     * predecessor handed in. Each entry carries the service it was written by, which is what selects
     * the legacy or the service-aware hash.
     */
    public static OptionalLong firstViolationAfter(List<AuditChainEntry> chain, String previousHash) {
        String previous = previousHash;
        for (AuditChainEntry entry : chain) {
            if (!entry.prevHash().equals(previous)
                    || !entry.hash().equals(hashOf(entry.seq(), entry.service(), entry.event(), previous))) {
                return OptionalLong.of(entry.seq());
            }
            previous = entry.hash();
        }
        return OptionalLong.empty();
    }
}
