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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.agent.AgentVersions;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;

/**
 * The version ledger and the one version source must agree.
 *
 * <p>The ledger is what the update centre shows as release notes, so a version the pom has moved to and the
 * ledger has not is a release nobody can explain - the exact gap the version-bump gate exists to close. This
 * checks the cheap half mechanically: every row is a real version, the rows ascend, and the newest row is the
 * root pom's version.
 */
class VersionLedgerInventoryTest {

    @Test
    void theLedgerAscendsAndEndsAtTheRootVersion() throws IOException {
        List<String> versions = new ArrayList<>();
        for (String line : RepoTree.read(RepoTree.root().resolve("next-archtests/version-ledger.tsv"))
                .split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            String[] columns = line.split("\t", -1);
            assertEquals(3, columns.length, "ledger row is not three columns: " + line);
            if ("version".equals(columns[0].trim())) {
                continue; // the header row
            }
            assertTrue(AgentVersions.isValid(columns[0].trim()), "not a version: " + columns[0]);
            versions.add(columns[0].trim());
        }
        assertTrue(versions.size() >= 1, "the ledger is empty");
        for (int index = 1; index < versions.size(); index++) {
            assertTrue(
                    AgentVersions.compare(versions.get(index), versions.get(index - 1)) > 0,
                    "the ledger does not ascend at " + versions.get(index));
        }
        assertEquals(rootVersion(), versions.getLast(), "the ledger is behind the root pom");
    }

    private static String rootVersion() throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            Path pom = RepoTree.root().resolve("pom.xml");
            Document document =
                    factory.newDocumentBuilder().parse(new InputSource(new StringReader(RepoTree.read(pom))));
            return directChildVersion(document.getDocumentElement());
        } catch (Exception refused) {
            throw new IOException("cannot read the root pom version: " + refused.getMessage(), refused);
        }
    }

    /** The root pom's own {@code <version>}, not a dependency's and not a parent's. */
    private static String directChildVersion(Element root) {
        for (int index = 0; index < root.getChildNodes().getLength(); index++) {
            Node node = root.getChildNodes().item(index);
            if (node.getNodeType() == Node.ELEMENT_NODE && "version".equals(node.getNodeName())) {
                return node.getTextContent().trim();
            }
        }
        throw new IllegalStateException("the root pom has no <project><version>");
    }
}
