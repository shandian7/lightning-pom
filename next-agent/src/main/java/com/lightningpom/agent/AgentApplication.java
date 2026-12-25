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
package com.lightningpom.agent;

/**
 * Entry point of the node agent.
 *
 * <p>Usage: {@code --server=wss://host:port --name=web-01 [--data=DIR]}. A plain {@code ws://} URL is
 * accepted only for a loopback host; see {@link AgentSettings} for why.
 */
public final class AgentApplication {

    private AgentApplication() {}

    public static void main(String[] args) {
        AgentLogging.install(System.getenv());
        AgentSettings settings;
        try {
            settings = AgentSettings.from(args, System.getenv());
        } catch (IllegalArgumentException e) {
            System.err.println("lightningpom agent: " + e.getMessage());
            System.exit(2);
            return;
        }

        Thread runner = Thread.currentThread();
        Runtime.getRuntime()
                .addShutdownHook(Thread.ofPlatform().name("agent-shutdown").unstarted(runner::interrupt));

        new AgentDaemon(settings).run();
    }
}
