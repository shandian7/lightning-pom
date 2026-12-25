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
package com.lightningpom.contract.support;

/** Test-only bridges from asset-operations' full types to the pipeline service's read-only ports. */
public final class ContractAdapters {

    private ContractAdapters() {}

    public static com.lightningpom.pipeline.client.ScriptStore scriptStore(
            com.lightningpom.asset.core.script.ScriptStore delegate) {
        return (tenant, id) ->
                delegate.find(tenant, id).map(s -> new com.lightningpom.pipeline.client.Script(s.id(), s.kind()));
    }

    public static com.lightningpom.pipeline.client.CommandRunStore commandRunStore(
            com.lightningpom.asset.core.command.CommandRunStore delegate) {
        return (tenant, id) -> delegate.find(tenant, id).map(ContractAdapters::commandRun);
    }

    public static com.lightningpom.pipeline.client.CommandRun commandRun(
            com.lightningpom.asset.core.command.CommandRun run) {
        return new com.lightningpom.pipeline.client.CommandRun(
                run.id(),
                run.commandId(),
                run.status(),
                run.failureReason(),
                run.exitCode(),
                run.stdoutBytes(),
                run.stderrBytes());
    }

    public static com.lightningpom.core.port.ReleaseBackupStore releaseBackupStore(
            com.lightningpom.core.port.ReleaseBackupStore delegate) {
        return new com.lightningpom.core.port.ReleaseBackupStore() {
            @Override
            public java.nio.file.Path groundFor(java.util.UUID a, java.util.UUID b, String c) {
                return delegate.groundFor(a, b, c);
            }

            @Override
            public String referenceFor(java.util.UUID a, java.util.UUID b, String c) {
                return delegate.referenceFor(a, b, c);
            }

            @Override
            public java.nio.file.Path resolve(String r) {
                return delegate.resolve(r);
            }

            @Override
            public boolean hasRoomFor(long bytes) {
                return delegate.hasRoomFor(bytes);
            }

            @Override
            public void discardRelease(java.util.UUID r) {
                delegate.discardRelease(r);
            }
        };
    }

    public static com.lightningpom.pipeline.core.port.ReleaseFilePusher releaseFilePusher(
            com.lightningpom.core.usecase.PushFileUseCase delegate) {
        return (caller,
                tenant,
                agent,
                transferId,
                rootId,
                relativePath,
                sizeBytes,
                sha256Hex,
                replaceExisting,
                now,
                content) -> {
            java.nio.file.Path temp = null;
            try {
                temp = java.nio.file.Files.createTempFile("contract-release-push-", ".bin");
                java.nio.file.Files.write(temp, content);
                delegate.push(
                        caller,
                        tenant,
                        agent,
                        new com.lightningpom.core.port.FilePushGateway.FilePush(
                                transferId.toString(),
                                temp,
                                rootId,
                                relativePath,
                                sizeBytes,
                                com.lightningpom.protocol.OpaqueBytes.fromHex(sha256Hex),
                                replaceExisting),
                        now);
            } catch (java.io.IOException failed) {
                throw new java.io.UncheckedIOException(failed);
            } finally {
                if (temp != null) {
                    try {
                        java.nio.file.Files.deleteIfExists(temp);
                    } catch (java.io.IOException ignored) {
                        temp.toFile().deleteOnExit();
                    }
                }
            }
        };
    }

    public static com.lightningpom.pipeline.client.PullFileUseCase pullFile(
            com.lightningpom.asset.core.usecase.PullFileUseCase delegate) {
        return new com.lightningpom.pipeline.client.PullFileUseCase() {
            @Override
            public com.lightningpom.core.port.FilePullGateway.Pulled pull(
                    com.lightningpom.core.security.Principal caller,
                    com.lightningpom.core.TenantId tenant,
                    com.lightningpom.core.AgentId id,
                    com.lightningpom.core.port.FilePullGateway.FilePull pull,
                    java.time.Instant now) {
                return delegate.pull(caller, tenant, id, pull, now);
            }

            @Override
            public com.lightningpom.core.port.FilePullGateway.Pulled pullFromRunner(
                    com.lightningpom.core.security.Principal caller,
                    com.lightningpom.core.TenantId tenant,
                    com.lightningpom.core.AgentId id,
                    com.lightningpom.core.port.FilePullGateway.FilePull pull,
                    java.time.Instant now) {
                return delegate.pullFromRunner(caller, tenant, id, pull, now);
            }
        };
    }

    public static com.lightningpom.pipeline.client.TransferSpool transferSpool(
            com.lightningpom.asset.controlplane.transfer.TransferSpool delegate) {
        return new com.lightningpom.pipeline.client.TransferSpool() {
            @Override
            public java.nio.file.Path allocateDownload(String transferId) {
                return delegate.allocateDownload(transferId);
            }

            @Override
            public void discard(java.nio.file.Path file) {
                delegate.discard(file);
            }
        };
    }
}
