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
package com.lightningpom.arch;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

/**
 * Guards the build's bootstrap integrity: the Maven wrapper distribution is pinned by a verified
 * SHA-256, and both Maven settings files (the CI mirror and the direct-Central fallback) are
 * well-formed XML. Removing the checksum or adding a floating mirror cannot pass silently.
 */
class MavenBootstrapInventoryTest {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private static final String EXPECTED_SHA256 = "5af3b743dd8b876b5c45da33b676251e5f1687712644abb4ee519ca56e1d89ce";

    @Test
    void wrapperDistributionIsPinnedByVerifiedChecksum() throws IOException {
        Path properties = RepoTree.root().resolve(".mvn/wrapper/maven-wrapper.properties");
        Map<String, String> values = new HashMap<>();
        for (String line : Files.readAllLines(properties, UTF_8)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            int split = line.indexOf('=');
            assertTrue(split > 0, "malformed wrapper property: " + line);
            values.put(
                    line.substring(0, split).trim(), line.substring(split + 1).trim());
        }
        String url = values.get("distributionUrl");
        assertTrue(
                url != null
                        && url.startsWith("https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.16/")
                        && url.endsWith("-bin.zip"),
                "distributionUrl must pin the verified Maven 3.9.16 release, got " + url);
        String sum = values.get("distributionSha256Sum");
        assertTrue(sum != null && SHA256.matcher(sum).matches(), "distributionSha256Sum must be a 64-hex SHA-256");
        assertEquals(EXPECTED_SHA256, sum, "wrapper checksum changed; verify the new distribution before updating");
    }

    @Test
    void mirrorAndCentralFallbackSettingsAreWellFormed() throws Exception {
        Path root = RepoTree.root();
        Document mirror = parse(root.resolve("tools/maven-settings.xml"));
        Document central = parse(root.resolve("tools/maven-settings-central.xml"));
        assertEquals(1, mirror.getElementsByTagName("mirror").getLength(), "CI settings must declare one mirror");
        assertEquals(
                0,
                central.getElementsByTagName("mirror").getLength(),
                "the fallback settings must go straight to Maven Central with no mirrors");
        assertTrue(Files.isRegularFile(root.resolve("tools/mvnw-with-fallback.sh")));
        assertTrue(
                Files.readString(root.resolve("tools/mvnw-with-fallback.sh"), UTF_8)
                        .contains("maven-settings-central.xml"),
                "the fallback helper must be able to select the direct-Central settings");
    }

    private static Document parse(Path file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        return factory.newDocumentBuilder().parse(file.toFile());
    }
}
