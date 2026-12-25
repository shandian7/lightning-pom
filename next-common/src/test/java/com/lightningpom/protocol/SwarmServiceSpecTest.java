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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The full service spec and its upsert frames: what they refuse at the edge and what they copy.
 *
 * <p>The value of a typed spec is that a bad field is refused here, before a frame is sent and long before an
 * engine could accept half a service. Each field group has its own bound; a test that removes one of those
 * checks has to go red, which is why the "refuses" cases are written out rather than inferred from the record.
 */
class SwarmServiceSpecTest {

    private static SwarmServiceSpec spec() {
        return spec(
                List.of("TZ=UTC"),
                List.of(new SwarmServiceSpec.Volume(
                        "/srv/web", "/data", SwarmServiceSpec.Volume.MountType.BIND, true)));
    }

    private static SwarmServiceSpec spec(List<String> env, List<SwarmServiceSpec.Volume> volumes) {
        return new SwarmServiceSpec(
                "web",
                SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                3,
                "nginx:1.27",
                null,
                List.of("--http-port=80"),
                List.of("/bin/sh"),
                env,
                volumes,
                new SwarmServiceSpec.Resources(
                        new SwarmServiceSpec.ResourceSpec(500_000_000L, 256L * 1024 * 1024),
                        new SwarmServiceSpec.ResourceSpec(100_000_000L, 64L * 1024 * 1024)),
                new SwarmServiceSpec.Endpoint(
                        SwarmServiceSpec.Endpoint.ResolutionMode.VIP,
                        List.of(new SwarmServiceSpec.Port(
                                80,
                                8080,
                                SwarmServiceSpec.Port.Protocol.TCP,
                                SwarmServiceSpec.Port.PublishMode.INGRESS))),
                new SwarmServiceSpec.UpdatePolicy(
                        SwarmServiceSpec.UpdatePolicy.FailureAction.ROLLBACK,
                        SwarmServiceSpec.UpdatePolicy.UpdateOrder.STOP_FIRST,
                        2L,
                        1_000_000_000L,
                        0.5,
                        5_000_000_000L),
                null);
    }

