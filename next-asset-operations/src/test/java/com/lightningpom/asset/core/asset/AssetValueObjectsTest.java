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
package com.lightningpom.asset.core.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import org.junit.jupiter.api.Test;

/**
 * The two value objects an asset path and its credential pass through before anything reaches a host.
 *
 * <p>{@link AssetCredentials} is the one place the exactly-one-of rule is decided, and {@link AssetPath} is
 * the one place a remote path becomes safe to send over SFTP. Both are cheap to check here and expensive to
 * discover at a host: a credential with two secrets reaches a login that picks one silently, and a path that
 * kept {@code ..} names a file the operator did not ask for. The use-case tests use these objects as fixture
 * building blocks, so without this class the invariants themselves have no direct assertion.
 */
class AssetValueObjectsTest {

    @Test
    void credentialsCarryExactlyOneSecret() {
        AssetCredentials byPassword = AssetCredentials.password("hunter2");
        assertEquals(AssetAuthType.PASSWORD, byPassword.authType());
        assertNull(byPassword.privateKey());
        assertNull(byPassword.passphrase());

        AssetCredentials byKey = AssetCredentials.privateKey("-----BEGIN PRIVATE KEY-----", "p4ss");
        assertEquals(AssetAuthType.KEY, byKey.authType());
        assertNull(byKey.password());
        assertEquals("p4ss", byKey.passphrase());
    }

    @Test
    void neitherBothSecretsNorNeitherIsAccepted() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new AssetCredentials("hunter2", "-----BEGIN PRIVATE KEY-----", null),
                "a password and a key at once is ambiguous");

        assertThrows(
                IllegalArgumentException.class,
                () -> new AssetCredentials(null, null, null),
                "credentials with no secret cannot authenticate");

        assertThrows(
                IllegalArgumentException.class,
                () -> new AssetCredentials(null, null, "orphan-passphrase"),
                "no secret at all is still the first rule to fire");
    }

    @Test
    void aPassphraseOnlyBelongsToAKey() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new AssetCredentials("hunter2", null, "passphrase"),
                "a password has no key to decrypt with a passphrase");
    }

    @Test
    void credentialsNeverRenderTheirSecret() {
        String rendered = AssetCredentials.password("hunter2").toString();
        assertTrue(rendered.contains("redacted"));
        assertTrue(!rendered.contains("hunter2"));
    }

    @Test
    void aRemotePathIsAbsoluteAndNormalised() {
        assertEquals("/", AssetPath.normalize(null));
        assertEquals("/", AssetPath.normalize(""));
        assertEquals("/etc/hosts", AssetPath.normalize("/etc/hosts"));
        assertEquals("/etc/hosts", AssetPath.normalize("/etc//./hosts"));
        assertEquals("/srv/app", AssetPath.normalize("/srv/data/../app"));
        assertEquals("/", AssetPath.normalize("/.."));
        assertEquals("/", AssetPath.normalize("/a/../.."));
    }

    @Test
    void aRelativePathOrAnInvisibleCharacterIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> AssetPath.normalize("etc/hosts"));
        assertThrows(IllegalArgumentException.class, () -> AssetPath.normalize("/etc/hosts\n"));
        assertThrows(IllegalArgumentException.class, () -> AssetPath.normalize("/etc/hosts\r"));
        assertThrows(IllegalArgumentException.class, () -> AssetPath.normalize("/etc\0/hosts"));
    }

    @Test
    void theParentOfANormalisedPathIsNormalisedToo() {
        assertNull(AssetPath.parentOf("/"));
        assertEquals("/", AssetPath.parentOf("/etc"));
        assertEquals("/etc", AssetPath.parentOf("/etc/hosts"));
        assertEquals("/srv/app", AssetPath.parentOf("/srv/app/file"));
    }
}
