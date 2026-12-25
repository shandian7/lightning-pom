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
package com.lightningpom.client;

import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * The shared wire shape of a service-to-service call: who is asking travels in headers, and a refusal from
 * the peer service arrives as an exception that names the service and the operation.
 *
 * <p>The headers carry the caller's tenant, account and roles because the owning service is the one that
 * authorizes the work: the caller states who it stands for and the owner decides. A role list in a header is
 * only as trustworthy as the network the call arrived over, so the internal routes are meant to live inside
 * the cluster's own network rather than on the public edge.
 */
public final class RemoteCall {

    /** The tenant the call stands in. */
    public static final String TENANT_HEADER = "X-LightningPom-Tenant";

    /** The account the call stands for. */
    public static final String USER_HEADER = "X-LightningPom-User";

    /** The roles that account holds, comma separated. */
    public static final String ROLES_HEADER = "X-LightningPom-Roles";

    private RemoteCall() {}

    /** States the caller's identity on the request; a null caller is the observer folding a frame. */
    public static void identify(HttpHeaders headers, Principal caller) {
        if (caller == null) {
            return;
        }
        headers.set(TENANT_HEADER, caller.tenant().value().toString());
        headers.set(USER_HEADER, caller.id());
        headers.set(
                ROLES_HEADER, caller.roles().stream().map(Role::name).sorted().collect(Collectors.joining(",")));
    }

    /**
     * Runs the call and turns a refusal into an exception that names the peer and the operation. A transport
     * failure and a refusal are the same thing to the caller: the work did not happen, and the reason is in
     * the cause.
     */
    public static <T> T call(String service, String operation, Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientException refused) {
            throw refusal(service, operation, refused);
        }
    }

    /** The one sentence a refusal gets, whichever way the call failed. */
    public static IllegalStateException refusal(String service, String operation, RestClientException failure) {
        if (failure instanceof RestClientResponseException response) {
            return new IllegalStateException(
                    service + " refused " + operation + " with "
                            + response.getStatusCode().value(),
                    failure);
        }
        return new IllegalStateException(service + " could not be reached for " + operation, failure);
    }
}
