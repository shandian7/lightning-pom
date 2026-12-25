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
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The Swarm read payloads: what they refuse and what they copy.
 *
 * <p>The same claim the Docker payloads make, for the same reason: these records are where a manager's
 * engine answer becomes the platform's answer, so the copy is the claim that matters - an engine answer
 * handed to one caller must not change under a later mutation of the list that produced it, and a missing
 * field must fail at the edge rather than travel into a JSON body.
 */
class SwarmProtocolTest {

    @Test
    void aRequestNeedsAnIdAndAResource() {
        assertThrows(NullPointerException.class, () -> new SwarmListRequest(null, SwarmResource.NODES));
        assertThrows(NullPointerException.class, () -> new SwarmListRequest("r1", null));
        assertThrows(IllegalArgumentException.class, () -> new SwarmListRequest("  ", SwarmResource.NODES));

        assertEquals(SwarmResource.TASKS, new SwarmListRequest("r1", SwarmResource.TASKS).resource());
    }

    @Test
    void aNodeRowRefusesMissingFieldsAndTheResultCopiesItsList() {
        assertThrows(NullPointerException.class, () -> new SwarmNodesResult.Node(null, "n", "a", "s", "r", "v"));
        assertThrows(NullPointerException.class, () -> new SwarmNodesResult.Node("n1", null, "a", "s", "r", "v"));

        List<SwarmNodesResult.Node> rows = new ArrayList<>();
        rows.add(new SwarmNodesResult.Node("n1", "edge-1", "10.0.0.1:2377", "READY", "MANAGER", "ACTIVE"));
        SwarmNodesResult result = new SwarmNodesResult("r1", rows);
        rows.clear();

        assertEquals(1, result.nodes().size(), "the result owns its list, not the caller's array");
        assertEquals("edge-1", result.nodes().getFirst().name());
        assertEquals("MANAGER", result.nodes().getFirst().role());
    }

    @Test
    void aServiceRowKeepsItsModeAndItsNumberOfCopies() {
        assertThrows(NullPointerException.class, () -> new SwarmServicesResult.Service(null, "n", "i", "m", 1));
        assertThrows(NullPointerException.class, () -> new SwarmServicesResult.Service("s1", "n", "i", null, 1));

        SwarmServicesResult.Service service =
                new SwarmServicesResult.Service("s1", "web", "nginx:1.27", "REPLICATED", 3);
        assertEquals("REPLICATED", service.mode());
        assertEquals(3, service.replicas());
    }

    @Test
    void aTaskRowRefusesAMissingFieldAndKeepsBothStates() {
        assertThrows(NullPointerException.class, () -> new SwarmTasksResult.Task(null, "n", "s", "nd", "d", "s"));
        assertThrows(NullPointerException.class, () -> new SwarmTasksResult.Task("t1", "n", "s", "nd", null, "s"));

        SwarmTasksResult.Task task = new SwarmTasksResult.Task("t1", "web.1", "s1", "n1", "RUNNING", "RUNNING");
        assertEquals("RUNNING", task.desiredState());
        assertEquals("RUNNING", task.state());
    }

    /**
     * A removal carries the echo the server checks, and nothing else; a frame that smuggled an image or a
     * version past the removal would be a second intent hidden inside the first.
     */
    @Test
    void aRemovalNamesTheServiceAndEchoesItsNameAndCarriesNothingElse() {
        SwarmServiceActionRequest request =
                new SwarmServiceActionRequest("r1", SwarmServiceAction.REMOVE, "s1", "web", null, null);
        assertEquals(SwarmServiceAction.REMOVE, request.action());
        assertEquals("web", request.confirmName());
        assertThrows(
                NullPointerException.class, () -> new SwarmServiceActionRequest("r1", null, "s1", "web", null, null));
        assertThrows(
                NullPointerException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.REMOVE, null, "web", null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("  ", SwarmServiceAction.REMOVE, "s1", "web", null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.REMOVE, "s1", "  ", null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.REMOVE, "s1", "web", "nginx", null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.REMOVE, "s1", "web", null, 3L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.REMOVE, "../s", "web", null, null));
    }

