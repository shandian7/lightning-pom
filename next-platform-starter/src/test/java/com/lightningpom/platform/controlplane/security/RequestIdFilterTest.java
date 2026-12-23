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
