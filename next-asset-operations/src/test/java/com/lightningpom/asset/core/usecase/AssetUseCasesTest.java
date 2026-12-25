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
package com.lightningpom.asset.core.usecase;

import static com.lightningpom.asset.core.asset.AssetFileGateway.Downloaded;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Entry;
import static com.lightningpom.asset.core.asset.AssetFileGateway.ExtractReport;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Listing;
import static com.lightningpom.asset.core.asset.AssetFileGateway.TextFile;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Written;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.asset.AssetConcurrentUpdateException;
import com.lightningpom.asset.core.asset.AssetFileConflictException;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import com.lightningpom.asset.core.asset.AssetFilePartialOperationException;
import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.asset.AssetPath;
import com.lightningpom.asset.core.asset.ProbeOutcome;
import com.lightningpom.asset.core.asset.ProbeResult;
import com.lightningpom.asset.core.asset.SshProbe;
import com.lightningpom.asset.core.terminal.HostKeyUnpinnedException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.page.PageSlices;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

class AssetUseCasesTest {

    private static final Instant NOW = Instant.parse("2026-11-09T12:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OWNER = new Principal("u-owner", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("u-observer", TENANT, Set.of(Role.OBSERVER));
    private static final Principal ELSEWHERE_OWNER =
            new Principal("u-other", new TenantId(UUID.randomUUID()), Set.of(Role.OWNER));

    private final InMemoryAssetStore store = new InMemoryAssetStore();
    private final RecordingAudit audit = new RecordingAudit();
    private final FakeCipher cipher = new FakeCipher();
    private final List<UUID> sessions = new java.util.ArrayList<>();
    private final SshProbe probe = (asset, credentials) -> new ProbeResult("SHA-256:fixed");
    private final UnitOfWork unitOfWork = NoTransactionUnitOfWork.INSTANCE;

    private final CreateAssetUseCase create = new CreateAssetUseCase(store, cipher, audit, unitOfWork);
    private final UpdateAssetUseCase update = new UpdateAssetUseCase(store, cipher, audit, unitOfWork);
    private final DeleteAssetUseCase delete = new DeleteAssetUseCase(store, audit, unitOfWork);
    private final ListAssetsUseCase list = new ListAssetsUseCase(store);
    private final GetAssetUseCase get = new GetAssetUseCase(store);
    private final ProbeAssetUseCase probeUseCase = new ProbeAssetUseCase(store, cipher, probe, audit, unitOfWork);
    private final ResetAssetHostKeyUseCase reset =
            new ResetAssetHostKeyUseCase(store, audit, unitOfWork, sessions::add);
    private final FakeFileGateway files = new FakeFileGateway();
    private final ListAssetFilesUseCase listFiles = new ListAssetFilesUseCase(store, cipher, files);
    private final ReadAssetFileUseCase readFileUseCase =
            new ReadAssetFileUseCase(store, cipher, files, audit, unitOfWork);
    private final WriteAssetFileUseCase writeFileUseCase =
            new WriteAssetFileUseCase(store, cipher, files, audit, unitOfWork);

    @Test
    void createSealsTheSecretAndTheAuditRowCarriesNoneOfIt() {
        Asset asset = create.create(
                OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), "first box", NOW);

        assertEquals("sealed-1", asset.secret().ciphertext());
        assertTrue(asset.hostKeyFingerprint() == null, "first contact has no pin yet");
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("asset.create", event.action());
        assertFalse(event.detail().contains("hunter2"), event.detail());
        assertFalse(event.detail().contains("sealed-1"), event.detail());
    }

