package com.lightningpom.pipeline.core.pipeline;

import java.util.List;

/** Cursor page for run history; the cursor is the oldest returned run number. */
public record PipelineRunPage(List<PipelineRun> records, long nextBeforeRunNo) {
    public PipelineRunPage {
        records = List.copyOf(records);
    }
}
