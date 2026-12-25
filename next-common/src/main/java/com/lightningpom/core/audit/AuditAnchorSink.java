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
package com.lightningpom.core.audit;

import com.lightningpom.core.TenantId;
import java.util.Optional;

/**
 * Where an anchor is kept, and the reason it is worth keeping somewhere the database is not.
 *
 * <p>The chain lives in the same schema the audit trail lives in, so the same credentials can rewrite both the
 * rows and their hashes. An anchor that is also a row in that schema adds nothing; the port exists so the
 * deployment can put the witness on a different surface - an append-only file on another volume, a shipped log,
 * a remote collector - and so the test suite can substitute a fake without touching the keeper's arithmetic.
 *
 * <p>{@link #enabled()} is part of the contract rather than a convenience: a deployment that has not configured
 * a sink must be able to say so, and the scheduler has to be able to skip the work without pretending it
 * anchored anything.
 */
public interface AuditAnchorSink {

    /** False when this deployment keeps no anchors; publishing or reading is then a programming error. */
    boolean enabled();

    /**
     * Appends one witness. Implementations refuse a value that contradicts what they already hold - a lower
     * sequence or a different hash for a sequence they have seen - because silently accepting it would turn the
     * one surface that could have caught a rewrite into a record of the rewrite.
     */
    void publish(AuditAnchor anchor);

    /** The newest witness for one tenant, or empty when this tenant has never been anchored. */
    Optional<AuditAnchor> latest(TenantId tenant);
}
