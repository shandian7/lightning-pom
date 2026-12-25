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
package com.lightningpom.asset.controlplane.application;

import static com.lightningpom.asset.core.asset.AssetFileGateway.Downloaded;
import static com.lightningpom.asset.core.asset.AssetFileGateway.Written;
import static com.lightningpom.core.port.FilePullGateway.FilePull;
import static com.lightningpom.core.port.FilePullGateway.Pulled;
import static com.lightningpom.core.port.FilePushGateway.FilePush;
import static com.lightningpom.core.port.FilePushGateway.Pushed;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.asset.controlplane.transfer.TransferSpool;
import com.lightningpom.asset.controlplane.transfer.UploadTooLargeException;
import com.lightningpom.asset.core.usecase.PullFileUseCase;
import com.lightningpom.asset.core.usecase.ReadAssetFileUseCase;
import com.lightningpom.asset.core.usecase.WriteAssetFileUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The application boundary the two file faces now share: landing and measuring, holding and taking back.
 *
 * <p>What is proven here is the lifecycle, because that is what the controllers stopped owning: the bytes are on
 * the control plane's disk while the use case runs, the numbers handed to it are the file's own, and the spool is
 * empty afterwards whether the operation succeeded, was refused, or the response died halfway. The route-level
 * behavior is covered by the two HTTP suites; this is the object they now share.
 */
class FileStreamServiceTest {

    private static final byte[] CONTENT =
            "one file crossing the control plane boundary\n".repeat(64).getBytes(StandardCharsets.UTF_8);

    private static final Instant NOW = Instant.parse("2026-11-13T09:00:00Z");

    private static final Principal CALLER = new Principal("account-1", TenantId.STANDALONE, Set.of(Role.OWNER));

    private static final AgentId AGENT = new AgentId(UUID.randomUUID());

    private final PushFileUseCase pushFile = mock(PushFileUseCase.class);

    private final PullFileUseCase pullFile = mock(PullFileUseCase.class);

    private final WriteAssetFileUseCase writeAssetFile = mock(WriteAssetFileUseCase.class);

    private final ReadAssetFileUseCase readAssetFile = mock(ReadAssetFileUseCase.class);

    private FileStreamService service(Path spoolDirectory, long maxBytes) {
        return new FileStreamService(
                new TransferSpool(spoolDirectory, maxBytes), pushFile, pullFile, writeAssetFile, readAssetFile);
    }

    @Test
    void anUploadIsMeasuredOnDiskBeforeTheUseCaseSeesItAndIsTakenBackAfterwards(@TempDir Path spoolDirectory)
            throws IOException {
        FileStreamService service = service(spoolDirectory, 1_000_000);
        AtomicReference<Path> spooled = new AtomicReference<>();
        when(pushFile.push(eq(CALLER), eq(TenantId.STANDALONE), eq(AGENT), any(FilePush.class), eq(NOW)))
                .thenAnswer(call -> {
                    FilePush request = call.getArgument(3);
                    spooled.set(request.source());
                    assertTrue(
                            request.source().startsWith(spoolDirectory.resolve("uploads")),
                            request.source().toString());
                    assertArrayEquals(CONTENT, Files.readAllBytes(request.source()));
                    assertEquals(CONTENT.length, request.sizeBytes());
                    assertEquals(sha256Hex(CONTENT), request.sha256().toHex());
                    return new Pushed(request.transferId(), request.sizeBytes(), request.sha256());
                });

        Pushed pushed = service.push(
                CALLER,
                TenantId.STANDALONE,
                AGENT,
                null,
                "apps",
                "deploy/app.jar",
                false,
                new ByteArrayInputStream(CONTENT),
                NOW);

        assertEquals(CONTENT.length, pushed.sizeBytes());
        assertEquals(sha256Hex(CONTENT), pushed.sha256().toHex());
        assertFalse(Files.exists(spooled.get()), "the upload is not kept after the agent has it");
        assertEquals(Listing.EMPTY, uploads(spoolDirectory), "nothing may stay in the upload spool");
    }

