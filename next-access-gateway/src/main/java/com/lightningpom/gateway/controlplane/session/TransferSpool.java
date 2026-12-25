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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.session.transfer.PartialTransfer;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The control plane's own ground for the files that are crossing it.
 *
 * <p>A pull is received here: the agent's blocks are written into the ground, checked against the digest the
 * agent declared, and only then published to the caller. The ground is machine state rather than user data,
 * and it is swept rather than trusted - a driver that died mid-pull leaves a partial behind, and the next
 * pull collects it.
 *
 * <p>The transfer ids being received right now are held apart from the sweep: a partial that is still moving
 * has outlived its sidecar's deadline, not the transfer, and taking it back would pull the ground out from
 * under a live pull.
 */
public final class TransferSpool {

    private final Path directory;

    /** The transfer ids whose partial is being written right now. */
    private final Set<String> receiving = ConcurrentHashMap.newKeySet();

    public TransferSpool(Path directory) {
        this.directory = directory;
    }

    /** The ground itself: the partials live directly under it. */
    public Path directory() {
        return directory;
    }

    /**
     * Takes back what an interrupted driver left behind.
     *
     * @param keep how long a published file may stay before it is collected
     * @return the number of partials taken back
     */
    public int discardExpired(Instant now, Duration keep) {
        if (keep == null || keep.isNegative() || keep.isZero()) {
            throw new IllegalArgumentException("the spool needs a positive keep window to collect against");
        }
        return PartialTransfer.collect(directory, now, Set.copyOf(receiving));
    }

    /** Marks a transfer being written here so a concurrent sweep leaves it alone. */
    public void beginReceiving(String transferId) {
        receiving.add(transferId);
    }

    /** The other half of {@link #beginReceiving}: the transfer is no longer moving. */
    public void finishReceiving(String transferId) {
        receiving.remove(transferId);
    }
}
