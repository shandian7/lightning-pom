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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.build.BuildReleaseSnapshot;
import com.lightningpom.pipeline.core.usecase.CancelBuildReleaseUseCase;
import java.time.Clock;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The operator's stop door for a release batch.
 *
 * <p>The path is flat by design: a cancel names the batch it stops, not the run or configuration that led
 * to it, and the console already holds that id from the release history it read. The use case derives the
 * tenant from the session and refuses a batch of another tenant the same way it refuses a missing one.
 *
 * <p>The 202 says the request was filed. It does not say a push stopped: the driver reads the flag at its
 * next step boundary, and a file already in flight finishes before the stop takes effect. The response
 * carries the batch as it stands at that instant, so the caller can poll the nested release route for the
 * terminal.
 */
@RestController
@RequestMapping("/api/v1/build-releases")
public class BuildReleaseCancelController {

    private final CancelBuildReleaseUseCase cancel;
    private final Clock clock;

    public BuildReleaseCancelController(CancelBuildReleaseUseCase cancel, Clock clock) {
        this.cancel = cancel;
        this.clock = clock;
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<ReleaseView> cancel(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        BuildReleaseSnapshot snapshot = cancel.cancel(caller, caller.tenant(), Uuids.release(id), clock.instant());
        return ResponseEntity.accepted().body(ReleaseView.of(snapshot));
    }
}