    @Test
    void aSuppliedTransferIdIsAResumeAndTheIdIsNotMintedAgain(@TempDir Path spoolDirectory) {
        FileStreamService service = service(spoolDirectory, 1_000_000);
        when(pushFile.resume(eq(CALLER), eq(TenantId.STANDALONE), eq(AGENT), any(FilePush.class), eq(NOW)))
                .thenAnswer(call -> {
                    FilePush request = call.getArgument(3);
                    assertEquals("known-transfer", request.transferId());
                    return new Pushed(request.transferId(), request.sizeBytes(), request.sha256());
                });

        service.push(
                CALLER,
                TenantId.STANDALONE,
                AGENT,
                "known-transfer",
                "apps",
                "deploy/app.jar",
                true,
                new ByteArrayInputStream(CONTENT),
                NOW);

        verify(pushFile).resume(eq(CALLER), eq(TenantId.STANDALONE), eq(AGENT), any(FilePush.class), eq(NOW));
        verify(pushFile, never()).push(any(), any(), any(), any(), any());
    }

    @Test
    void anUploadPastTheCeilingIsRefusedBeforeAnyUseCaseRuns(@TempDir Path spoolDirectory) {
        FileStreamService service = service(spoolDirectory, 64);

        assertThrows(
                UploadTooLargeException.class,
                () -> service.push(
                        CALLER,
                        TenantId.STANDALONE,
                        AGENT,
                        null,
                        "apps",
                        "big.bin",
                        false,
                        new ByteArrayInputStream(CONTENT),
                        NOW));

        verify(pushFile, never()).push(any(), any(), any(), any(), any());
        assertTrue(uploads(spoolDirectory).isEmpty(), "a refused upload leaves no partial behind");
    }

    @Test
    void anEmptyPartIsRefusedRatherThanDeclared(@TempDir Path spoolDirectory) {
        FileStreamService service = service(spoolDirectory, 1_000_000);

        assertThrows(
                IllegalArgumentException.class,
                () -> service.push(
                        CALLER,
                        TenantId.STANDALONE,
                        AGENT,
                        null,
                        "apps",
                        "nothing.bin",
                        false,
                        new ByteArrayInputStream(new byte[0]),
                        NOW));

        verify(pushFile, never()).push(any(), any(), any(), any(), any());
    }

    @Test
    void aDownloadIsDeliveredAndItsSpoolFileTakenBack(@TempDir Path spoolDirectory) throws IOException {
        FileStreamService service = service(spoolDirectory, 1_000_000);
        AtomicReference<Path> published = new AtomicReference<>();
        when(pullFile.pull(eq(CALLER), eq(TenantId.STANDALONE), eq(AGENT), any(FilePull.class), eq(NOW)))
                .thenAnswer(call -> {
                    FilePull request = call.getArgument(3);
                    Files.write(request.destination(), CONTENT);
                    published.set(request.destination());
                    return new Pulled(request.destination(), CONTENT.length, OpaqueBytes.of(sha256(CONTENT)));
                });

        FileStreamService.Download download =
                service.pullFromAgent(CALLER, TenantId.STANDALONE, AGENT, "apps", "logs/app.log", NOW);

        assertEquals(CONTENT.length, download.sizeBytes());
        assertEquals(sha256Hex(CONTENT), download.sha256().toHex());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.deliver(download, out);

        assertArrayEquals(CONTENT, out.toByteArray());
        assertFalse(Files.exists(published.get()), "a delivered download leaves no copy on the spool");
    }

    @Test
    void aDownloadWhoseResponseDiedHalfwayStillTakesItsSpoolFileBack(@TempDir Path spoolDirectory) throws IOException {
        FileStreamService service = service(spoolDirectory, 1_000_000);
        AtomicReference<Path> published = new AtomicReference<>();
        when(pullFile.pull(eq(CALLER), eq(TenantId.STANDALONE), eq(AGENT), any(FilePull.class), eq(NOW)))
                .thenAnswer(call -> {
                    FilePull request = call.getArgument(3);
                    Files.write(request.destination(), CONTENT);
                    published.set(request.destination());
                    return new Pulled(request.destination(), CONTENT.length, OpaqueBytes.of(sha256(CONTENT)));
                });
        FileStreamService.Download download =
                service.pullFromAgent(CALLER, TenantId.STANDALONE, AGENT, "apps", "logs/app.log", NOW);

        assertThrows(IOException.class, () -> service.deliver(download, new DyingAfterOneByte()));

        assertFalse(Files.exists(published.get()), "a hung-up response must not pin the file on the platform's disk");
    }

