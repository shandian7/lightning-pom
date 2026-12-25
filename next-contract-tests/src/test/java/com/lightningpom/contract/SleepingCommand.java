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
package com.lightningpom.contract;

/**
 * A child process that stays alive long enough to be observed. The heartbeat's running-command report can only
 * be judged while something is really running, and the commands the other tests dispatch ({@code java -version})
 * finish before a second frame can be sent. This is an argument vector, not a shell string, and it works on both
 * platforms the build runs on because it is the same JVM the test itself is running in.
 */
public final class SleepingCommand {

    private SleepingCommand() {}

    public static void main(String[] args) throws InterruptedException {
        long millis = args.length == 0 ? 1_000L : Long.parseLong(args[0]) * 1_000L;
        Thread.sleep(millis);
    }
}
