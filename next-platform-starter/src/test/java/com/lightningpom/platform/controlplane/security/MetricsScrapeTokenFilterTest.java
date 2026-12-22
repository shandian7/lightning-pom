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
