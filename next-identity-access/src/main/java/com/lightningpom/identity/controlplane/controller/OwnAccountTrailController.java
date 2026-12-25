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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.identity.core.usecase.ReadOwnAccountTrailUseCase;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What happened to <b>this account</b>, readable by the account itself.
 *
 * <p>{@code /api/v1/audit*} answers a different question - the tenant's trail - and it asks
 * {@code READ_AUDIT} for it. That right is not what an account needs to learn who reset its password, and the
 * read closes the loop: an administrator's reset is recorded with its actor and
 * its instant, while the reset account is refused that very read by the password-change guard - the same answer
 * the console uses to move them to the rotate card. The explanation of the move sat behind the move.
 *
 * <p>There is no parameter here to widen: the scope is the caller's own address on the chain, one action bound
 * to one id space in both directions - {@code user/<caller id>} matches every action except the two lifecycle
 * ones, {@code user/<caller login name>} matches only those; the read-side binding is symmetric, and the spaces
 * cannot collide because a login name whose shape is a canonical account id is refused at creation. That is also
 * why no row carries a {@code target} - every one of them would
 * name the reader.
 */
@RestController
@RequestMapping(path = "/api/v1/me", produces = MediaType.APPLICATION_JSON_VALUE)
public class OwnAccountTrailController {

    private final ReadOwnAccountTrailUseCase trail;

    public OwnAccountTrailController(ReadOwnAccountTrailUseCase trail) {
        this.trail = trail;
    }

    @GetMapping("/events")
    public OwnEvents events(@AuthenticationPrincipal Principal caller) {
        ReadOwnAccountTrailUseCase.OwnTrail reading = trail.read(caller);
        return new OwnEvents(
                reading.events().stream().map(OwnEvent::of).toList(), reading.eventsRead(), reading.complete());
    }

    /**
     * {@code complete=false} means the walk stopped before the chain's beginning: the list is the newest own
     * events it reached, and older ones were not read. {@code eventsRead} counts the chain rows it looked at.
     */
    public record OwnEvents(List<OwnEvent> events, long eventsRead, boolean complete) {}

    /**
     * {@code actorDisplayName} is null when the doing account cannot be named from this deployment - an id from
     * a retired account, or a machine-authenticated write. The event still counts: the trail is the fact, the
     * name is one column.
     */
    public record OwnEvent(
            long seq, long occurredAtEpochMillis, String action, String detail, String actor, String actorDisplayName) {

        static OwnEvent of(ReadOwnAccountTrailUseCase.Named named) {
            return new OwnEvent(
                    named.seq(),
                    named.occurredAt().toEpochMilli(),
                    named.action(),
                    named.detail(),
                    named.actor(),
                    named.actorDisplayName());
        }
    }
}
