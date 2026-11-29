package com.lightningpom.bench;

import com.lightningpom.core.script.ScriptTemplate;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * The script template's expansion, on the request thread of every script run and every build command.
 *
 * <p>The body is the shape the console's editor produces: a handful of placeholders around a shell command, with
 * one secret among the variables. Rendering is pure, so the benchmark has no fixture beyond the two maps.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 1, time = 1)
@Measurement(iterations = 2, time = 1)
@Fork(1)
@State(Scope.Thread)
public class ScriptRenderBench {

    private static final Map<String, String> VARIABLES = Map.of("name", "web-01", "env", "prod", "region", "cn-east");
    private static final Map<String, String> SECRETS = Map.of("token", "s3cr3t-value");

    private static final String BODY = """
            set -e
            echo "deploy {name} {env}"
            curl -H 'Authorization: Bearer ${token}' http://127.0.0.1:8080/health
            """;

    @Benchmark
    public String render() {
        return ScriptTemplate.render(BODY, VARIABLES, SECRETS);
    }
}