    /**
     * An image update needs the new image, bounded as every engine argument is, and the version it was read
     * at: without the version two operators could overwrite each other without either seeing the other's edit.
     */
    @Test
    void anImageUpdateCarriesABoundedImageAndANonNegativeVersion() {
        SwarmServiceActionRequest request =
                new SwarmServiceActionRequest("r1", SwarmServiceAction.IMAGE_UPDATE, "s1", null, "nginx:1.27", 7L);
        assertEquals("nginx:1.27", request.image());
        assertEquals(7L, request.version());
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest(
                        "r1", SwarmServiceAction.IMAGE_UPDATE, "s1", null, "nginx ; rm -rf /", 7L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.IMAGE_UPDATE, "s1", null, "nginx", null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.IMAGE_UPDATE, "s1", null, "nginx", -1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.IMAGE_UPDATE, "s1", "web", "nginx", 7L));
    }

    @Test
    void anActionResultOwnsItsActionAndService() {
        SwarmServiceActionResult result = new SwarmServiceActionResult("r1", SwarmServiceAction.REMOVE, "s1");
        assertEquals(SwarmServiceAction.REMOVE, result.action());
        assertEquals("s1", result.serviceId());
        assertThrows(NullPointerException.class, () -> new SwarmServiceActionResult("r1", null, "s1"));
        assertThrows(
                NullPointerException.class, () -> new SwarmServiceActionResult("r1", SwarmServiceAction.REMOVE, null));
    }

    /**
     * The cluster half of the action frame: the action names which argument group is present, and a frame that
     * mixed the two halves is refused before it travels. This is the same rule the service actions state, on
     * the other side of the same frame.
     */
    @Test
    void aClusterActionCarriesItsOwnGroupAndRefusesTheServiceHalf() {
        SwarmClusterActionArgs init = SwarmClusterActionArgs.init("10.0.0.1:2377", null, false, true);
        SwarmServiceActionRequest request =
                new SwarmServiceActionRequest("r1", SwarmServiceAction.INIT, null, null, null, null, init);
        assertEquals(SwarmServiceAction.INIT, request.action());
        assertEquals("10.0.0.1:2377", request.cluster().listenAddr());

        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.INIT, "svc-1", null, null, null, init));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.INIT, null, null, null, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionRequest("r1", SwarmServiceAction.REMOVE, "s1", "web", null, null, init));
    }

    /** Each cluster action refuses the fields that belong to another one. */
    @Test
    void adjacentClusterActionsCannotBorrowEachOthersArguments() {
        assertThrows(
                IllegalArgumentException.class,
                () -> SwarmClusterActionArgs.init(null, null, false, null).validateFor(SwarmServiceAction.INIT));
        assertThrows(
                IllegalArgumentException.class,
                () -> SwarmClusterActionArgs.join(List.of(), "SWMTKN-1-abc", null, null, true)
                        .validateFor(SwarmServiceAction.JOIN));
        assertThrows(
                IllegalArgumentException.class,
                () -> SwarmClusterActionArgs.join(List.of("10.0.0.2:2377"), null, null, null, true)
                        .validateFor(SwarmServiceAction.JOIN));
        assertThrows(
                IllegalArgumentException.class,
                () -> SwarmClusterActionArgs.leave("swarm-1", null).validateFor(SwarmServiceAction.LEAVE));
        assertThrows(
                IllegalArgumentException.class,
                () -> SwarmClusterActionArgs.removeNode("node-1", "node-2")
                        .validateFor(SwarmServiceAction.REMOVE_NODE));
        assertThrows(
                IllegalArgumentException.class,
                () -> SwarmClusterActionArgs.updateNode("node-1", null, null)
                        .validateFor(SwarmServiceAction.UPDATE_NODE));
        assertThrows(
                IllegalArgumentException.class,
                () -> SwarmClusterActionArgs.updateNode("node-1", "SLEEP", null)
                        .validateFor(SwarmServiceAction.UPDATE_NODE));
        assertThrows(
                IllegalArgumentException.class,
                () -> SwarmClusterActionArgs.init(null, null, false, true).validateFor(SwarmServiceAction.REMOVE));

        SwarmClusterActionArgs update = SwarmClusterActionArgs.updateNode("node-1", "DRAIN", "WORKER");
        update.validateFor(SwarmServiceAction.UPDATE_NODE);
        assertEquals("DRAIN", update.availability());
    }

    /** A node action answers the node; the swarm-level actions answer no object at all. */
    @Test
    void aClusterResultNamesTheNodeItTouchedOrNoObject() {
        SwarmServiceActionResult removed =
                new SwarmServiceActionResult("r1", SwarmServiceAction.REMOVE_NODE, null, "node-1");
        assertEquals("node-1", removed.nodeId());
        assertEquals(null, removed.serviceId());

        SwarmServiceActionResult left = new SwarmServiceActionResult("r1", SwarmServiceAction.LEAVE, null, null);
        assertEquals(null, left.nodeId());

        assertThrows(
                NullPointerException.class,
                () -> new SwarmServiceActionResult("r1", SwarmServiceAction.REMOVE_NODE, null, null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionResult("r1", SwarmServiceAction.INIT, null, "node-1"));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceActionResult("r1", SwarmServiceAction.INIT, "svc-1", null));
    }

    /**
     * A swarm log request names a service or a task and bounds the tail; the id becomes an engine path segment,
     * so the same id shape the action frames apply is applied here before the request travels.
     */
    @Test
    void aSwarmLogRequestNamesItsTargetAndBoundsItsTail() {
        SwarmLogOpen open = new SwarmLogOpen("r1", SwarmLogTarget.SERVICE, "svc-1", 50, true);
        assertEquals(SwarmLogTarget.SERVICE, open.target());
        assertEquals("svc-1", open.targetId());
        assertEquals(50, open.tail());
        assertEquals(true, open.follow());
        assertEquals(SwarmLogTarget.TASK, SwarmLogTarget.valueOf("TASK"), "the wire spelling is the enum name");

        assertThrows(NullPointerException.class, () -> new SwarmLogOpen("r1", null, "svc-1", 50, true));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmLogOpen("r1", SwarmLogTarget.SERVICE, "../svc", 50, true));
        assertThrows(
                IllegalArgumentException.class, () -> new SwarmLogOpen("r1", SwarmLogTarget.SERVICE, "svc-1", 0, true));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmLogOpen("r1", SwarmLogTarget.TASK, "task-1", 1001, true));
    }

    /**
     * The failure vocabulary is two codes and no more: a machine that cannot answer and an engine that
     * refused are different facts with different next steps, and a third code would be a sentence the
     * control plane has to guess a status for.
     */
    @Test
    void theFailureVocabularyIsTwoCodesAndBothEndsShareThem() {
        assertEquals(2, SwarmFailureReason.values().length);
        assertEquals("SWARM_UNAVAILABLE", SwarmFailureReason.SWARM_UNAVAILABLE.name());
        assertEquals("SWARM_REJECTED", SwarmFailureReason.SWARM_REJECTED.name());
        assertEquals(
                SwarmFailureReason.SWARM_UNAVAILABLE,
                SwarmFailureReason.valueOf("SWARM_UNAVAILABLE"),
                "the wire spelling is the enum's name, so neither end has a second table");
    }
}
