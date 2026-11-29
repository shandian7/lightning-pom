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
