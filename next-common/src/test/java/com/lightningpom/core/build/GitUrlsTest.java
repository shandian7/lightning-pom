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
package com.lightningpom.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** The one URL shape a repository row may hold: https or ssh, never a credential inside the address. */
class GitUrlsTest {

    @Test
    void anHttpsUrlIsAcceptedAndItsHostLowerCased() {
        assertEquals(
                "https://git.example.com/acme/widget.git",
                GitUrls.require("  https://Git.Example.com/acme/widget.git  "));
        assertEquals(
                "https://git.example.com:8443/acme/widget.git",
                GitUrls.require("https://git.example.com:8443/acme/widget.git"));
    }

    @Test
    void bothSshSpellingsAreAccepted() {
        assertEquals(
                "git@git.example.com:acme/widget.git",
                GitUrls.require("git@Git.Example.com:acme/widget.git"),
                "the host lower-cases so the same repository spelled twice lands on one row");
        assertEquals(
                "ssh://git@git.example.com/acme/widget.git",
                GitUrls.require("ssh://git@Git.Example.com/acme/widget.git"));
    }

    /**
     * The ssh form used to lower-case the whole authority, user included - and SSH names are
     * case-sensitive, so {@code Git@} and {@code git@} are two different login identities and the
     * normalization silently pointed the clone at an account that may not exist. The scp form has always
     * kept the user's case; both spellings now apply the one rule: only the host lower-cases.
     */
    @Test
    void anSshUserKeepsItsCaseTheWayTheScpFormAlwaysHas() {
        assertEquals(
                "ssh://Git@git.example.com/acme/widget.git",
                GitUrls.require("ssh://Git@Git.Example.com/acme/widget.git"),
                "the transport user is a login identity, not a scheme or an address");
        assertEquals(
                "Git@git.example.com:acme/widget.git",
                GitUrls.require("Git@Git.Example.com:acme/widget.git"),
                "the scp form's existing rule, pinned beside the ssh form it now matches");
    }

    /**
     * One rule across both spellings: the same repository written twice in the two accepted shapes
     * normalizes to the same user and the same host, so neither spelling is a second, quieter rule. The
     * two spellings stay distinct keys - they always have, V47 keys the row on the url as written - but
     * what the transport will actually dial agrees between them.
     */
    @Test
    void bothSpellingsNormalizeTheSameRepositoryToTheSameUserAndHost() {
        String sshForm = GitUrls.require("ssh://Git@Git.Example.com/acme/widget.git");
        String scpForm = GitUrls.require("Git@Git.Example.com:acme/widget.git");

        assertEquals(
                "Git",
                sshForm.substring("ssh://".length(), sshForm.indexOf('@')),
                "the ssh form's user is the login the operator wrote");
        assertEquals("Git", scpForm.substring(0, scpForm.indexOf('@')), "the scp form's user is the same login");
        assertEquals(
                "git.example.com",
                sshForm.substring(sshForm.indexOf('@') + 1, sshForm.indexOf('/', "ssh://".length())),
                "the ssh form's host lower-cases");
        assertEquals(
                "git.example.com",
                scpForm.substring(scpForm.indexOf('@') + 1, scpForm.indexOf(':')),
                "the scp form's host lower-cases the same way");
    }

    @Test
    void aUrlThatCarriesCredentialsIsRefusedInsteadOfStored() {
        assertThrows(IllegalArgumentException.class, () -> GitUrls.require("https://ops:hunter2@git.example.com/a"));
        assertThrows(IllegalArgumentException.class, () -> GitUrls.require("https://ops@git.example.com/a"));
    }

    /**
     * The ssh authority has the same rule as the https one. {@code ssh://user:password@host/path} is not a
     * transport login: the colon makes the user info a credential, which would otherwise be stored on the row,
     * copied into the audit detail and handed to the runner as the clone address. The passwordless
     * {@code ssh://user@host/path} spelling stays accepted.
     */
    @Test
    void anSshUserInfoCarryingAPasswordIsRefused() {
        assertThrows(
                IllegalArgumentException.class,
                () -> GitUrls.require("ssh://ops:hunter2@git.example.com/acme/widget.git"));
        assertThrows(
                IllegalArgumentException.class,
                () -> GitUrls.require("ssh://ops:hunter2@git.example.com:2222/acme/widget.git"));
        assertEquals(
                "ssh://ops@git.example.com/acme/widget.git",
                GitUrls.require("ssh://ops@git.example.com/acme/widget.git"),
                "a user without a password is the transport login the ssh form has always accepted");
    }

    @Test
    void anythingElseIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> GitUrls.require("ftp://git.example.com/a"));
        assertThrows(IllegalArgumentException.class, () -> GitUrls.require("git.example.com/acme"));
        assertThrows(IllegalArgumentException.class, () -> GitUrls.require("https://git.example.com/a b"));
        assertThrows(IllegalArgumentException.class, () -> GitUrls.require("   "));
        assertThrows(IllegalArgumentException.class, () -> GitUrls.require(null));
        assertThrows(IllegalArgumentException.class, () -> GitUrls.require("https://" + "a".repeat(600)));
    }
}
