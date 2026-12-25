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
package com.lightningpom.protocol;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Frame 82: the control plane offers one signed agent package. Everything the agent needs to refuse
 * cheaply travels here, before a byte of the package moves: the digest and signature it verifies against its
 * LOCAL trust anchor, plus a copy of the public key the control plane used. The copy is compared, never
 * trusted — a compromised control plane that sends its own key still fails the agent's local verification.
 *
 * <p>The package bytes ride the existing FILE_OPEN/FILE_CHUNK/FILE_CLOSE frames under the reserved
 * {@code upgrade} root. {@code transferId} is the id the agent pre-registers on accept, so the dispatcher
 * routes those chunks to the upgrade receiver instead of the tenant file face.
 */
public record AgentUpgradeOffer(
        String upgradeId,
        String transferId,
        String packageName,
        String toVersion,
        long sizeBytes,
        OpaqueBytes sha256,
        OpaqueBytes signature,
        OpaqueBytes publicKeyCopy) {

    public static final int MAX_ID_CHARS = 64;
    public static final int MAX_PACKAGE_NAME_CHARS = 255;
    public static final int MAX_VERSION_CHARS = 32;
    /** Ed25519 signatures are 64 raw bytes; the control plane decodes any base64 wrapping before sending. */
    public static final int SIGNATURE_BYTES = 64;
    /** An X.509 SubjectPublicKeyInfo for Ed25519 is 44 bytes (12-byte header + 32-byte key). */
    public static final int PUBLIC_KEY_BYTES = 44;

    private static final Pattern ID = Pattern.compile("[0-9a-fA-F-]{1," + MAX_ID_CHARS + "}");
    private static final Pattern VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+");

    public AgentUpgradeOffer {
        requireId(upgradeId, "upgradeId");
        requireId(transferId, "transferId");
        if (packageName == null || packageName.isBlank() || packageName.length() > MAX_PACKAGE_NAME_CHARS) {
            throw new IllegalArgumentException("packageName is required and bounded");
        }
        if (packageName.contains("/") || packageName.contains("\\") || packageName.contains("..")) {
            throw new IllegalArgumentException("packageName must be a bare file name");
        }
        WireText.requireNoControl(packageName, "packageName");
        if (toVersion == null
                || toVersion.length() > MAX_VERSION_CHARS
                || !VERSION.matcher(toVersion).matches()) {
            throw new IllegalArgumentException("toVersion must look like 1.2.3");
        }
        if (sizeBytes <= 0) {
            throw new IllegalArgumentException("sizeBytes must be positive");
        }
        Objects.requireNonNull(sha256, "sha256");
        if (sha256.length() != 32) {
            throw new IllegalArgumentException("the package digest must be a SHA-256");
        }
        Objects.requireNonNull(signature, "signature");
        if (signature.length() != SIGNATURE_BYTES) {
            throw new IllegalArgumentException("an Ed25519 signature is " + SIGNATURE_BYTES + " bytes");
        }
        Objects.requireNonNull(publicKeyCopy, "publicKeyCopy");
        if (publicKeyCopy.length() != PUBLIC_KEY_BYTES) {
            throw new IllegalArgumentException("an X.509 Ed25519 public key is " + PUBLIC_KEY_BYTES + " bytes");
        }
    }

    private static void requireId(String value, String field) {
        if (value == null || !ID.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " must be hex digits and dashes up to " + MAX_ID_CHARS);
        }
    }
}
