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
package com.lightningpom.agent.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.DockerDaemon;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * The pull progress window.
 *
 * <p>The bug this pins: a status change used to bypass the half-second interval, so an image with many layers
 * changing status in turn emitted a burst. Every frame takes the session's single send lock, which the heartbeat
 * also needs, so the burst was a way to lose the session while the bar looked busy.
 */
class ProgressThrottleTest {

    @Test
    void aBurstOfStatusChangesSendsOneFrameInsideTheWindow() {
        List<DockerDaemon.Progress> sent = new CopyOnWriteArrayList<>();
        ProgressThrottle throttle = new ProgressThrottle(sent::add);

        for (int layer = 0; layer < 20; layer++) {
            throttle.tick("Downloading layer-" + layer, layer, 20);
        }

        assertEquals(1, sent.size(), "twenty status changes in one window are one frame: " + sent);
        assertEquals("Downloading layer-0", sent.get(0).status(), "the first frame is the state at window open");
    }

    @Test
    void theNewestStateIsTheOneThatLeavesTheNextWindow() throws Exception {
        List<DockerDaemon.Progress> sent = new CopyOnWriteArrayList<>();
        ProgressThrottle throttle = new ProgressThrottle(sent::add);

        throttle.tick("Pulling", 1, 10);
        throttle.tick("Downloading", 5, 10);
        throttle.tick("Extracting", 9, 10);
        Thread.sleep(600);
        throttle.tick("Pull complete", 10, 10);

        assertEquals(2, sent.size(), sent.toString());
        assertEquals("Pull complete", sent.get(1).status(), "the pending state was not lost, only delayed");
        assertEquals(10, sent.get(1).current());
    }

    @Test
    void aFinishedPullFlushesTheLastStateThatTheWindowSwallowed() {
        List<DockerDaemon.Progress> sent = new CopyOnWriteArrayList<>();
        ProgressThrottle throttle = new ProgressThrottle(sent::add);

        throttle.tick("Pulling", 1, 10);
        throttle.tick("Pull complete", 10, 10);
        throttle.flush();

        assertEquals(2, sent.size(), "the terminal state is sent even though the window was closed");
        assertEquals("Pull complete", sent.get(1).status());
        throttle.flush();
        assertEquals(2, sent.size(), "flushing with nothing pending sends nothing");
    }

    @Test
    void twoTicksAfterTheWindowAreTwoFramesAndNeverMoreThanTwoPerSecond() throws Exception {
        List<DockerDaemon.Progress> sent = new CopyOnWriteArrayList<>();
        ProgressThrottle throttle = new ProgressThrottle(sent::add);

        throttle.tick("Pulling", 0, 10);
        for (int attempt = 0; attempt < 4; attempt++) {
            Thread.sleep(550);
            throttle.tick("Downloading", attempt, 10);
        }

        assertTrue(sent.size() <= 5, "at most one frame per window: " + sent);
        assertTrue(sent.size() >= 4, "a moving pull still reports: " + sent);
    }
}
