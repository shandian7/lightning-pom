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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The Docker read payloads: what they refuse and what they copy.
 *
 * <p>These records are the only place a caller's list becomes the platform's answer, so the copy is the
 * claim that matters: an engine answer handed to one caller must not change under a later mutation of the
 * array that produced it, and a null field must fail at the edge rather than travel into a JSON body.
 */
class DockerProtocolTest {

    @Test
    void aRequestNeedsAnIdAndAResource() {
        assertThrows(NullPointerException.class, () -> new DockerListRequest(null, DockerResource.CONTAINERS));
        assertThrows(NullPointerException.class, () -> new DockerListRequest("r1", null));
        assertThrows(IllegalArgumentException.class, () -> new DockerListRequest("  ", DockerResource.CONTAINERS));

        assertEquals(DockerResource.VOLUMES, new DockerListRequest("r1", DockerResource.VOLUMES).resource());
    }

    @Test
    void aContainerRowRefusesMissingFieldsAndTheResultCopiesItsList() {
        assertThrows(NullPointerException.class, () -> new DockerContainersResult.Container(null, "n", "i", "s", "st"));
        assertThrows(NullPointerException.class, () -> new DockerContainersResult.Container("c", null, "i", "s", "st"));

        List<DockerContainersResult.Container> rows = new ArrayList<>();
        rows.add(new DockerContainersResult.Container("c1", "web", "nginx", "running", "Up"));
        DockerContainersResult result = new DockerContainersResult("r1", rows);
        rows.clear();

        assertEquals(1, result.containers().size(), "the result owns its list, not the caller's array");
        assertEquals("web", result.containers().getFirst().name());
    }

    @Test
    void imagesKeepTagsAndNeverShareTheArray() {
        List<String> tags = new ArrayList<>(List.of("nginx:1.27"));
        DockerImagesResult.Image image = new DockerImagesResult.Image("i1", tags, 1L, 2L);
        tags.add("other");

        assertEquals(List.of("nginx:1.27"), image.repoTags());
        assertEquals(1L, image.sizeBytes());
        assertEquals(2L, image.createdEpochSeconds());
        assertEquals("i1", image.id());
    }

    @Test
    void networksAndVolumesRefuseNullFields() {
        assertThrows(NullPointerException.class, () -> new DockerNetworksResult.Network(null, "n", "d", "s"));
        assertThrows(NullPointerException.class, () -> new DockerVolumesResult.Volume("v", null, "/m"));

        assertEquals("bridge", new DockerNetworksResult.Network("n1", "bridge", "bridge", "local").driver());
        assertEquals("/data", new DockerVolumesResult.Volume("v1", "local", "/data").mountpoint());
    }

