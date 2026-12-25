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
package com.lightningpom.asset.client;

import com.lightningpom.controlplane.session.ServiceSessionListener;

/**
 * Where this service's service-domain hooks are registered.
 *
 * <p>The agent session broker belongs to the access-gateway service, which owns the socket and the handshake.
 * This service keeps the mirror that catches an agent's definitions up when it authenticates, so it needs a
 * way to hand that mirror to the broker - and a port both sides name the same way, because the broker is not
 * in this process.
 */
public interface AgentSessionBroker {

    /**
     * Wires the service-domain reconcile/mirror hooks; unset, the broker neither reconciles nor mirrors.
     */
    void serviceListener(ServiceSessionListener listener);
}
