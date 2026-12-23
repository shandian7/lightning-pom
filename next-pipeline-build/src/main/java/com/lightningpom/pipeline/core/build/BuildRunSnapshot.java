package com.lightningpom.pipeline.core.build;

import com.lightningpom.core.build.BuildRun;
import com.lightningpom.protocol.BuildLogChunk;
import java.util.List;

/** One run and the transcript the platform still holds for it: what a poll answers with. */
public record BuildRunSnapshot(BuildRun run, List<BuildLogChunk> chunks) {

    public BuildRunSnapshot {
        if (chunks == null) {
            throw new IllegalArgumentException("a snapshot carries a chunk list, empty when there is none");
        }
        chunks = List.copyOf(chunks);
    }
}
