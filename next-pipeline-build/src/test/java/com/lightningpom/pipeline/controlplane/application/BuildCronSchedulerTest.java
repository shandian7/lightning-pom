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
package com.lightningpom.pipeline.controlplane.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.BuildScheduleStore;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.usecase.StartBuildRunUseCase;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BuildCronSchedulerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-14T10:02:30Z");
    private static final AgentRecord RUNNER =
            new AgentRecord(AgentId.random(), TENANT, "runner-1", "00", "1.0", NOW, NOW, null, SubjectKind.RUNNER);

    private final BuildConfigStore configs = mock(BuildConfigStore.class);
    private final BuildScheduleStore schedules = mock(BuildScheduleStore.class);
    private final StartBuildRunUseCase starts = mock(StartBuildRunUseCase.class);
    private final GitRepositoryStore repositories = mock(GitRepositoryStore.class);
    private final GitRepositoryCipher cipher = mock(GitRepositoryCipher.class);
    private final BuildRunStore runs = mock(BuildRunStore.class);
    private final BuildGateway gateway = mock(BuildGateway.class);
    private final BuildCronScheduler scheduler = new BuildCronScheduler(
            configs,
            schedules,
            starts,
            repositories,
            cipher,
            runs,
            gateway,
            new com.lightningpom.core.identity.TenantStore() {
                @Override
                public void create(com.lightningpom.core.TenantId tenant, String displayName, Instant at) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public Optional<String> displayNameOf(com.lightningpom.core.TenantId tenant) {
                    return Optional.empty();
                }
            },
            mock(com.lightningpom.core.build.BuildHookStore.class),
            Clock.systemUTC());

    @Test
    void aClaimedRowStartsOnceAndMovesToTheNextOccurrence() {
        UUID configId = UUID.randomUUID();
        BuildConfig config = config(configId, "*/5 * * * *");
        due(configId, config);

        scheduler.tick(NOW);

        verify(starts).startFromCron(TENANT, configId, NOW.minusSeconds(30), NOW);
        verify(schedules).advance(TENANT, configId, Instant.parse("2026-11-14T10:05:00Z"));
    }

    @Test
    void aRunWrittenBeforeTheDriverDiedStopsTheLeaseReplay() {
        UUID configId = UUID.randomUUID();
        due(configId, config(configId, "*/5 * * * *"));
        String actor = StartBuildRunUseCase.CRON_ACTOR_PREFIX + configId + ":"
                + NOW.minusSeconds(30).toEpochMilli();
        when(runs.recent(TENANT, configId, 20))
                .thenReturn(List.of(new BuildRun(
                        UUID.randomUUID(),
                        TENANT,
                        configId,
                        1,
                        BuildRunStatus.QUEUED,
                        RUNNER.id(),
                        actor,
                        NOW,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null)));

        scheduler.tick(NOW);

        verify(starts, never()).startFromCron(any(), any(), any(), any());
        verify(schedules).advance(TENANT, configId, Instant.parse("2026-11-14T10:05:00Z"));
    }

    @Test
    void aRowAnotherInstanceOwnsIsLeftAlone() {
        UUID configId = UUID.randomUUID();
        when(schedules.due(NOW, 16)).thenReturn(List.of(due(configId)));
        when(schedules.claim(eq(TENANT), eq(configId), eq(NOW), any(), anyString()))
                .thenReturn(false);

        scheduler.tick(NOW);

        verify(starts, never()).startFromCron(any(), any(), any(), any());
        verify(schedules, never()).advance(any(), any(), any());
    }

    @Test
    void aFailedStartStillAdvancesSoTheScanCannotSpin() {
        UUID configId = UUID.randomUUID();
        BuildConfig config = config(configId, "*/5 * * * *");
        due(configId, config);
        doThrow(new IllegalStateException("runner gone"))
                .when(starts)
                .startFromCron(TENANT, configId, NOW.minusSeconds(30), NOW);

        scheduler.tick(NOW);

        verify(schedules).advance(TENANT, configId, Instant.parse("2026-11-14T10:05:00Z"));
    }

    @Test
    void aConfigurationWithoutACronLosesItsRow() {
        UUID configId = UUID.randomUUID();
        due(configId, config(configId, null));

        scheduler.tick(NOW);

        verify(schedules).delete(TENANT, configId);
        verify(starts, never()).startFromCron(any(), any(), any(), any());
    }

    @Test
    void anSvnPollAtTheSameRevisionOnlyAdvancesTheTimer() {
        UUID configId = UUID.randomUUID();
        due(configId, svnConfig(configId));
        repository();
        when(runs.findLastSucceededRevision(TENANT, configId)).thenReturn(Optional.of("42"));
        when(gateway.chooseRunner(TENANT, null, RepositoryKind.SVN)).thenReturn(RUNNER);
        when(gateway.readSvnRevision(eq(RUNNER), any(SvnInfoRequest.class)))
                .thenReturn(SvnInfoResult.answered("poll-1", "42"));

        scheduler.tick(NOW);

        verify(starts, never()).startFromCron(any(), any(), any(), any());
        verify(schedules).advance(TENANT, configId, Instant.parse("2026-11-14T10:05:00Z"));
    }

    @Test
    void aMovedSvnRevisionStartsTheRun() {
        UUID configId = UUID.randomUUID();
        due(configId, svnConfig(configId));
        repository();
        when(runs.findLastSucceededRevision(TENANT, configId)).thenReturn(Optional.of("42"));
        when(gateway.chooseRunner(TENANT, null, RepositoryKind.SVN)).thenReturn(RUNNER);
        when(gateway.readSvnRevision(eq(RUNNER), any(SvnInfoRequest.class)))
                .thenReturn(SvnInfoResult.answered("poll-1", "43"));

        scheduler.tick(NOW);

        verify(starts).startFromCron(TENANT, configId, NOW.minusSeconds(30), NOW);
        verify(schedules).advance(TENANT, configId, Instant.parse("2026-11-14T10:05:00Z"));
    }

    @Test
    void theFirstSvnRunStartsWithNoPollToCompareAgainst() {
        UUID configId = UUID.randomUUID();
        due(configId, svnConfig(configId));
        repository();
        when(runs.findLastSucceededRevision(TENANT, configId)).thenReturn(Optional.empty());

        scheduler.tick(NOW);

        verify(starts).startFromCron(TENANT, configId, NOW.minusSeconds(30), NOW);
        verify(gateway, never()).readSvnRevision(any(), any());
    }

    @Test
    void aFailedSvnPollStartsNothingAndStillAdvances() {
        UUID configId = UUID.randomUUID();
        due(configId, svnConfig(configId));
        repository();
        when(runs.findLastSucceededRevision(TENANT, configId)).thenReturn(Optional.of("42"));
        when(gateway.chooseRunner(TENANT, null, RepositoryKind.SVN)).thenReturn(RUNNER);
        when(gateway.readSvnRevision(eq(RUNNER), any(SvnInfoRequest.class)))
                .thenReturn(SvnInfoResult.failed("poll-1", "SVN_AUTH_FAILED"));

        scheduler.tick(NOW);

        verify(starts, never()).startFromCron(any(), any(), any(), any());
        verify(schedules).advance(TENANT, configId, Instant.parse("2026-11-14T10:05:00Z"));
    }

    private void due(UUID configId, BuildConfig config) {
        when(schedules.due(NOW, 16)).thenReturn(List.of(due(configId)));
        when(schedules.claim(eq(TENANT), eq(configId), eq(NOW), any(), anyString()))
                .thenReturn(true);
        when(configs.find(TENANT, configId)).thenReturn(Optional.of(config));
    }

    private void repository() {
        when(repositories.find(eq(TENANT), any()))
                .thenReturn(Optional.of(GitRepository.svn(
                        UUID.randomUUID(),
                        TENANT,
                        "svn://svn.example.com/acme/trunk",
                        "svn-ops",
                        new SealedSecret("ciphertext", 1),
                        "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n",
                        null,
                        "owner-1",
                        NOW)));
        when(cipher.open(any())).thenReturn(new GitCredentials("svn-ops", "s3cret", null));
    }

    private static BuildScheduleStore.DueSchedule due(UUID configId) {
        return new BuildScheduleStore.DueSchedule(TENANT, configId, NOW.minusSeconds(30));
    }

    private static BuildConfig config(UUID id, String cron) {
        return new BuildConfig(
                id,
                TENANT,
                "nightly",
                UUID.randomUUID(),
                "main",
                "mvn verify",
                List.of("target/app.jar"),
                7,
                NOW,
                "owner-1",
                NOW,
                "owner-1",
                cron);
    }

    private static BuildConfig svnConfig(UUID id) {
        return new BuildConfig(
                id,
                TENANT,
                "svn-nightly",
                UUID.randomUUID(),
                "HEAD",
                "mvn verify",
                BuildType.SHELL,
                null,
                null,
                List.of("target/app.jar"),
                7,
                NOW,
                "owner-1",
                NOW,
                "owner-1",
                "*/5 * * * *",
                true);
    }
}
