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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.build.BuildHookSignature;
import com.lightningpom.pipeline.core.pipeline.PipelineHookReplayException;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

/** Verifies, throttles and de-duplicates one public pipeline webhook delivery. */
public final class ReceivePipelineHookUseCase {

    private final PipelineTriggerStore triggers;
    private final BuildHookCipher cipher;
    private final TenantStore tenants;
    private final RunPipelineUseCase runs;

    public ReceivePipelineHookUseCase(
            PipelineTriggerStore triggers, BuildHookCipher cipher, TenantStore tenants, RunPipelineUseCase runs) {
        this.triggers = triggers;
        this.cipher = cipher;
        this.tenants = tenants;
        this.runs = runs;
    }

    public PipelineStartResult receive(
            UUID hookId, String timestampHeader, String signatureHeader, String eventId, String body, Instant now) {
        PipelineTrigger trigger = triggers.findHook(hookId)
                .filter(PipelineTrigger::enabled)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline hook not found"));
        TenantId tenant = TenantId.parse(trigger.tenantId().toString());
        if (tenants.statusOf(tenant) == TenantStatus.SUSPENDED) {
            throw new PipelineNotFoundException("pipeline hook not found");
        }
        BuildHookSignature.verify(cipher.open(trigger.secret()), timestampHeader, signatureHeader, body, now);
        long timestamp = Long.parseLong(timestampHeader.trim());
        String bodySha256 = sha256(body == null ? "" : body);
        String eventKey = eventId == null || eventId.isBlank() ? timestamp + ":" + bodySha256 : eventId.trim();
        String idempotencyKey = "hook:" + sha256(trigger.id() + ":" + eventKey);
        if (!triggers.reserveHookRequest(
                trigger.tenantId(), trigger.id(), idempotencyKey, timestamp, bodySha256, now)) {
            throw new PipelineHookReplayException("pipeline hook delivery was already consumed");
        }
        if (!triggers.claimHook(trigger.tenantId(), trigger.id(), now, trigger.minIntervalSeconds())) {
            triggers.releaseHookRequest(trigger.tenantId(), trigger.id(), idempotencyKey);
            throw new PipelineHookRateLimitException("pipeline hook rate limit exceeded");
        }
        boolean started = false;
        try {
            PipelineStartResult result = runs.startAutomatic(
                    tenant,
                    trigger.definitionId(),
                    PipelineTriggerSource.HOOK,
                    "pipeline-hook:" + trigger.id(),
                    idempotencyKey,
                    now);
            started = true;
            return result;
        } finally {
            if (!started) {
                triggers.releaseHookRequest(trigger.tenantId(), trigger.id(), idempotencyKey);
            }
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available", impossible);
        }
    }
}