    @Test
    void anActionNeedsAShapedContainerIdAndOnlyRemoveTakesForce() {
        assertThrows(
                NullPointerException.class,
                () -> new DockerActionRequest(null, DockerContainerAction.START, "c1", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerActionRequest(" ", DockerContainerAction.START, "c1", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerActionRequest("r1", DockerContainerAction.START, "", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerActionRequest("r1", DockerContainerAction.START, "a/b", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerActionRequest("r1", DockerContainerAction.START, "-rf", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerActionRequest("r1", DockerContainerAction.START, "c1", true));

        assertEquals("web-1", DockerActionRequest.requireContainerId("web-1"));
        assertEquals(
                DockerContainerAction.REMOVE,
                new DockerActionRequest("r1", DockerContainerAction.REMOVE, "c1", true).action());
    }

    @Test
    void anActionResultStillNamesTheRequestAndTheContainer() {
        assertThrows(NullPointerException.class, () -> new DockerActionResult("r1", null, "c1"));

        DockerActionResult done = new DockerActionResult("r1", DockerContainerAction.PAUSE, "c1");
        assertEquals("r1", done.requestId());
        assertEquals("c1", done.containerId());
    }

    @Test
    void aFailureNeedsBothHalves() {
        assertThrows(NullPointerException.class, () -> new DockerFailure(null, "reason"));
        assertThrows(NullPointerException.class, () -> new DockerFailure("r1", null));

        assertEquals("r1", new DockerFailure("r1", "the docker engine did not answer").requestId());
    }

    @Test
    void anImageReferenceIsBoundedBeforeItBecomesAnEngineArgument() {
        assertEquals(
                "registry.example.com:5000/team/app:1.27",
                DockerImageRef.require("registry.example.com:5000/team/app:1.27"));
        assertThrows(IllegalArgumentException.class, () -> DockerImageRef.require(null));
        assertThrows(IllegalArgumentException.class, () -> DockerImageRef.require(""));
        assertThrows(IllegalArgumentException.class, () -> DockerImageRef.require("-rf"));
        assertThrows(IllegalArgumentException.class, () -> DockerImageRef.require("nginx latest"));
        assertThrows(IllegalArgumentException.class, () -> DockerImageRef.require("a".repeat(513)));
    }

    @Test
    void anImageReferenceNamesItsRegistryByDockersOwnRule() {
        assertEquals("docker.io", DockerImageRef.registryHost("nginx:1.27"));
        assertEquals("docker.io", DockerImageRef.registryHost("library/nginx:1.27"));
        assertEquals("docker.io", DockerImageRef.registryHost("docker.io/library/nginx:1.27"));
        assertEquals("docker.io", DockerImageRef.registryHost("index.docker.io/library/nginx:1.27"));
        assertEquals("registry.example.com", DockerImageRef.registryHost("registry.example.com/team/app:1"));
        assertEquals("registry.example.com:5000", DockerImageRef.registryHost("registry.example.com:5000/team/app:1"));
        assertEquals("localhost", DockerImageRef.registryHost("localhost/app:1"));
        assertEquals("localhost:5000", DockerImageRef.registryHost("localhost:5000/app:1"));
        assertEquals(
                "registry.example.com",
                DockerImageRef.registryHost("REGISTRY.Example.COM/team/app:1"),
                "a registry is case-insensitive, and the normalized value is what a credential is keyed by");
        assertThrows(IllegalArgumentException.class, () -> DockerImageRef.registryHost("bad image"));
    }

    @Test
    void aPullRequestCarriesAnOptionalCredentialAndAProgressFrameIsAdvisory() {
        assertNull(new DockerPullRequest("r1", "nginx:1.27", null).auth());
        assertEquals(
                "ops",
                new DockerPullRequest("r1", "nginx:1.27", new DockerPullAuth("ops", "hunter2"))
                        .auth()
                        .username());
        assertThrows(IllegalArgumentException.class, () -> new DockerPullAuth(null, "hunter2"));
        assertThrows(IllegalArgumentException.class, () -> new DockerPullAuth("ops", ""));

        DockerPullRequest addressed = new DockerPullRequest(
                "r1", "registry.example.com/app:1", new DockerPullAuth("ops", "hunter2"), "registry.example.com");
        assertEquals("registry.example.com", addressed.registryHost());
        assertNull(
                new DockerPullRequest("r1", "registry.example.com/app:1", new DockerPullAuth("ops", "hunter2"))
                        .registryHost(),
                "an older control plane sends no address; a new agent still serves it");

        DockerPullProgress clipped = new DockerPullProgress("r1", "x".repeat(300), 2, 10);
        assertEquals(DockerPullProgress.MAX_STATUS_CHARS, clipped.status().length());
        assertThrows(IllegalArgumentException.class, () -> new DockerPullProgress("r1", "s", -1, 10));
        assertThrows(IllegalArgumentException.class, () -> new DockerPullRequest("r1", "bad image", null));
    }

    @Test
    void anImageRemovalNamesItsReferenceAndThePullResultDoesToo() {
        DockerImageRemoveRequest request = new DockerImageRemoveRequest("r1", "nginx:1.27", true);
        assertEquals(true, request.force());
        assertEquals("nginx:1.27", new DockerImageRemoveResult("r1", "nginx:1.27").image());
        assertThrows(IllegalArgumentException.class, () -> new DockerImageRemoveRequest("r1", "", false));
    }

    @Test
    void aLogOpenNamesItsRequestContainerTailAndFollowFlag() {
        assertThrows(NullPointerException.class, () -> new DockerLogOpen(null, "web-1", 10, false));
        assertThrows(NullPointerException.class, () -> new DockerLogOpen("r1", null, 10, false));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogOpen(" ", "web-1", 10, false));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogOpen("r1", "a/b", 10, false));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogOpen("r1", "-web", 10, false));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogOpen("r1", "web-1", 0, false));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogOpen("r1", "web-1", 1_001, false));

        DockerLogOpen open = new DockerLogOpen("r1", "web-1", 1_000, true);
        assertEquals("r1", open.requestId());
        assertEquals("web-1", open.containerId());
        assertEquals(1_000, open.tail());
        assertTrue(open.follow());
        assertEquals(1, DockerLogOpen.MIN_TAIL);
        assertEquals(1_000, DockerLogOpen.MAX_TAIL);
    }

