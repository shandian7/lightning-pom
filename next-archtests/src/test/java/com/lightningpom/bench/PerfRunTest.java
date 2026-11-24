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
                .include("com\\.lightningpom\\.next\\.bench\\..*")
                .resultFormat(ResultFormatType.JSON)
                .result("target/jmh-result.json")
                .shouldFailOnError(true)
                .build();
        new Runner(options).run();
    }
}
