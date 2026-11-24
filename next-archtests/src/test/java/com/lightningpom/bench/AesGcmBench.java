package com.lightningpom.bench;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.asset.SealedSecret;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * The AES-GCM envelope, on every credential write and every credential read - asset secrets, registry and alert
 * channel secrets, MFA keys, tenant variables, agent upgrade packages.
 *
 * <p>Sealing is the write path and includes a fresh nonce from {@code SecureRandom}; opening is the read path and
 * is the half a benchmark usually forgets. One state carries the key material, one sealed value is opened.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 1, time = 1)
@Measurement(iterations = 2, time = 1)
@Fork(1)
@State(Scope.Thread)
public class AesGcmBench {

    private final AesGcmBox box = new AesGcmBox(new byte[32], "benchmark");
    private final byte[] plain = "a-32-byte-secret-value-............".getBytes(StandardCharsets.UTF_8);
    private SealedSecret sealed;

    @Setup
    public void sealOnce() {
        sealed = box.seal(plain, null);
    }

    @Benchmark
    public SealedSecret seal() {
        return box.seal(plain, null);
    }

    @Benchmark
    public byte[] open() {
        return box.openBytes(sealed, null);
    }
}
