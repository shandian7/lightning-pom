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

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

class MetricsScrapeTokenFilterTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theConfiguredTokenAuthenticatesOnlyTheMetricsRead() throws Exception {
        MetricsScrapeTokenFilter filter = new MetricsScrapeTokenFilter("scrape-secret");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader("Authorization", "Bearer scrape-secret");
        Authentication[] seen = new Authentication[1];

        filter.doFilter(
                request,
                new MockHttpServletResponse(),
                (req, res) -> seen[0] = SecurityContextHolder.getContext().getAuthentication());

        assertSame("metrics-scraper", seen[0].getPrincipal());
        assertNull(
                SecurityContextHolder.getContext().getAuthentication(),
                "the scrape identity must not leak into the next request on this thread");
    }

    @Test
    void anUnsetTokenLeavesTheExistingSessionDoorAlone() throws Exception {
        MetricsScrapeTokenFilter filter = new MetricsScrapeTokenFilter("");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader("Authorization", "Bearer anything");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void aWrongTokenDoesNotAuthenticate() throws Exception {
        MetricsScrapeTokenFilter filter = new MetricsScrapeTokenFilter("scrape-secret");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader("Authorization", "Bearer wrong");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void anotherPathIsNotFilteredEvenWithTheToken() throws Exception {
        MetricsScrapeTokenFilter filter = new MetricsScrapeTokenFilter("scrape-secret");
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/ops/watch");
        request.addHeader("Authorization", "Bearer scrape-secret");

        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());

        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }
}
