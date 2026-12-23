package com.lightningpom.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/** The shared internal-call header and refusal contract used by every service's client adapters. */
class RemoteCallTest {

    @Test
    void identifyWritesTenantUserAndSortedRoles() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        HttpHeaders headers = new HttpHeaders();
        RemoteCall.identify(headers, new Principal("user-1", tenant, Set.of(Role.OPERATOR, Role.OWNER)));

        assertEquals(tenant.value().toString(), headers.getFirst(RemoteCall.TENANT_HEADER));
        assertEquals("user-1", headers.getFirst(RemoteCall.USER_HEADER));
        assertEquals("OPERATOR,OWNER", headers.getFirst(RemoteCall.ROLES_HEADER));
    }

    @Test
    void identifyLeavesHeadersUntouchedForAnObserver() {
        HttpHeaders headers = new HttpHeaders();
        RemoteCall.identify(headers, null);
        assertTrue(headers.isEmpty());
    }

    @Test
    void callReturnsTheResultAndNamesRefusals() {
        assertEquals(42, RemoteCall.call("asset-operations", "read", () -> 42));

        RestClientResponseException refused = new RestClientResponseException(
                "forbidden",
                403,
                "denied",
                HttpHeaders.EMPTY,
                "denied".getBytes(StandardCharsets.UTF_8),
                StandardCharsets.UTF_8);
        IllegalStateException failure = assertThrows(
                IllegalStateException.class,
                () -> RemoteCall.call("asset-operations", "read", () -> {
                    throw refused;
                }));
        assertEquals("asset-operations refused read with 403", failure.getMessage());
        assertEquals(refused, failure.getCause());

        RestClientException offline = new RestClientException("offline");
        IllegalStateException unreachable = assertThrows(
                IllegalStateException.class,
                () -> RemoteCall.call("asset-operations", "read", () -> {
                    throw offline;
                }));
        assertEquals("asset-operations could not be reached for read", unreachable.getMessage());
        assertEquals(offline, unreachable.getCause());
    }
}
