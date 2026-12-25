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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private MockHttpServletResponse doFilter(MockHttpServletRequest request) throws ServletException, IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void mintsAnIdWhenTheCallerSuppliesNoneAndEchoesIt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/agents");
        MockHttpServletResponse response = doFilter(request);
        String id = response.getHeader(RequestIdFilter.HEADER);
        assertTrue(id != null && !id.isBlank(), "a response carries the minted id");
        assertNull(MDC.get(RequestIdFilter.MDC_KEY), "the MDC is cleared once the request leaves");
    }

    @Test
    void propagatesAWellFormedCallerId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/agents");
        request.addHeader(RequestIdFilter.HEADER, "gateway-trace-123");
        MockHttpServletResponse response = doFilter(request);
        assertEquals("gateway-trace-123", response.getHeader(RequestIdFilter.HEADER));
    }

    @Test
    void refusesAnIdThatCouldForgeALogLine() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/agents");
        request.addHeader(RequestIdFilter.HEADER, "evil\r\ninjected");
        MockHttpServletResponse response = doFilter(request);
        String id = response.getHeader(RequestIdFilter.HEADER);
        assertNotEquals("evil\r\ninjected", id);
        assertTrue(id.chars().noneMatch(c -> c == '\r' || c == '\n'), "the echoed id carries no newline");
    }

    @Test
    void refusesAnOverlongId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/agents");
        request.addHeader(RequestIdFilter.HEADER, "x".repeat(65));
        MockHttpServletResponse response = doFilter(request);
        assertTrue(response.getHeader(RequestIdFilter.HEADER).length() <= 64);
    }

    @Test
    void theIdIsVisibleToTheChainWhileItRuns() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/agents");
        request.addHeader(RequestIdFilter.HEADER, "trace-abc");
        MockFilterChain chain = new MockFilterChain() {
            @Override
            public void doFilter(ServletRequest req, ServletResponse res) {
                assertEquals("trace-abc", MDC.get(RequestIdFilter.MDC_KEY));
            }
        };
        try {
            filter.doFilter(request, new MockHttpServletResponse(), chain);
        } catch (ServletException | IOException e) {
            throw new AssertionError(e);
        }
        assertNull(MDC.get(RequestIdFilter.MDC_KEY));
    }
}
