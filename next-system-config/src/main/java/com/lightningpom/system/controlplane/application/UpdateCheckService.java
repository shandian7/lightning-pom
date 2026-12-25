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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.system.InstalledVersion;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseChannelException;
import com.lightningpom.core.system.ReleaseInfo;
import com.lightningpom.core.usecase.ListFleetAgentsUseCase;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * "Is there a newer release?" - one answer for the platform and one row per machine (P1, read-only).
 *
 * <p>The check is O(1) against the fleet: a machine's current version is the one it announced in HELLO and
 * the roster already holds, so nothing here pings an agent. The platform's own version comes from
 * {@link InstalledVersion}, the same source the precheck uses.
 *
 * <p>Three states, and the third is the point: {@code UNKNOWN} means the release source could not be read
 * or carries nothing installable. It is never folded into {@code UP_TO_DATE} - "I could not check" and "you
 * are current" are different facts, and a control plane that reports the second when it means the first
 * teaches its operator to ignore the whole row.
 */
public final class UpdateCheckService {

    private static final Pattern VERSIONED_JAR = Pattern.compile("next-control-plane-(.+?)(?:-exec)?\\.jar");
    private static final String VERSION_FALLBACK = "dev";

    private final ReleaseChannel channel;
    private final ListFleetAgentsUseCase fleet;
    private final PlatformAdminStore platformAdmins;

    public UpdateCheckService(ReleaseChannel channel, ListFleetAgentsUseCase fleet, PlatformAdminStore platformAdmins) {
        this.channel = channel;
        this.fleet = fleet;
        this.platformAdmins = platformAdmins;
    }

    public CheckView check(Principal caller, Instant now) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
        String current = InstalledVersion.current(UpdateCheckService.class, VERSIONED_JAR, VERSION_FALLBACK);
        PlatformUpdate platform = platformUpdate(current);
        List<AgentUpdate> agents = agentUpdates(caller);
        return new CheckView(platform, agents, now.toString());
    }

    /** Package-visible so the three states are testable without a fleet to sweep. */
    PlatformUpdate platformUpdate(String current) {
        Optional<ReleaseInfo> latest;
        try {
            latest = channel.latest("platform");
        } catch (ReleaseChannelException refused) {
            return new PlatformUpdate(Status.UNKNOWN, current, null, refused.getMessage());
        }
        if (latest.isEmpty()) {
            return new PlatformUpdate(Status.UNKNOWN, current, null, "the release channel carries no platform package");
        }
        ReleaseInfo info = latest.get();
        // An unreadable current version is not a comparison that passed; it is a comparison that could not
        // be made, which is the same honesty as an unreachable source.
        if (!AgentVersions.isValid(current)) {
            return new PlatformUpdate(Status.UNKNOWN, current, info, "the running version could not be read");
        }
        if (AgentVersions.compare(info.version(), current) <= 0) {
            return new PlatformUpdate(Status.UP_TO_DATE, current, info, "");
        }
        return new PlatformUpdate(Status.AVAILABLE, current, info, "");
    }

    private List<AgentUpdate> agentUpdates(Principal caller) {
        Optional<ReleaseInfo> latest;
        try {
            latest = channel.latest("agent");
        } catch (ReleaseChannelException _) {
            return List.of();
        }
        if (latest.isEmpty() || !AgentVersions.isValid(latest.get().version())) {
            return List.of();
        }
        String target = latest.get().version();
        return fleet.fleet(caller, 500).stream()
                .map(agent -> {
                    String current = agent.agentVersion() == null ? "" : agent.agentVersion();
                    return new AgentUpdate(
                            agent.id().value().toString(),
                            agent.name(),
                            current,
                            target,
                            AgentVersions.isValid(current) && AgentVersions.compare(target, current) > 0);
                })
                .toList();
    }

    public enum Status {
        UP_TO_DATE,
        AVAILABLE,
        UNKNOWN
    }

    public record PlatformUpdate(String status, String currentVersion, ReleaseInfo latest, String detail) {
        public PlatformUpdate(Status status, String currentVersion, ReleaseInfo latest, String detail) {
            this(status.name(), currentVersion, latest, detail);
        }
    }

    public record AgentUpdate(
            String agentId, String name, String currentVersion, String latestVersion, boolean behind) {}

    public record CheckView(PlatformUpdate platform, List<AgentUpdate> agents, String checkedAt) {}
}