    @Test
    void aFullSpecKeepsEveryFieldGroupImmobil() {
        SwarmServiceSpec spec = spec();
        assertEquals("web", spec.name());
        assertEquals(SwarmServiceSpec.SwarmServiceMode.REPLICATED, spec.mode());
        assertEquals(3, spec.replicas());
        assertEquals("nginx:1.27", spec.image());
        assertEquals(List.of("TZ=UTC"), spec.env());
        assertEquals(1, spec.volumes().size());
        assertEquals(500_000_000L, spec.resources().limits().nanoCpus());
        assertEquals(8080, spec.endpoint().ports().getFirst().publishedPort());
        assertEquals(
                SwarmServiceSpec.UpdatePolicy.FailureAction.ROLLBACK,
                spec.update().failureAction());

        List<String> mutable = new ArrayList<>(List.of("one"));
        SwarmServiceSpec withArgs = new SwarmServiceSpec(
                "web",
                SwarmServiceSpec.SwarmServiceMode.GLOBAL,
                0,
                "nginx",
                null,
                mutable,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
        mutable.add("two");
        assertEquals(List.of("one"), withArgs.args(), "the spec owns its lists, not the caller's array");
        assertThrows(UnsupportedOperationException.class, () -> withArgs.args().add("three"));
    }

    @Test
    void aSpecRefusesAnUnboundedOrContradictoryField() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        null,
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        1,
                        "nginx",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "../web",
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        1,
                        "nginx",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "web",
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        1,
                        "nginx ; rm -rf /",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
        // A global service has no replica count, and a replicated one cannot run zero copies.
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "web",
                        SwarmServiceSpec.SwarmServiceMode.GLOBAL,
                        2,
                        "nginx",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "web",
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        0,
                        "nginx",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "web",
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        10_001,
                        "nginx",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "web",
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        1,
                        "nginx",
                        null,
                        List.of("x".repeat(1025)),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "web",
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        1,
                        "nginx",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new SwarmServiceSpec.Endpoint(
                                SwarmServiceSpec.Endpoint.ResolutionMode.VIP,
                                List.of(new SwarmServiceSpec.Port(
                                        0,
                                        8080,
                                        SwarmServiceSpec.Port.Protocol.TCP,
                                        SwarmServiceSpec.Port.PublishMode.HOST))),
                        null,
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "web",
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        1,
                        "nginx",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new SwarmServiceSpec.UpdatePolicy(null, null, null, null, 1.5, null),
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SwarmServiceSpec(
                        "web",
                        SwarmServiceSpec.SwarmServiceMode.REPLICATED,
                        1,
                        "nginx",
                        null,
                        null,
                        null,
                        null,
                        null,
                        new SwarmServiceSpec.Resources(new SwarmServiceSpec.ResourceSpec(-1, 0), null),
                        null,
                        null,
                        null));
    }

    @Test
    void aCreateCarriesNoIdOrVersionAndAnUpdateCarriesBoth() {
        SwarmServiceUpsertRequest create = new SwarmServiceUpsertRequest("r1", null, null, spec());
        assertTrue(create.isCreate());
        assertThrows(IllegalArgumentException.class, () -> new SwarmServiceUpsertRequest("r1", null, 3L, spec()));
        assertThrows(NullPointerException.class, () -> new SwarmServiceUpsertRequest("r1", null, null, null));

        SwarmServiceUpsertRequest update = new SwarmServiceUpsertRequest("r1", "svc-1", 7L, spec());
        assertFalse(update.isCreate());
        assertEquals("svc-1", update.serviceId());
        assertEquals(7L, update.version());
        assertThrows(IllegalArgumentException.class, () -> new SwarmServiceUpsertRequest("r1", "svc-1", null, spec()));
        assertThrows(IllegalArgumentException.class, () -> new SwarmServiceUpsertRequest("r1", "svc-1", -1L, spec()));
        assertThrows(IllegalArgumentException.class, () -> new SwarmServiceUpsertRequest("r1", "../svc", 1L, spec()));
    }

    @Test
    void envAnswersToTheSamePolicyAsEveryOtherEnvironment() {
        assertThrows(
                IllegalArgumentException.class,
                () -> spec(List.of("LIGHTNINGPOM_SERVER=x"), List.of()),
                "the platform's own prefix is not a peer's to set");
        assertThrows(
                IllegalArgumentException.class,
                () -> spec(List.of("not a name=x"), List.of()),
                "an environment name is a shell-safe name");
        assertEquals(
                List.of("A=1", "BARE"),
                spec(List.of("A=1", "BARE"), List.of()).env(),
                "a legal list, including a bare name the engine fills, is handed back unchanged");
    }

    @Test
    void aBindSourceIsAnAbsoluteHostPath() {
        assertThrows(
                IllegalArgumentException.class,
                () -> spec(
                        List.of("TZ=UTC"),
                        List.of(new SwarmServiceSpec.Volume(
                                "srv/web", "/data", SwarmServiceSpec.Volume.MountType.BIND, false))),
                "a relative bind is resolved against the daemon's working directory, which differs per host");
        assertEquals(
                1,
                spec(
                                List.of("TZ=UTC"),
                                List.of(new SwarmServiceSpec.Volume(
                                        "/srv/web", "/data", SwarmServiceSpec.Volume.MountType.BIND, false)))
                        .volumes()
                        .size(),
                "an absolute bind source is accepted");
    }

    @Test
    void anUpsertResultNamesTheServiceAndSaysWhetherItWasCreated() {
        SwarmServiceUpsertResult result = new SwarmServiceUpsertResult("r1", "svc-1", true);
        assertTrue(result.created());
        assertEquals("svc-1", result.serviceId());
        assertThrows(NullPointerException.class, () -> new SwarmServiceUpsertResult("r1", null, true));
    }
}
