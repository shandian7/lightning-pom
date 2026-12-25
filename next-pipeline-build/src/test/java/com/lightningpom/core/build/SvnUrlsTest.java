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

class SvnUrlsTest {

    @Test
    void theSupportedSchemesNormalizeOnlyTheHostAndScheme() {
        assertEquals("https://svn.example.com/Acme/Trunk", SvnUrls.require(" https://SVN.Example.com/Acme/Trunk "));
        assertEquals("svn://svn.example.com/acme/trunk", SvnUrls.require("svn://SVN.Example.com/acme/trunk"));
        assertEquals(
                "svn+ssh://Deploy@svn.example.com/acme/trunk",
                SvnUrls.require("svn+ssh://Deploy@SVN.Example.com/acme/trunk"));
    }

    @Test
    void credentialsQueriesAndLocalSchemesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("https://u:p@svn.example.com/a"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("svn+ssh://u:p@svn.example.com/a"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("file:///tmp/repo"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("https://svn.example.com/a?x=1"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("https://svn.example.com/a b"));
        assertThrows(IllegalArgumentException.class, () -> SvnUrls.require("https:///no-host"));
    }
}
