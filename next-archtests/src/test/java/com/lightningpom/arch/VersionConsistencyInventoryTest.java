package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.agent.AgentVersions;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

/**
 * The one version source and the sixteen literals that must agree with it.
 *
 * <p>{@code ${project.version}} derives the delivery's artifact names, its release directory and the VERSION
 * file, so a submodule whose {@code <parent><version>} drifted does not fail the build - it ships a jar whose
 * name and release directory say one thing while the reactor built another. The upgrade centre compares the
 * running component's version against a release tag, so this drift is also what would make "check for updates"
 * answer for the wrong binary.
 *
 * <p>The check reads XML rather than grepping: a pom carries many {@code <version>} elements (the parent's,
 * the project's, every dependency's), and only the parent block of a submodule is the field under test. A
 * regex cannot tell them apart; a {@code getElementsByTagName("version")} sweep cannot either.
 */
class VersionConsistencyInventoryTest {

    private static final int EXPECTED_MODULES = 15;

    @Test
    void theRootVersionIsTheOnlySourceAndEveryModuleAgrees() throws Exception {
        Path root = RepoTree.root();
        Document rootDocument = parse(root.resolve("pom.xml"));
        String rootVersion = directChild(rootDocument.getDocumentElement(), "version");
        assertNotNull(rootVersion, "the root pom has no <project><version> - it is the version source");
        assertTrue(
                AgentVersions.isValid(rootVersion),
                "the root version '" + rootVersion + "' is not a version the upgrade centre understands");

        List<String> modules = moduleNames(rootDocument);
        assertTrue(
                modules.size() >= EXPECTED_MODULES,
                "the root pom declares " + modules.size() + " modules, below the " + EXPECTED_MODULES
                        + " this was built against - the reader is broken, not the reactor");

        List<String> drift = new ArrayList<>();
        for (String module : modules) {
            Path pom = root.resolve(module).resolve("pom.xml");
            assertTrue(Files.isRegularFile(pom), "module " + module + " has no pom.xml");
            Document document = parse(pom);
            Element parent = singleParent(document);
            assertNotNull(parent, module + " does not declare the reactor parent");
            String declared = directChild(parent, "version");
            if (declared == null) {
                drift.add(module + " has no <parent><version>");
            } else if (!declared.equals(rootVersion)) {
                drift.add(module + " declares " + declared + ", root declares " + rootVersion);
            } else if (!AgentVersions.isValid(declared)) {
                drift.add(module + " declares '" + declared + "', which is not a version");
            }
        }
        assertEquals(List.of(), drift, "module versions drifted from the root: " + drift);
    }

    private static Document parse(Path file) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // The poms carry no DTD; refusing to fetch one keeps the check offline and deterministic.
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            return factory.newDocumentBuilder().parse(new InputSource(new StringReader(RepoTree.read(file))));
        } catch (Exception refused) {
            throw new IOException("cannot parse " + file + ": " + refused.getMessage(), refused);
        }
    }

    private static Element singleParent(Document document) {
        NodeList parents = document.getElementsByTagName("parent");
        return parents.getLength() == 1 ? (Element) parents.item(0) : null;
    }

    private static List<String> moduleNames(Document rootDocument) {
        NodeList modules = rootDocument.getElementsByTagName("module");
        List<String> names = new ArrayList<>();
        for (int index = 0; index < modules.getLength(); index++) {
            String name = modules.item(index).getTextContent().trim();
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names;
    }

    /** The text of a direct element child; a nested {@code <version>} is not this element's version. */
    private static String directChild(Element parent, String name) {
        NodeList children = parent.getChildNodes();
        for (int index = 0; index < children.getLength(); index++) {
            Node node = children.item(index);
            if (node.getNodeType() == Node.ELEMENT_NODE && name.equals(node.getNodeName())) {
                return node.getTextContent().trim();
            }
        }
        return null;
    }
}