    @Test
    void aLogChunkIsBoundedWellFormedTextWithASequenceThatStartsAtOne() {
        assertThrows(NullPointerException.class, () -> new DockerLogChunk(null, 1, "line"));
        assertThrows(NullPointerException.class, () -> new DockerLogChunk("r1", 1, null));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogChunk(" ", 1, "line"));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogChunk("r1", 0, "line"));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogChunk("r1", 1, ""));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerLogChunk("r1", 1, "x".repeat(DockerLogChunk.MAX_TEXT_CHARS + 1)));
        String loneHigh = String.valueOf(Character.MIN_HIGH_SURROGATE);
        String loneLow = String.valueOf(Character.MIN_LOW_SURROGATE);
        assertThrows(IllegalArgumentException.class, () -> new DockerLogChunk("r1", 1, loneHigh));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogChunk("r1", 1, loneLow));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogChunk("r1", 1, "ok" + loneHigh));

        DockerLogChunk chunk = new DockerLogChunk("r1", 7, "héllo\n");
        assertEquals("r1", chunk.requestId());
        assertEquals(7, chunk.sequence());
        assertEquals("héllo\n", chunk.text());
        assertEquals(
                DockerLogChunk.MAX_TEXT_CHARS,
                new DockerLogChunk("r1", 1, "x".repeat(DockerLogChunk.MAX_TEXT_CHARS))
                        .text()
                        .length(),
                "the limit is inclusive");
        assertEquals(
                "😀",
                new DockerLogChunk("r1", 1, "😀").text(),
                "a surrogate pair is well-formed UTF-8 text, not two unpaired halves");
    }

    @Test
    void aLogCloseSaysWhyItEndedAndACancelNamesItsStream() {
        assertThrows(NullPointerException.class, () -> new DockerLogClose(null, DockerLogCloseReason.COMPLETED));
        assertThrows(NullPointerException.class, () -> new DockerLogClose("r1", null));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogClose(" ", DockerLogCloseReason.CANCELLED));

        assertEquals(DockerLogCloseReason.CANCELLED, new DockerLogClose("r1", DockerLogCloseReason.CANCELLED).reason());

        assertThrows(NullPointerException.class, () -> new DockerLogCancel(null));
        assertThrows(IllegalArgumentException.class, () -> new DockerLogCancel(" "));
        assertEquals("r1", new DockerLogCancel("r1").requestId());

        assertEquals(
                List.of("COMPLETED", "CANCELLED"),
                Arrays.stream(DockerLogCloseReason.values()).map(Enum::name).toList(),
                "the close vocabulary is exactly the two ends an operator can see");
    }
}
