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
package com.lightningpom.observability.controlplane.alert;

import java.net.InetAddress;

/**
 * What an outbound transport must ask about its destination before it opens a socket.
 *
 * <p>The question is deliberately narrow: not "is this URL allowed" but "which address may I connect to". A
 * transport that is handed the answer connects to that address rather than resolving the name a second time,
 * which is what closes the window in which a name's DNS answer changes between the check and the connection.
 *
 * <p>It is an interface so that a test can grant a destination the deployment's policy would refuse - a
 * loopback mail relay, for instance - without the production path being able to grant one. The only
 * implementation in main source is {@link AlertOutboundPolicy}, and an architecture test says so, because a
 * seam that production code may satisfy with anything is a seam that eventually is satisfied with anything.
 */
public interface OutboundDestinationPolicy {

    /**
     * @param host the name the channel names
     * @param resolver the one DNS read this decision is allowed to make
     * @return the address the transport must connect to
     * @throws IllegalArgumentException when the destination is not permitted
     */
    InetAddress requireAllowedHost(String host, HostResolver resolver);
}
