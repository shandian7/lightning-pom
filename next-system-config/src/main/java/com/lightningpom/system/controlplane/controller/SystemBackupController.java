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
package com.lightningpom.system.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.core.system.SystemBackup;
import com.lightningpom.system.controlplane.application.SystemBackupService;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Platform backups. Every method goes through the service's platform-admin check; no tenant role opens it. */
@RestController
@RequestMapping(path = "/api/v1/system/backups")
public class SystemBackupController {

    private final SystemBackupService backups;

    private final Clock clock;

    public SystemBackupController(SystemBackupService backups, Clock clock) {
        this.backups = backups;
        this.clock = clock;
    }

    @GetMapping
    public List<BackupView> list() {
        return backups.list().stream().map(BackupView::of).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BackupView create(
            @AuthenticationPrincipal Principal caller, @RequestBody(required = false) CreateBackupBody body) {
        String note = body == null ? null : body.note();
        return BackupView.of(backups.create(caller.id(), note, clock.instant()));
    }

    @DeleteMapping(path = "/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        backups.delete(caller.id(), id, clock.instant());
    }

    @PostMapping(path = "/{id}/restore")
    public RestoreView restore(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        SystemBackupService.RestoreResult result = backups.restore(caller.id(), id, clock.instant());
        return new RestoreView(result.id(), result.restartRequired());
    }

    public record CreateBackupBody(String note) {}

    public record BackupView(
            UUID id,
            int formatVersion,
            long createdAtEpochMillis,
            long sizeBytes,
            String sha256,
            boolean offsite,
            SystemBackup.Status status,
            String createdBy,
            String note) {
        static BackupView of(SystemBackup backup) {
            return new BackupView(
                    backup.id(),
                    backup.formatVersion(),
                    backup.createdAt().toEpochMilli(),
                    backup.sizeBytes(),
                    backup.sha256(),
                    backup.remoteKey() != null,
                    backup.status(),
                    backup.createdBy(),
                    backup.note());
        }
    }

    public record RestoreView(UUID id, boolean restartRequired) {}
}
