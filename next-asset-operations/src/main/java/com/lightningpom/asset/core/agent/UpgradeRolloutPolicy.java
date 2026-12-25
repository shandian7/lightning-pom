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
package com.lightningpom.asset.core.agent;

import java.util.List;
import java.util.Optional;

/**
 * When an upgrade rollout has to stop on its own.
 *
 * <p>A release that is wrong is usually wrong the same way on every machine: the first few upgrades fail and
 * the rest will too. Without a breaker, the only thing standing between a bad package and the fleet is an
 * operator watching the console - and the fastest way to roll a bad release out is a bulk upgrade that
 * nobody is watching closely.
 *
 * <p>The evidence is the attempt ledger itself: recent attempts at the same target version, counted only
 * once they reached a terminal state. Attempts still in flight are not evidence yet, and a handful of them
 * is not a rate, which is what {@code minSample} is for.
 *
 * <p>This is a stop, not a lock: it refuses <em>new</em> attempts at that version and says why. An operator
 * who has read the failures can still push the same version by fixing the cause, and a different target
 * version is judged on its own record.
 */
public record UpgradeRolloutPolicy(double maxFailureRate, int minSample) {

    /** How many recent attempts of one tenant are read as evidence. */
    public static final int WINDOW = 50;

    public UpgradeRolloutPolicy {
        if (maxFailureRate <= 0 || maxFailureRate > 1) {
            throw new IllegalArgumentException("a failure rate is between 0 and 1, got " + maxFailureRate);
        }
        if (minSample < 1) {
            throw new IllegalArgumentException("a breaker needs at least one attempt as evidence, got " + minSample);
        }
    }

    /** The reason new attempts at {@code toVersion} must stop, or empty when the ledger allows more. */
    public Optional<String> refuse(List<AgentUpgradeRecord> recent, String toVersion) {
        List<AgentUpgradeRecord> terminal = recent.stream()
                .filter(record -> toVersion.equals(record.toVersion()))
                .filter(record -> isTerminal(record.status()))
                .toList();
        if (terminal.size() < minSample) {
            return Optional.empty();
        }
        long failed = terminal.stream()
                .filter(record -> record.status() == AgentUpgradeStatus.FAILED
                        || record.status() == AgentUpgradeStatus.ROLLED_BACK)
                .count();
        double rate = (double) failed / terminal.size();
        if (rate < maxFailureRate) {
            return Optional.empty();
        }
        return Optional.of("the rollout is paused: " + failed + " of " + terminal.size() + " recent attempts at "
                + toVersion + " failed, at or above the " + Math.round(maxFailureRate * 100)
                + "% threshold - fix the cause, or offer a different version");
    }

    private static boolean isTerminal(AgentUpgradeStatus status) {
        return status == AgentUpgradeStatus.SUCCEEDED
                || status == AgentUpgradeStatus.FAILED
                || status == AgentUpgradeStatus.ROLLED_BACK;
    }
}
