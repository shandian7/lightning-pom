package com.lightningpom.runner;

/**
 * A child that stays alive, so the sweep that ends a build's processes can be witnessed.
 *
 * <p>It starts another copy of itself and prints that copy's pid on the first line: a build that leaves a
 * descendant behind keeps holding the port it was serving, and the sweep that kills the tree is only
 * believable if the descendant really goes with the child. The JVM this runs on is the one under test,
 * so the helper needs no shell and behaves the same on every platform the runner ships to.
 */
public final class Sleeper {

    private Sleeper() {}

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "child".equals(args[0])) {
            Thread.sleep(300_000);
            return;
        }
        String java = ProcessHandle.current().info().command().orElseThrow();
        Process descendant = new ProcessBuilder(
                        java, "-cp", System.getProperty("java.class.path"), Sleeper.class.getName(), "child")
                .start();
        System.out.println(descendant.pid());
        System.out.flush();
        Thread.sleep(300_000);
    }
}