    @Test
    void anAssetDownloadIsServedThroughTheSameSpool(@TempDir Path spoolDirectory) throws IOException {
        FileStreamService service = service(spoolDirectory, 1_000_000);
        UUID assetId = UUID.randomUUID();
        AtomicReference<Path> published = new AtomicReference<>();
        when(readAssetFile.download(eq(CALLER), eq(assetId), eq("/hello.txt"), any(Path.class), eq(NOW)))
                .thenAnswer(call -> {
                    Path destination = call.getArgument(3);
                    Files.write(destination, CONTENT);
                    published.set(destination);
                    return new Downloaded(CONTENT.length, sha256Hex(CONTENT));
                });

        FileStreamService.Download download = service.pullFromAsset(CALLER, assetId, "/hello.txt", NOW);

        assertEquals(CONTENT.length, download.sizeBytes());
        assertEquals(sha256Hex(CONTENT), download.sha256().toHex());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.deliver(download, out);

        assertArrayEquals(CONTENT, out.toByteArray());
        assertFalse(Files.exists(published.get()));
    }

    @Test
    void anAssetRefusalLeavesNoHalfWrittenDestination(@TempDir Path spoolDirectory) throws IOException {
        FileStreamService service = service(spoolDirectory, 1_000_000);
        UUID assetId = UUID.randomUUID();
        AtomicReference<Path> published = new AtomicReference<>();
        when(readAssetFile.download(eq(CALLER), eq(assetId), eq("/big.txt"), any(Path.class), eq(NOW)))
                .thenAnswer(call -> {
                    Path destination = call.getArgument(3);
                    Files.write(destination, new byte[] {1, 2, 3});
                    published.set(destination);
                    throw new IllegalStateException("the SFTP channel died mid-copy");
                });

        assertThrows(IllegalStateException.class, () -> service.pullFromAsset(CALLER, assetId, "/big.txt", NOW));

        assertFalse(Files.exists(published.get()), "a refused asset read takes its destination back");
        assertTrue(pulls(spoolDirectory).isEmpty(), "no published file is left for the age sweep to find");
    }

    @Test
    void anAssetUploadIsMeasuredAndTakenBack(@TempDir Path spoolDirectory) throws IOException {
        FileStreamService service = service(spoolDirectory, 1_000_000);
        UUID assetId = UUID.randomUUID();
        AtomicReference<Path> spooled = new AtomicReference<>();
        when(writeAssetFile.upload(eq(CALLER), eq(assetId), eq("/note.txt"), any(Path.class), eq(true), eq(NOW)))
                .thenAnswer(call -> {
                    Path source = call.getArgument(3);
                    spooled.set(source);
                    assertArrayEquals(CONTENT, Files.readAllBytes(source));
                    return new Written("/note.txt", CONTENT.length, sha256Hex(CONTENT));
                });

        Written written = service.upload(CALLER, assetId, "/note.txt", true, new ByteArrayInputStream(CONTENT), NOW);

        assertEquals(CONTENT.length, written.size());
        assertEquals(sha256Hex(CONTENT), written.sha256());
        assertFalse(Files.exists(spooled.get()), "the upload is not kept after the host has it");
        assertEquals(Listing.EMPTY, uploads(spoolDirectory));
    }

    private static List<String> uploads(Path spoolDirectory) {
        return Listing.of(spoolDirectory.resolve("uploads"));
    }

    private static List<String> pulls(Path spoolDirectory) {
        return Listing.of(spoolDirectory.resolve("pulls"));
    }

    private static String sha256Hex(byte[] content) {
        return HexFormat.of().formatHex(sha256(content));
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    /** One byte, then the client is gone - the shape a browser tab closing takes at the servlet's OutputStream. */
    private static final class DyingAfterOneByte extends OutputStream {

        private int written;

        @Override
        public void write(int value) throws IOException {
            if (written++ > 0) {
                throw new IOException("the client hung up");
            }
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            if (length > 0) {
                write(bytes[offset]);
                if (length > 1) {
                    throw new IOException("the client hung up");
                }
            }
        }
    }

    /** The names in one spool directory, sorted, with a missing directory reading as empty. */
    private static final class Listing {

        static final List<String> EMPTY = List.of();

        static List<String> of(Path directory) {
            if (!Files.isDirectory(directory)) {
                return EMPTY;
            }
            try (Stream<Path> entries = Files.list(directory)) {
                return entries.map(entry -> entry.getFileName().toString())
                        .sorted()
                        .toList();
            } catch (IOException unreadable) {
                throw new IllegalStateException(unreadable);
            }
        }
    }
}
