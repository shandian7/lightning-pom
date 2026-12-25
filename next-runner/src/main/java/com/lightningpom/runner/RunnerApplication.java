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
package com.lightningpom.runner;

import com.lightningpom.agent.AgentLogging;
import java.util.Map;

/**
 * Entry point of the build runner.
 *
 * <p>Usage: {@code --server=wss://host:port --name=build-01 [--data=DIR] [--code=...]}. A plain
 * {@code ws://} URL is accepted only for a loopback host; see {@link RunnerSettings} for why. The runner
 * speaks the agent session protocol with a runner's identity: it enrolls at the runner's door, handshakes
 * like an agent, and until the build frames exist answers nothing but its heartbeat. The empty
 * Spring Boot shell this module used to carry is gone - the runner is a plain jar like the agent, because
 * it holds no HTTP surface of its own.
 */
public final class RunnerApplication {

    private RunnerApplication() {}

    public static void main(String[] args) {
        AgentLogging.install(System.getenv());
        System.exit(run(args, System.getenv()));
    }

    /**
     * Everything after the logging install, returning the process status instead of calling
     * {@link System#exit} itself: the shell sees the same contract (a refused start is still status 2),
     * while the entry becomes measurable in-process. A child JVM was the alternative and its coverage never
     * lands in this module's JaCoCo reading, which is how the whole class sat at 0%.
     *
     * @return 2 when the command line cannot produce settings, 0 once the daemon runs and returns
     */
    static int run(String[] args, Map<String, String> environment) {
        RunnerSettings settings;
        try {
            settings = RunnerSettings.from(args, environment);
        } catch (IllegalArgumentException e) {
            System.err.println("lightningpom runner: " + e.getMessage());
            return 2;
        }

        Thread current = Thread.currentThread();
        Runtime.getRuntime()
                .addShutdownHook(Thread.ofPlatform().name("runner-shutdown").unstarted(current::interrupt));

        new RunnerDaemon(settings).run();
        return 0;
    }
}
