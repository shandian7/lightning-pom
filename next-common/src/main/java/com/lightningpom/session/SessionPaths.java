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
package com.lightningpom.session;

/**
 * Shared endpoint names, so the agent's outbound path and the control plane's registration cannot
 * drift apart silently. Lives here because both sides already depend on this module.
 */
public final class SessionPaths {

    public static final String AGENT_SESSION = "/api/v1/agent/session";

    /**
     * Where a machine that has never been enrolled trades its one-time code for an agent row. It is a sibling
     * of the session path rather than part of it: the session is authenticated by a signed nonce, and this is
     * the only request a brand-new machine can make, because the key it will authenticate with does not yet
     * exist on the control plane.
     */
    public static final String AGENT_ENROLLMENT = "/api/v1/agent/enrollment";

    /**
     * Where a build runner trades the same one-time code for a roster row. The code does not
     * know which kind of machine will present it - the endpoint does, and that is what writes the row's
     * kind. A separate path rather than a body flag, so the request that arrives before anybody is
     * authenticated says what it is joining as.
     */
    public static final String RUNNER_ENROLLMENT = "/api/v1/runner/enrollment";

    private SessionPaths() {}
}
