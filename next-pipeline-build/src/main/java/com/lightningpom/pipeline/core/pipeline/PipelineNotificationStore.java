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
package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Notification deliveries: the claim, the send attempt and the post-cancel result.
 *
 * <p>One facet of {@link PipelineStore}. New code depends on the facet it uses instead of the aggregate
 * facade, so a read-only collaborator cannot accidentally write and a test can fake the three methods it
 * calls rather than all eighty-five.
 */
public interface PipelineNotificationStore {

    void createNotification(PipelineNotificationDelivery delivery, long runToken);

    /**
     * Claims one due delivery for this attempt. Two control-plane instances both read the due list; only the
     * one whose compare-and-set sees the same {@code nextAttemptAt} and current run lease may send, so one
     * notification is not delivered twice and a stale lease cannot start a new attempt.
     */
    boolean claimNotification(
            UUID tenantId, UUID deliveryId, Instant seenNextAttemptAt, Instant leaseUntil, long runToken);

    boolean markNotificationSendStarted(
            UUID tenantId,
            UUID deliveryId,
            Instant expectedNextAttemptAt,
            int expectedAttempts,
            Instant startedAt,
            long runToken);

    Optional<PipelineNotificationDelivery> notification(UUID tenantId, UUID deliveryId);

    List<PipelineNotificationDelivery> dueNotifications(Instant now, int limit);

    boolean updateNotification(PipelineNotificationDelivery delivery, long runToken);

    /** A sender may publish its result only while the claim it won is still current. */
    default boolean updateNotification(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts) {
        return updateNotification(delivery, runToken);
    }

    /** Records the real result of a send that was submitted before the run was cancelled. */
    boolean updateNotificationAfterCancel(
            PipelineNotificationDelivery delivery, long runToken, Instant expectedNextAttemptAt, int expectedAttempts);
}
