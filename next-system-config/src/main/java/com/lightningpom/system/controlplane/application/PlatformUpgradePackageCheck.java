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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.core.port.ReleasePackageStore;
import com.lightningpom.core.system.ReleaseInfo;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/** Signature download and digest-resolution helpers for a staged platform release package. */
final class PlatformUpgradePackageCheck {

    /** A digest sidecar is one short line; anything larger is not one and must not be read into a string. */
    private static final long MAX_DIGEST_BYTES = 4096;

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-fA-F]{64}");

    private PlatformUpgradePackageCheck() {}

    static void downloadSignature(ReleasePackageStore packages, ReleaseInfo release, Path target) {
        // Every channel keeps the signature beside the package as `<packageName>.sig`.
        packages.download(release.downloadUrl() + ".sig", target);
    }

    /**
     * The digest the package claims. The local directory computes it while listing, so its metadata always
     * carries one; a remote channel (Gitee's release JSON has no sha256 field) does not, and the release then
     * publishes the same value as {@code <packageName>.sha256} beside the signature.
     *
     * <p>A missing sidecar is not a failure - the Ed25519 signature is the mandatory check - but a malformed
     * one is: silently ignoring it would turn a corrupted publication into a skipped check.
     */
    static String expectedDigest(
            ReleasePackageStore packages, ReleaseInfo release, Path staging, PlatformUpgradeInstallation installation)
            throws IOException {
        String declared = release.sha256() == null ? "" : release.sha256().trim();
        if (!declared.isEmpty()) {
            return declared;
        }
        Path sidecar = installation.sidecar(staging, release.packageName());
        if (!packages.downloadIfPresent(release.downloadUrl() + ".sha256", sidecar)) {
            return "";
        }
        if (!Files.isRegularFile(sidecar) || Files.size(sidecar) > MAX_DIGEST_BYTES) {
            throw new IllegalStateException("the package's .sha256 is not a bounded digest file");
        }
        String text = Files.readString(sidecar).trim();
        String digest = text.isEmpty() ? "" : text.split("\\s+", 2)[0];
        if (!SHA256_HEX.matcher(digest).matches()) {
            throw new IllegalStateException("the package's .sha256 does not carry a SHA-256 digest");
        }
        return digest;
    }
}