    @Test
    void anAssetOutsideTheCallersDataScopeCannotBeUpdatedByItsId() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        Principal scoped = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
        PermissionContext.set(new PermissionSnapshot(
                Set.of(Action.MANAGE_ASSETS),
                Set.of("assets"),
                Set.of(),
                Map.of(ResourceType.ASSET, new ResolvedScope(false, false, Set.of())),
                false,
                List.of()));
        try {
            assertThrows(
                    RowScopeDeniedException.class,
                    () -> update.update(scoped, created.id(), "edge-1", "10.0.0.9", 22, "ops", null, null, NOW));
            assertEquals(
                    "10.0.0.1", store.find(TENANT, created.id()).orElseThrow().host());
        } finally {
            PermissionContext.clear();
        }
    }

    @Test
    void anUpdateWithoutACredentialKeepsTheStoredSecret() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);

        Asset updated = update.update(OWNER, created.id(), "edge-1", "10.0.0.2", 2222, "ops2", null, "moved", NOW);

        assertEquals(created.secret(), updated.secret());
        assertEquals(created.authType(), updated.authType());
        assertEquals("10.0.0.2", updated.host());
        assertFalse(audit.events.stream().anyMatch(e -> e.action().equals("asset.credential.rotate")));
    }

    @Test
    void anUpdateWithACredentialChangesTheTypeAndRecordsARotation() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);

        Asset updated = update.update(
                OWNER,
                created.id(),
                "edge-1",
                "10.0.0.1",
                22,
                "ops",
                AssetCredentials.privateKey("-----BEGIN PRIVATE KEY-----\nabc\n-----END PRIVATE KEY-----", null),
                null,
                NOW);

        assertNotEquals(created.secret(), updated.secret());
        assertEquals("KEY", updated.authType().name());
        assertTrue(audit.events.stream().anyMatch(e -> e.action().equals("asset.credential.rotate")));
        assertFalse(audit.events.stream().anyMatch(e -> e.detail().contains("BEGIN PRIVATE KEY")));
    }

    @Test
    void aStaleSnapshotIsRefusedInsteadOfOverwritingTheNewerRow() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        store.refuseNextUpdate = true;

        assertThrows(
                AssetConcurrentUpdateException.class,
                () -> update.update(
                        OWNER, created.id(), "edge-edited", "10.0.0.1", 22, "ops", null, null, NOW.plusSeconds(1)));
        assertEquals("edge-1", store.find(TENANT, created.id()).orElseThrow().name());
    }

    @Test
    void anotherTenantsAssetIsNotVisibleThroughAnyUseCase() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);

        assertThrows(AssetNotFoundException.class, () -> get.get(ELSEWHERE_OWNER, created.id()));
        assertThrows(
                AssetNotFoundException.class,
                () -> update.update(ELSEWHERE_OWNER, created.id(), "x", "10.0.0.1", 22, "ops", null, null, NOW));
        assertThrows(AssetNotFoundException.class, () -> delete.delete(ELSEWHERE_OWNER, created.id(), NOW));
        assertThrows(AssetNotFoundException.class, () -> probeUseCase.probe(ELSEWHERE_OWNER, created.id(), NOW));
    }

    @Test
    void fileVerbsRefuseAnUnpinnedAssetBeforeAnyCredentialCouldLeave() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        int before = audit.events.size();

        assertThrows(HostKeyUnpinnedException.class, () -> listFiles.list(OWNER, created.id(), "/"));
        assertThrows(HostKeyUnpinnedException.class, () -> readFileUseCase.text(OWNER, created.id(), "/a.txt", NOW));
        assertThrows(
                HostKeyUnpinnedException.class,
                () -> writeFileUseCase.writeText(OWNER, created.id(), "/a.txt", "x\n", "a".repeat(64), NOW));
        assertEquals(
                before,
                audit.events.size(),
                "a refusal before the host is reached is not an operation on the host and must not append");
    }

    @Test
    void theFirstProbePinsTheHostKeyAndTheSecondDoesNot() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);

        ProbeOutcome first = probeUseCase.probe(OWNER, created.id(), NOW);
        assertEquals("SHA-256:fixed", first.hostKeyFingerprint());
        assertTrue(first.pinnedNow());
        assertEquals(
                "SHA-256:fixed", store.find(TENANT, created.id()).orElseThrow().hostKeyFingerprint());
        assertEquals(
                1,
                audit.events.stream()
                        .filter(e -> e.action().equals("asset.host_key.pin"))
                        .count());

        ProbeOutcome second = probeUseCase.probe(OWNER, created.id(), NOW);
        assertFalse(second.pinnedNow());
        assertEquals(
                1,
                audit.events.stream()
                        .filter(e -> e.action().equals("asset.host_key.pin"))
                        .count());
    }

    /** A probe that fails leaves no pin and no chain row: the failed attempt changed nothing on the asset. */
    @Test
    void aFailedProbeLeavesNoPinAndNoAuditRow() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        ProbeAssetUseCase failing = new ProbeAssetUseCase(
                store,
                cipher,
                (asset, credentials) -> {
                    throw new IllegalStateException("handshake refused");
                },
                audit,
                unitOfWork);

        assertThrows(IllegalStateException.class, () -> failing.probe(OWNER, created.id(), NOW));

        assertNull(store.find(TENANT, created.id()).orElseThrow().hostKeyFingerprint());
        assertTrue(
                audit.events.stream().noneMatch(e -> e.action().equals("asset.host_key.pin")),
                "a refused probe must not write a pin event");
    }

    /**
     * Two probes that both read the unpinned row: the second runs against a stale snapshot and must be refused
     * rather than overwrite the fingerprint the first one just pinned. Simulated with a store that keeps
     * answering the old read, so the race is deterministic.
     */
    @Test
    void aProbeThatRacedAnotherProbeIsRefusedInsteadOfOverwritingThePin() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        Asset stale = store.find(TENANT, created.id()).orElseThrow();
        probeUseCase.probe(OWNER, created.id(), NOW.plusSeconds(1));

        AssetStore staleStore = (AssetStore) Proxy.newProxyInstance(
                AssetStore.class.getClassLoader(), new Class<?>[] {AssetStore.class}, (proxy, method, args) -> {
                    if (method.getName().equals("find")) {
                        return Optional.of(stale);
                    }
                    return method.invoke(store, args);
                });
        ProbeAssetUseCase racing = new ProbeAssetUseCase(staleStore, cipher, probe, audit, unitOfWork);

        assertThrows(AssetConcurrentUpdateException.class, () -> racing.probe(OWNER, created.id(), NOW.plusSeconds(2)));
    }

    @Test
    void resetClearsThePinOnlyWhenThereIsOne() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        assertFalse(reset.reset(OWNER, created.id(), NOW));
        assertTrue(sessions.isEmpty(), "a reset that changed nothing must not close healthy sessions");

        probeUseCase.probe(OWNER, created.id(), NOW);
        assertTrue(reset.reset(OWNER, created.id(), NOW));
        assertEquals(
                List.of(created.id()), sessions, "the reset drops the asset's idle SFTP sessions once the pin is gone");
        assertTrue(store.find(TENANT, created.id()).orElseThrow().hostKeyFingerprint() == null);
    }

    /**
     * The gap the chain cannot see, on the write half: the SFTP side effect stands — the file on the host
     * really was replaced — while the unit of work that was to record it rolled back, taking the sequence
     * number and the head with it. The write's own result still returns, and the only evidence the chain
     * lost the row is the instance counter the operations page reads.
     */
    @Test
    void aFailedAuditWriteAfterASuccessfulWriteReturnsTheResultAndTicksTheGapCounter() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        probeUseCase.probe(OWNER, created.id(), NOW);
        AuditGapCounter gaps = new AuditGapCounter();
        WriteAssetFileUseCase failing =
                new WriteAssetFileUseCase(store, cipher, files, audit, brokenUnitOfWork(), gaps);

        Written written = failing.writeText(OWNER, created.id(), "/a.txt", "next body", null, NOW);

        assertEquals("b".repeat(64), written.sha256(), "the host answered ok; the result is not hidden");
        assertTrue(
                audit.events.stream().noneMatch(e -> e.action().equals(WriteAssetFileUseCase.WRITE_ACTION)),
                "the transaction rolled the chain row back");
        assertEquals(1L, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    /** The same gap on the read half: the bytes already left the asset when the bookkeeping rolled back. */
    @Test
    void aFailedAuditWriteAfterASuccessfulReadReturnsTheResultAndTicksTheGapCounter() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        probeUseCase.probe(OWNER, created.id(), NOW);
        AuditGapCounter gaps = new AuditGapCounter();
        ReadAssetFileUseCase failing = new ReadAssetFileUseCase(store, cipher, files, audit, brokenUnitOfWork(), gaps);

        TextFile file = failing.text(OWNER, created.id(), "/a.txt", NOW);

        assertEquals("hello\n", file.content(), "the host answered ok; the result is not hidden");
        assertTrue(
                audit.events.stream().noneMatch(e -> e.action().equals(ReadAssetFileUseCase.DOWNLOAD_ACTION)),
                "the transaction rolled the chain row back");
        assertEquals(1L, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    private static UnitOfWork brokenUnitOfWork() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
    }

    @Test
    void anObserverMayListButMayNotManage() {
        create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);

        assertEquals(
                1, list.page(OBSERVER, null, PageRequest.of(1, 20)).records().size());
        AuthorizationException refusal = assertThrows(
                AuthorizationException.class,
                () -> create.create(
                        OBSERVER, "edge-2", "10.0.0.2", 22, "ops", AssetCredentials.password("hunter2"), null, NOW));
        assertTrue(refusal.getMessage().contains("MANAGE_ASSETS"), refusal.getMessage());
    }

    @Test
    void deleteRemovesTheRowAndWritesTheEvent() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);

        delete.delete(OWNER, created.id(), NOW);

        assertTrue(store.find(TENANT, created.id()).isEmpty());
        assertEquals("asset.delete", audit.events.getLast().action());
    }

    @Test
    void fileReadsAskForReadFilesAndRecordTheDownloadWithoutTheContent() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        probeUseCase.probe(OWNER, created.id(), NOW);

        assertEquals(1, listFiles.list(OWNER, created.id(), "/").entries().size());
        assertEquals(
                "hello\n",
                readFileUseCase.text(OWNER, created.id(), "/a.txt", NOW).content());
        assertEquals(
                1,
                audit.events.stream()
                        .filter(e -> e.action().equals("file.download"))
                        .count());
        AuditEvent event = audit.events.getLast();
        assertEquals("asset/" + created.id(), event.target());
        assertTrue(event.detail().contains("path=/a.txt") && event.detail().contains("bytes=6"), event.detail());
        assertFalse(event.detail().contains("hello"), event.detail());

        assertThrows(AuthorizationException.class, () -> listFiles.list(OBSERVER, created.id(), "/"));
        assertThrows(AuthorizationException.class, () -> readFileUseCase.text(OBSERVER, created.id(), "/a.txt", NOW));
    }

    @Test
    void fileWritesAskForManageFilesAndRecordEveryVerbIncludingRefusals() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        probeUseCase.probe(OWNER, created.id(), NOW);

        writeFileUseCase.writeText(OWNER, created.id(), "/a.txt", "changed\n", "a".repeat(64), NOW);
        writeFileUseCase.upload(OWNER, created.id(), "/b.txt", Path.of("unused-by-the-fake"), false, NOW);
        writeFileUseCase.mkdir(OWNER, created.id(), "/newdir", NOW);
        writeFileUseCase.rename(OWNER, created.id(), "/newdir", "renamed", NOW);
        writeFileUseCase.delete(OWNER, created.id(), "/b.txt", false, NOW);
        files.conflictOnWrite = true;
        assertThrows(
                AssetFileConflictException.class,
                () -> writeFileUseCase.writeText(OWNER, created.id(), "/a.txt", "again\n", "a".repeat(64), NOW));

        List<String> actions = audit.events.stream().map(AuditEvent::action).toList();
        assertTrue(
                actions.containsAll(List.of("file.write", "file.upload", "file.mkdir", "file.rename", "file.delete")),
                actions.toString());
        AuditEvent refused = audit.events.getLast();
        assertEquals("file.write", refused.action());
        assertTrue(refused.detail().contains("outcome=failed reason=conflict"), refused.detail());
        assertFalse(refused.detail().contains("again"), refused.detail());

        assertThrows(
                AuthorizationException.class, () -> writeFileUseCase.mkdir(OBSERVER, created.id(), "/observer", NOW));
    }

    @Test
    void fileChmodAsksForManageFilesAndRecordsTheModeIncludingARefusal() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        probeUseCase.probe(OWNER, created.id(), NOW);

        writeFileUseCase.chmod(OWNER, created.id(), "/a.txt", "0640", NOW);
        assertEquals(0640, files.chmodMode);
        AuditEvent recorded = audit.events.getLast();
        assertEquals("file.chmod", recorded.action());
        assertTrue(
                recorded.detail().contains("path=/a.txt")
                        && recorded.detail().contains("outcome=ok")
                        && recorded.detail().contains("mode=0640"),
                recorded.detail());

        assertThrows(
                IllegalArgumentException.class,
                () -> writeFileUseCase.chmod(OWNER, created.id(), "/a.txt", "777", NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> writeFileUseCase.chmod(OWNER, created.id(), "/a.txt", "8777", NOW));
        assertEquals(
                1,
                audit.events.stream()
                        .filter(e -> e.action().equals("file.chmod"))
                        .count(),
                "a malformed mode is a malformed request, not an operation on the host");

        files.refuseChmod = true;
        assertThrows(
                AssetFileConflictException.class,
                () -> writeFileUseCase.chmod(OWNER, created.id(), "/a.txt", "0644", NOW));
        AuditEvent refused = audit.events.getLast();
        assertEquals("file.chmod", refused.action());
        assertTrue(refused.detail().contains("outcome=failed reason=conflict"), refused.detail());

        assertThrows(
                AuthorizationException.class,
                () -> writeFileUseCase.chmod(OBSERVER, created.id(), "/a.txt", "0644", NOW));
    }

    @Test
    void fileArchiveVerbsRecordTheirCountsAndAPartialExtractionSaysHowFarItGot() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        probeUseCase.probe(OWNER, created.id(), NOW);

        ExtractReport extracted = writeFileUseCase.extract(OWNER, created.id(), "/bundle.zip", "/srv", false, NOW);
        assertEquals(2, extracted.files());
        assertEquals(7, extracted.bytes());
        AuditEvent extractedEvent = audit.events.getLast();
        assertEquals("file.extract", extractedEvent.action());
        assertTrue(
                extractedEvent.detail().contains("path=/bundle.zip")
                        && extractedEvent.detail().contains("outcome=ok")
                        && extractedEvent.detail().contains("files=2")
                        && extractedEvent.detail().contains("bytes=7"),
                extractedEvent.detail());

        writeFileUseCase.compress(OWNER, created.id(), List.of("/a.txt", "/dir"), "/bundle.zip", true, NOW);
        AuditEvent compressed = audit.events.getLast();
        assertEquals("file.compress", compressed.action());
        assertTrue(
                compressed.detail().contains("path=/bundle.zip")
                        && compressed.detail().contains("outcome=ok")
                        && compressed.detail().contains("format=zip")
                        && compressed.detail().contains("replace=true"),
                compressed.detail());

        files.partialExtract = true;
        assertThrows(
                AssetFilePartialOperationException.class,
                () -> writeFileUseCase.extract(OWNER, created.id(), "/bundle.zip", "/srv", true, NOW));
        AuditEvent partial = audit.events.getLast();
        assertEquals("file.extract", partial.action());
        assertTrue(partial.detail().contains("outcome=failed reason=partial files=1"), partial.detail());

        int before = audit.events.size();
        assertThrows(
                IllegalArgumentException.class,
                () -> writeFileUseCase.compress(OWNER, created.id(), List.of(), "/bundle.zip", false, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> writeFileUseCase.compress(OWNER, created.id(), List.of("/a.txt"), "/bundle.tar", false, NOW));
        assertEquals(
                before,
                audit.events.size(),
                "an empty selection or a non-zip target is a malformed request, not an operation on the host");

        assertThrows(
                AuthorizationException.class,
                () -> writeFileUseCase.extract(OBSERVER, created.id(), "/bundle.zip", "/srv", false, NOW));
    }

    @Test
    void fileUseCasesRefuseAnotherTenantAndAMalformedPathWithoutWritingTheChain() {
        Asset created =
                create.create(OWNER, "edge-1", "10.0.0.1", 22, "ops", AssetCredentials.password("hunter2"), null, NOW);
        probeUseCase.probe(OWNER, created.id(), NOW);
        int before = audit.events.size();

        assertThrows(AssetNotFoundException.class, () -> listFiles.list(ELSEWHERE_OWNER, created.id(), "/"));
        assertThrows(
                AssetNotFoundException.class,
                () -> writeFileUseCase.delete(ELSEWHERE_OWNER, created.id(), "/a.txt", false, NOW));
        assertThrows(IllegalArgumentException.class, () -> listFiles.list(OWNER, created.id(), "relative"));
        assertEquals(
                before, audit.events.size(), "a missing asset or a malformed path is not an operation on the host");

        assertEquals("/a/b", AssetPath.normalize("/a//./b"));
        assertEquals("/", AssetPath.normalize("/a/.."));
        assertThrows(IllegalArgumentException.class, () -> AssetPath.normalize("/a\0b"));
        assertThrows(IllegalArgumentException.class, () -> AssetPath.normalize("relative"));
        assertTrue(AssetPath.parentOf("/") == null);
        assertEquals("/", AssetPath.parentOf("/a"));
        assertEquals("/a", AssetPath.parentOf("/a/b"));
    }

    private static final class FakeFileGateway implements AssetFileGateway {

        private boolean conflictOnWrite;
        private boolean refuseChmod;
        private boolean partialExtract;
        private int chmodMode = -1;

        @Override
        public Listing list(Asset asset, AssetCredentials credentials, String path) {
            return new Listing(
                    path,
                    AssetPath.parentOf(path),
                    List.of(new Entry("a.txt", "FILE", 6, NOW, "0644", "u", "g", null, true)));
        }

        @Override
        public TextFile readText(Asset asset, AssetCredentials credentials, String path) {
            return new TextFile(path, "hello\n", "a".repeat(64), 6, "0644", NOW, "u", "g");
        }

        @Override
        public Downloaded download(Asset asset, AssetCredentials credentials, String path, Path destination) {
            return new Downloaded(6, "a".repeat(64));
        }

        @Override
        public Written writeText(
                Asset asset, AssetCredentials credentials, String path, String content, String expectedSha256) {
            if (conflictOnWrite) {
                throw new AssetFileConflictException(path + " changed since it was read; read it again");
            }
            return new Written(path, content.length(), "b".repeat(64));
        }

        @Override
        public Written upload(Asset asset, AssetCredentials credentials, String path, Path source, boolean replace) {
            return new Written(path, 1, "c".repeat(64));
        }

        @Override
        public void mkdir(Asset asset, AssetCredentials credentials, String path) {}

        @Override
        public void rename(Asset asset, AssetCredentials credentials, String path, String newName) {}

        @Override
        public void delete(Asset asset, AssetCredentials credentials, String path, boolean recursive) {}

        @Override
        public void chmod(Asset asset, AssetCredentials credentials, String path, int mode) {
            if (refuseChmod) {
                throw new AssetFileConflictException(path + " refused by the fake");
            }
            chmodMode = mode;
        }

        @Override
        public ExtractReport extract(
                Asset asset, AssetCredentials credentials, String archivePath, String targetPath, boolean replace) {
            if (partialExtract) {
                throw new AssetFilePartialOperationException(1, new IllegalStateException("second entry failed"));
            }
            return new ExtractReport(2, 7);
        }

        @Override
        public Written compress(
                Asset asset, AssetCredentials credentials, List<String> paths, String targetPath, boolean replace) {
            return new Written(targetPath, 9, "d".repeat(64));
        }
    }

    private static final class InMemoryAssetStore implements AssetStore {

        private final Map<String, Asset> rows = new LinkedHashMap<>();

        @Override
        public PageResult<Asset> page(
                TenantId tenant, ResolvedScope scope, String callerId, String query, PageRequest request) {
            return PageSlices.of(list(tenant), asset -> scope.allows(asset.id(), null, callerId), request);
        }

        /** Not a port method: this is the double's own list, the one {@link #page} slices. */
        public List<Asset> list(TenantId tenant) {
            return rows.values().stream()
                    .filter(asset -> asset.tenant().equals(tenant))
                    .toList();
        }

        @Override
        public Optional<Asset> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(key(tenant, id)))
                    .filter(asset -> asset.tenant().equals(tenant));
        }

        @Override
        public void create(Asset asset) {
            rows.put(key(asset.tenant(), asset.id()), asset);
        }

        private boolean refuseNextUpdate;

        @Override
        public boolean update(Asset asset, Instant expectedUpdatedAt) {
            if (refuseNextUpdate) {
                refuseNextUpdate = false;
                return false;
            }
            Asset current = rows.get(key(asset.tenant(), asset.id()));
            if (current == null || !current.updatedAt().equals(expectedUpdatedAt)) {
                return false;
            }
            rows.put(key(asset.tenant(), asset.id()), asset);
            return true;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return rows.remove(key(tenant, id)) != null;
        }

        private static String key(TenantId tenant, UUID id) {
            return tenant + "/" + id;
        }
    }

    private static final class FakeCipher implements AssetSecretCipher {

        private final Map<String, AssetCredentials> opened = new HashMap<>();
        private int next = 1;

        @Override
        public SealedSecret seal(AssetCredentials credentials) {
            String text = "sealed-" + next++;
            opened.put(text, credentials);
            return new SealedSecret(text, 1);
        }

        @Override
        public AssetCredentials open(SealedSecret sealed) {
            return opened.get(sealed.ciphertext());
        }
    }
}
