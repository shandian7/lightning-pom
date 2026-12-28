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

import com.lightningpom.asset.client.UpgradePackage;
import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.AgentUpgradePackageSource;
import com.lightningpom.core.port.ReleasePackageStore;
import com.lightningpom.core.system.PackageCompatibility;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseChannelException;
import com.lightningpom.core.system.ReleaseInfo;
import com.lightningpom.protocol.AgentUpgradeOffer;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The agent upgrade package read from the release channel: the newest agent release supplies the version, the
 * bytes and the detached signature, so an operator never types a version and the bytes are the ones the
 * channel published. Nothing is fetched until a precheck or a drive asks, and the fetch happens once per
 * process - a push can take minutes, and the package must not change underneath it.
 *
 * <p>Failures here are refusals with a reason, not transport exceptions: the precheck turns them into the
 * answer an operator reads, and "the channel could not be read" must never surface as a 500.
 */
public final class ChannelAgentUpgradePackage implements AgentUpgradePackageSource {

    private final ReleaseChannel channel;
    private final ReleasePackageStore packages;
    private final Path spool;
    private final PublicKey trust;
    private final String minVersion;
    private final AtomicReference<Cached> cached = new AtomicReference<>();
    private final Object loadLock = new Object();

    public ChannelAgentUpgradePackage(
            ReleaseChannel channel, ReleasePackageStore packages, Path spool, PublicKey trust, String minVersion) {
        this.channel = channel;
        this.packages = packages;
        this.spool = spool;
        this.trust = trust;
        this.minVersion = minVersion;
    }

    @Override
    public String version() {
        return load().version();
    }

    @Override
    public byte[] bytes() {
        return read(load().packageFile());
    }

    @Override
    public byte[] signature() {
        return read(load().signatureFile());
    }

    @Override
    public String packageName() {
        return load().packageName();
    }

    @Override
    public String sha256Hex(byte[] bytes) {
        return UpgradePackage.sha256(bytes);
    }

    @Override
    public boolean verify(byte[] bytes, byte[] signature) {
        return UpgradePackage.verify(bytes, signature, trust);
    }

    @Override
    public String minVersion() {
        return minVersion;
    }

    @Override
    public Optional<PackageCompatibility> compatibility() {
        // Read from the package bytes, so the answer is the one the signature covers. A package that carries
        // no declaration answers empty and the caller applies no range gate.
        return PackageCompatibility.read(read(load().packageFile()));
    }

    @Override
    public int compareVersions(String left, String right) {
        return AgentVersions.compare(left, right);
    }

    @Override
    public AgentUpgradeOffer offer(
            String upgradeId, String transferId, String toVersion, byte[] bytes, byte[] signature) {
        byte[] key = trust == null ? new byte[0] : trust.getEncoded();
        return new AgentUpgradeOffer(
                upgradeId,
                transferId,
                packageName(),
                toVersion,
                bytes.length,
                OpaqueBytes.of(HexFormat.of().parseHex(UpgradePackage.sha256(bytes))),
                OpaqueBytes.of(signature),
                OpaqueBytes.of(key));
    }

    private Cached load() {
        Cached current = cached.get();
        if (current != null) {
            return current;
        }
        synchronized (loadLock) {
            current = cached.get();
            if (current != null) {
                return current;
            }
            ReleaseInfo info;
            try {
                info = channel.latest("agent")
                        .orElseThrow(
                                () -> new IllegalArgumentException("the release channel carries no agent package"));
            } catch (ReleaseChannelException refused) {
                throw new IllegalArgumentException("the release channel could not be read: " + refused.getMessage());
            }
            if (!AgentVersions.isValid(info.version())) {
                throw new IllegalArgumentException("the channel's agent release is not a version: " + info.version());
            }
            try {
                Files.createDirectories(spool);
                Path packageFile = spool.resolve(info.packageName());
                Path signatureFile = spool.resolve(info.packageName() + ".sig");
                packages.download(info.downloadUrl(), packageFile);
                packages.download(info.downloadUrl() + ".sig", signatureFile);
                Cached made = new Cached(info.version(), info.packageName(), packageFile, signatureFile);
                cached.set(made);
                return made;
            } catch (RuntimeException refused) {
                return Failures.rethrow(refused);
            } catch (Exception refused) {
                throw new IllegalArgumentException("the agent package could not be fetched: " + refused.getMessage());
            }
        }
    }

    private static byte[] read(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException unreadable) {
            throw new IllegalArgumentException("the agent package could not be read: " + unreadable.getMessage());
        }
    }

    private record Cached(String version, String packageName, Path packageFile, Path signatureFile) {}
}
