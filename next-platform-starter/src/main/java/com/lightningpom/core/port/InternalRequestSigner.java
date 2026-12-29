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
package com.lightningpom.core.port;

import java.net.URI;

/**
 * Signs one outbound {@code /internal/**} request with the service-token header value the peer will check.
 *
 * <p>A port rather than a direct dependency on the deployment's signer: the shared HTTP clients already built on
 * {@code RestClient} inherit the header from an interceptor, but the raw JDK transports (an SSE POST and a
 * WebSocket handshake) must ask for the value themselves. Naming the signing rule here keeps those core-layer
 * clients from reaching into the platform security adapter, while the adapter remains the one place that knows
 * how keys, audiences and claim lifetimes are configured.
 */
@FunctionalInterface
public interface InternalRequestSigner {

    /** The wire header carrying the token; one constant so a transport and the door cannot drift apart. */
    String HEADER = "X-LightningPom-Service-Token";

    /**
     * The service-token header value for one call, or {@code null} when the deployment has no signing key and the
     * internal door is open.
     *
     * @param method the HTTP method the peer will see, e.g. {@code GET} for a WebSocket handshake
     * @param path the exact request path (without the query string) the token is scoped to
     * @param target the absolute request URI, resolved to the owning service's audience
     */
    String headerValue(String method, String path, URI target);
}
