package com.lightningpom.contract;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A child process that writes a marker file the moment it starts and then sleeps, so a contract test can
 * observe "the command is really running on the machine" before it asks for an abort. It is the same JVM
 * the test itself is running in, so no shell or host utility is assumed.
 */
public final class MarkerSleepingCommand {

    private MarkerSleepingCommand() {}

    public static void main(String[] args) throws Exception {
        Files.writeString(Path.of(args[0]), "running");
        long millis = args.length < 2 ? 1_000L : Long.parseLong(args[1]) * 1_000L;
        Thread.sleep(millis);
    }
}
