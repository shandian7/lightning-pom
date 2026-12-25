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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseChannelException;
import com.lightningpom.core.system.ReleaseInfo;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The three answers the check can give, and the one that matters: UNKNOWN is not UP_TO_DATE.
 *
 * <p>A control plane that reports "you are current" when it could not reach the release source teaches its
 * operator to ignore the row, which is the failure this test exists to prevent.
 */
class UpdateCheckServiceTest {

    private static final ReleaseChannel NONE = new Channel();

    @Test
    void aNewerReleaseIsAvailable() {
        UpdateCheckService service = service(new Channel(info("9.9.9")));

        UpdateCheckService.PlatformUpdate update = service.platformUpdate("1.0.0");

        assertEquals("AVAILABLE", update.status());
        assertEquals("9.9.9", update.latest().version());
    }

    @Test
    void theSameVersionIsUpToDate() {
        UpdateCheckService service = service(new Channel(info("1.0.0")));

        assertEquals("UP_TO_DATE", service.platformUpdate("1.0.0").status());
    }

    /** A patch downgrade of the platform is not an update; the grammar keeps the patch segment. */
    @Test
    void anOlderReleaseIsNotAnUpdate() {
        UpdateCheckService service = service(new Channel(info("1.0.0")));

        assertEquals("UP_TO_DATE", service.platformUpdate("1.0.1").status());
    }

    @Test
    void anUnreadableSourceIsUnknownNotUpToDate() {
        UpdateCheckService service = service(new Channel(true));

        UpdateCheckService.PlatformUpdate update = service.platformUpdate("1.0.0");

        assertEquals("UNKNOWN", update.status());
        assertNull(update.latest());
    }

    @Test
    void aSourceWithNoPackageIsUnknownNotUpToDate() {
        UpdateCheckService service = service(NONE);

        assertEquals("UNKNOWN", service.platformUpdate("1.0.0").status());
    }

    /** A development install with no readable version cannot claim to be up to date. */
    @Test
    void aDevCurrentVersionIsNotUpToDate() {
        UpdateCheckService service = service(new Channel(info("9.9.9")));

        assertEquals("UNKNOWN", service.platformUpdate("dev").status());
    }

    private static UpdateCheckService service(ReleaseChannel channel) {
        return new UpdateCheckService(channel, null, null);
    }

    private static ReleaseInfo info(String version) {
        return new ReleaseInfo(
                "platform",
                version,
                "lightningpom-control-plane-" + version + ".tar.gz",
                "",
                0,
                "",
                "",
                "",
                Instant.EPOCH);
    }

    private static final class Channel implements ReleaseChannel {
        private final List<ReleaseInfo> releases;
        private final boolean fail;

        Channel(ReleaseInfo... releases) {
            this(releases, false);
        }

        Channel(boolean fail) {
            this(new ReleaseInfo[0], fail);
        }

        private Channel(ReleaseInfo[] releases, boolean fail) {
            this.releases = List.of(releases);
            this.fail = fail;
        }

        @Override
        public Optional<ReleaseInfo> latest(String component) {
            if (fail) {
                throw new ReleaseChannelException("gitee is unreachable");
            }
            return releases.isEmpty() ? Optional.empty() : Optional.of(releases.getFirst());
        }

        @Override
        public Optional<ReleaseInfo> byVersion(String component, String version) {
            return releases.stream()
                    .filter(info -> info.version().equals(version))
                    .findFirst();
        }
    }
}
