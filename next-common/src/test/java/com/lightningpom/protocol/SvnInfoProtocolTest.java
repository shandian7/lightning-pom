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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SvnInfoProtocolTest {

    @Test
    void theRequestCarriesTheUrlTheRefAndAConfiguredAnchor() {
        SvnInfoRequest request = new SvnInfoRequest(
                "poll-1",
                "https://svn.example.com/acme/trunk",
                "HEAD",
                new BuildAuth("svn-ops", "s3cret", null),
                "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n",
                30_000);

        assertEquals("HEAD", request.revision());
        assertTrue(request.toString().contains("configured"));
        assertFalse(request.toString().contains("s3cret"), "the credential stays redacted");
        assertFalse(request.toString().contains("BEGIN CERTIFICATE"), "the anchor is not logged as a certificate");
        assertNull(new SvnInfoRequest("poll-1", "svn://host/repo", null, null).revision());
        assertEquals(
                SvnInfoRequest.DEFAULT_TIMEOUT_MILLIS,
                new SvnInfoRequest("poll-1", "svn://host/repo", null, null).timeoutMillis());
    }

    @Test
    void theRequestRefusesBadSchemesAndRefs() {
        assertThrows(IllegalArgumentException.class, () -> request("file:///repo"));
        assertThrows(IllegalArgumentException.class, () -> request("https://u:p@host/repo"));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoRequest("poll-1", "svn://host/repo", "main", null, null, 30_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SvnInfoRequest("poll-1", "svn://host/repo", null, null, null, 999));
    }

    @Test
    void theResultCarriesExactlyOneOfARevisionOrAReason() {
        SvnInfoResult answered = SvnInfoResult.answered("poll-1", "42");
        assertTrue(answered.succeeded());
        assertEquals("42", answered.revision());
        assertNull(answered.failed());

        SvnInfoResult failed = SvnInfoResult.failed("poll-1", "SVN_AUTH_FAILED");
        assertFalse(failed.succeeded());
        assertEquals("SVN_AUTH_FAILED", failed.failed());

        assertThrows(IllegalArgumentException.class, () -> new SvnInfoResult("poll-1", null, null));
        assertThrows(IllegalArgumentException.class, () -> new SvnInfoResult("poll-1", "42", "SVN_FAILED"));
        assertThrows(IllegalArgumentException.class, () -> SvnInfoResult.answered("poll-1", "main"));
        assertThrows(IllegalArgumentException.class, () -> SvnInfoResult.failed("poll-1", "lower case"));
    }

    @Test
    void thePollFramesAreAppendedAfterTheSvnBuildFrame() {
        assertEquals(64, MsgType.SVN_INFO_REQUEST.code());
        assertEquals(65, MsgType.SVN_INFO_RESULT.code());
        assertEquals(MsgType.SVN_INFO_REQUEST, MsgType.fromCode(64));
        assertEquals(MsgType.SVN_INFO_RESULT, MsgType.fromCode(65));
    }

    private static SvnInfoRequest request(String url) {
        return new SvnInfoRequest("poll-1", url, null, null);
    }
}
