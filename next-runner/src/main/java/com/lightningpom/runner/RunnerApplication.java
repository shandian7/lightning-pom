package com.lightningpom.runner;

import com.lightningpom.agent.AgentLogging;

/**
 * Entry point of the build runner.
 *
 * <p>Usage: {@code --server=wss://host:port --name=build-01 [--data=DIR] [--code=...]}. A plain
 * {@code ws://} URL is accepted only for a loopback host; see {@link RunnerSettings} for why. The runner
 * speaks the agent session protocol with a runner's identity: it enrolls at the runner's door, handshakes
 * like an agent, and until the build frames exist (M7-4) answers nothing but its heartbeat. The empty
 * Spring Boot shell this module used to carry is gone — the runner is a plain jar like the agent, because
 * it holds no HTTP surface of its own.
 */
public final class RunnerApplication {

    private RunnerApplication() {}

    public static void main(String[] args) {
        AgentLogging.install(System.getenv());
        RunnerSettings settings;
        try {
            settings = RunnerSettings.from(args, System.getenv());
        } catch (IllegalArgumentException e) {
            System.err.println("lightningpom runner: " + e.getMessage());
            System.exit(2);
            return;
        }

        Thread current = Thread.currentThread();
        Runtime.getRuntime()
                .addShutdownHook(Thread.ofPlatform().name("runner-shutdown").unstarted(current::interrupt));

        new RunnerDaemon(settings).run();
    }
}
