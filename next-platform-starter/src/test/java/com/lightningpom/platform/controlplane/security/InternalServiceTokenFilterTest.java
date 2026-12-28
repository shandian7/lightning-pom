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
package com.lightningpom.platform.controlplane.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The internal door: a peer with the shared token passes, a caller without it is refused, a rotation accepts
 * the previous token as well, and an unset token leaves the route open (the standalone posture) so an upgrade
 * cannot silently publish a door nobody configured.
 */
class InternalServiceTokenFilterTest {

    private final ErrorContractHandlers errors = new ErrorContractHandlers();

    @Test
    void aPeerWithTheTokenReachesTheInternalRoute() throws Exception {
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter("shared-secret", errors);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/anything");
        request.addHeader(InternalServiceTokenFilter.HEADER, "shared-secret");
        AtomicBoolean reached = new AtomicBoolean();

        filter.doFilter(request, new MockHttpServletResponse(), chainTo(reached));

        assertTrue(reached.get());
    }

    @Test
    void aCallerWithoutTheTokenIsRefusedWithTheContractShape() throws Exception {
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter("shared-secret", errors);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(
                new MockHttpServletRequest("POST", "/internal/anything"), response, chainTo(new AtomicBoolean()));

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("NOT_SIGNED_IN"));
    }

    @Test
    void aWrongTokenIsRefusedJustTheSame() throws Exception {
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter("shared-secret", errors);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/anything");
        request.addHeader(InternalServiceTokenFilter.HEADER, "not-the-secret");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chainTo(new AtomicBoolean()));

        assertEquals(401, response.getStatus());
    }

    @Test
    void aNonInternalRouteIsNotGated() throws Exception {
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter("shared-secret", errors);
        AtomicBoolean reached = new AtomicBoolean();

        filter.doFilter(
                new MockHttpServletRequest("GET", "/api/v1/ai/config"),
                new MockHttpServletResponse(),
                chainTo(reached));

        assertTrue(reached.get());
    }

    @Test
    void anUnsetTokenLeavesTheDoorOpen() throws Exception {
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter("", errors);
        AtomicBoolean reached = new AtomicBoolean();

        filter.doFilter(
                new MockHttpServletRequest("POST", "/internal/anything"),
                new MockHttpServletResponse(),
                chainTo(reached));

        assertTrue(reached.get());
    }

    @Test
    void aRotationAcceptsThePreviousTokenAsWellAsTheCurrentOne() throws Exception {
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter("new-secret", "old-secret", errors);
        assertTrue(reaches(filter, "new-secret"));
        assertTrue(reaches(filter, "old-secret"));
        assertFalse(reaches(filter, "other-secret"));
    }

    @Test
    void aPreviousTokenAloneStillGatesTheDoor() throws Exception {
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter("", "old-secret", errors);
        assertFalse(reaches(filter, ""));
        assertTrue(reaches(filter, "old-secret"));
    }

    @Test
    void theDoorPublishesAcceptedAndRejectedCounts() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter("shared-secret", null, errors, metrics);
        assertTrue(reaches(filter, "shared-secret"));
        assertFalse(reaches(filter, "wrong-secret"));

        assertEquals(
                1.0,
                registry.get(ControlPlaneMetrics.INTERNAL_CALLS)
                        .tag("outcome", "accepted")
                        .counter()
                        .count());
        assertEquals(
                1.0,
                registry.get(ControlPlaneMetrics.INTERNAL_CALLS)
                        .tag("outcome", "rejected")
                        .counter()
                        .count());
    }

    private boolean reaches(InternalServiceTokenFilter filter, String header) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/anything");
        if (!header.isEmpty()) {
            request.addHeader(InternalServiceTokenFilter.HEADER, header);
        }
        AtomicBoolean reached = new AtomicBoolean();
        filter.doFilter(request, new MockHttpServletResponse(), chainTo(reached));
        return reached.get();
    }

    private static FilterChain chainTo(AtomicBoolean reached) {
        return new FilterChain() {
            @Override
            public void doFilter(ServletRequest request, ServletResponse response)
                    throws IOException, ServletException {
                reached.set(true);
            }
        };
    }
}
