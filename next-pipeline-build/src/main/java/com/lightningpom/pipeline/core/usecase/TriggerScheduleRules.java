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

import com.lightningpom.core.build.CronSchedule;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;

/** The expression, timezone and next-fire rules shared by trigger create and update. */
final class TriggerScheduleRules {

    private TriggerScheduleRules() {}

    static void requireCronExpression(String cronExpression, String timezone) {
        if (cronExpression == null || cronExpression.isBlank() || timezone == null || timezone.isBlank()) {
            throw new StageRefInvalidException("a cron trigger requires cronExpression and timezone");
        }
    }

    static void requireNoHookExpression(String cronExpression, String timezone) {
        if ((cronExpression != null && !cronExpression.isBlank()) || (timezone != null && !timezone.isBlank())) {
            throw new StageRefInvalidException("a hook trigger does not take cronExpression or timezone");
        }
    }

    static ScheduleUpdate scheduleUpdate(PipelineTrigger current, String cronExpression, String timezone, Instant now) {
        if (current.kind() != PipelineTriggerKind.CRON) {
            requireNoHookExpression(cronExpression, timezone);
            return new ScheduleUpdate(null, null, null);
        }
        String effectiveCron =
                cronExpression == null || cronExpression.isBlank() ? current.cronExpression() : cronExpression.trim();
        String requestedZone = timezone == null || timezone.isBlank() ? current.timezone() : timezone;
        ZoneId zone = requireZone(requestedZone);
        Instant nextFire = requireNextFire(effectiveCron, now, zone);
        return new ScheduleUpdate(effectiveCron, zone.getId(), nextFire);
    }

    private static ZoneId requireZone(String requestedZone) {
        try {
            return ZoneId.of(requestedZone);
        } catch (DateTimeException _) {
            throw new StageRefInvalidException("timezone must be a valid IANA zone");
        }
    }

    private static Instant requireNextFire(String cron, Instant now, ZoneId zone) {
        try {
            return CronSchedule.parse(cron).nextAfter(now, zone);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw new StageRefInvalidException("cron expression is invalid: " + invalid.getMessage());
        }
    }

    record ScheduleUpdate(String cron, String zone, Instant nextFire) {}
}
