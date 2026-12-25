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
package com.lightningpom.pipeline.core.build;

import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.security.Principal;
import java.util.List;

/**
 * Hands a written release batch to whatever machinery actually ships it.
 *
 * <p>The split exists because the orchestration is control-plane work: it needs the file gateways and the
 * transfer spool, neither of which the core may see. The use case still owns the decision - the batch, its
 * target rows, the checks and the start event are all written before this call - so a driver that cannot
 * schedule the work ends the batch itself rather than leaving a {@code RUNNING} claim nobody will close.
 *
 * <p>The caller is passed through because both hops run as the operator who asked: the pull and push use
 * cases authorize and audit as that principal, and the optional scripts run with its command grant.
 */
public interface BuildReleaseDriver {

    /** Starts shipping to every target; returns as soon as the work is scheduled, never when it is done. */
    void dispatch(BuildReleaseBatch batch, List<BuildRelease> targets, Principal caller);
}
