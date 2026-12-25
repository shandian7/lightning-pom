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
package com.lightningpom.bench;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.openjdk.jmh.results.format.ResultFormatType;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

/**
 * Runs the benchmarks into target/jmh-result.json, and only when the perf gate asks for it.
 *
 * <p>The default gates must not carry a forked JVM per build: the run is opt-in through
 * {@code tools/perf-gate.sh} (-Dlightningpom.perf.run=true), and the gate compares the JSON with the
 * recorded baseline. Without the property this test steps aside and says so, rather than passing as if it
 * had measured something.
 */
class PerfRunTest {

    @Test
    void runTheBenchmarks() throws Exception {
        assumeTrue(
                Boolean.getBoolean("lightningpom.perf.run"),
                "the benchmarks run under tools/perf-gate.sh (-Dlightningpom.perf.run=true); the default gates do"
                        + " not fork a JVM per build");
        Options options = new OptionsBuilder()
                .include("com\\.lightningpom\\.bench\\..*")
                .resultFormat(ResultFormatType.JSON)
                .result("target/jmh-result.json")
                .shouldFailOnError(true)
                .build();
        new Runner(options).run();
    }
}
