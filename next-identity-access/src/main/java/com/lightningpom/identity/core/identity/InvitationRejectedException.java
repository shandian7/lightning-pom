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
package com.lightningpom.identity.core.identity;

/**
 * The presented invitation cannot be used: unknown, expired, already accepted, or revoked.
 *
 * <p>Those four are one answer on purpose. An invitation secret is a credential, and telling a caller
 * "this one existed but ran out" is telling them it existed. The caller's own reason is logged, never
 * returned; the HTTP layer answers one fixed sentence.
 *
 * <p>The one refusal that is deliberately more specific - the login name already has an account - is raised
 * with its own message, because only somebody holding a usable invitation ever sees it, and it has to tell
 * them what to do next.
 */
public class InvitationRejectedException extends RuntimeException {

    public InvitationRejectedException(String reason) {
        super(reason);
    }
}
