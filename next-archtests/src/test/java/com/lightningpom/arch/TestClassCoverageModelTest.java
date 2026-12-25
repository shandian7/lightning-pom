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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The two judgements the coverage inventory makes about a source file, asked directly rather than through the
 * repository's own corpus. Both were whole-file questions before, and each answered a shape it could not see:
 * "@Test appears somewhere" counted a nested class JUnit never discovers, and a pattern was matched against the
 * bare file name so a package-qualified exclude never matched anything.
 *
 * <p>The corpus cannot witness either today - no file in the tree has that shape - so the fixtures are here.
 */
class TestClassCoverageModelTest {

    private static TestClassCoverageInventoryTest.Source model(Path dir, String name, String body) throws IOException {
        Path file = Files.writeString(dir.resolve(name), body);
        return TestClassCoverageInventoryTest.readSource("probe", file, name, true);
    }

    @Test
    void aTestInANestedClassWithoutNestedIsNotATestSurefireRuns(@TempDir Path dir) throws IOException {
        var source = model(dir, "HiddenTest.java", """
                package probe;
                import org.junit.jupiter.api.Test;
                class HiddenTest {
                    static class Inner {
                        @Test
                        void nothingDiscoversThis() {}
                    }
                }
                """);
        assertFalse(
                source.directTest(),
                "a non-@Nested inner class is a helper: counting its @Test lets a file run nothing and pass");
    }

    @Test
    void aTestInANestedClassWithNestedIsDiscovered(@TempDir Path dir) throws IOException {
        var source = model(dir, "ShownTest.java", """
                package probe;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                class ShownTest {
                    @Nested
                    class Inner {
                        @Test
                        void thisOneRuns() {}
                    }
                }
                """);
        assertTrue(source.directTest(), "@Nested is what makes an inner class a test container");
    }

    @Test
    void aTagOnAMethodOrANestedClassIsStillATagOfThatFile(@TempDir Path dir) throws IOException {
        var source = model(dir, "TaggedTest.java", """
                package probe;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                @Tag("outer-tag")
                class TaggedTest {
                    @Tag("method-tag")
                    @Test
                    void one() {}
                }
                """);
        assertEquals(
                Set.of("outer-tag", "method-tag"),
                source.tags(),
                "a tag below the class header used to be invisible to both tag claims");
    }

    @Test
    void anAnnotationCarryingBracesDoesNotHideTheTagWrittenBeforeIt(@TempDir Path dir) throws IOException {
        var source = model(dir, "BracedTest.java", """
                package probe;
                import org.junit.jupiter.api.Tag;
                import org.junit.jupiter.api.Test;
                import org.springframework.boot.test.context.SpringBootTest;
                @Tag("kept-tag")
                @SpringBootTest(properties = {"a=b"})
                class BracedTest {
                    @Test
                    void one() {}
                }
                """);
        assertTrue(
                source.tags().contains("kept-tag"),
                "the annotation block ends at a class-body boundary, not at the nearest brace: " + source.tags());
    }

    @Test
    void patternsMatchPathsSoAPackageQualifiedExcludeCanMatch() {
        assertTrue(TestClassCoverageInventoryTest.matches("com/x/exec/SmokeTest.java", "**/exec/*Test.java"));
        assertFalse(TestClassCoverageInventoryTest.matches("com/x/other/SmokeTest.java", "**/exec/*Test.java"));
        assertTrue(TestClassCoverageInventoryTest.matches("com/x/FooTest.java", "**/*Test.java"));
        assertTrue(
                TestClassCoverageInventoryTest.matches("FooTest.java", "**/*Test.java"),
                "**/ spans zero directories too, so a default include still matches a root-level file");
        assertTrue(TestClassCoverageInventoryTest.matches("com/x/TestFoo.java", "**/Test*.java"));
        assertFalse(TestClassCoverageInventoryTest.matches("com/x/FooTests.java", "**/*Test.java"));
    }
}
