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
