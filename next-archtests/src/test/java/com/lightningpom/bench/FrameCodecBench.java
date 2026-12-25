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

import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.session.FrameCodec;
import java.time.Instant;
import java.util.List;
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
 * The frame codec, on every message a session carries: one encode on the sender and one decode on the receiver.
 *
 * <p>The frame is the smallest real one (a heartbeat) so the number is the codec's, not a payload's. The two
 * directions are separate benchmarks: encode builds the map and writes JSON; decode parses JSON and maps it.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 1, time = 1)
@Measurement(iterations = 2, time = 1)
@Fork(1)
@State(Scope.Thread)
public class FrameCodecBench {

    private static final Instant ISSUED_AT = Instant.parse("2026-11-19T00:00:00Z");

    private final FrameCodec codec = new FrameCodec();
    private final Heartbeat heartbeat =
            new Heartbeat(1_234_567L, ProtocolVersion.CURRENT, List.of("command-1"), List.of());
    private String encoded;

    @Setup
    public void encodeOnce() {
        encoded = codec.encode(ProtocolVersion.CURRENT, MsgType.HEARTBEAT, 42L, ISSUED_AT, heartbeat);
    }

    @Benchmark
    public String encode() {
        return codec.encode(ProtocolVersion.CURRENT, MsgType.HEARTBEAT, 42L, ISSUED_AT, heartbeat);
    }

    @Benchmark
    public Object decode() {
        return codec.decode(encoded);
    }
}
