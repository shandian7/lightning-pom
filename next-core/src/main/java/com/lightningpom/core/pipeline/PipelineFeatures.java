package com.lightningpom.core.pipeline;

/** Feature gates for phase-three capabilities; every gate is off unless explicitly enabled. */
public record PipelineFeatures(
        boolean orchestration,
        boolean dag,
        boolean joins,
        boolean conditions,
        boolean matrix,
        boolean loops,
        boolean subpipelines,
        boolean chains,
        boolean crossTenant,
        boolean crossTenantTemplates,
        boolean graphEditor) {

    public static PipelineFeatures disabled() {
        return new PipelineFeatures(false, false, false, false, false, false, false, false, false, false, false);
    }

    public void requireDefinition(int formatVersion) {
        if (formatVersion != 1 && formatVersion != 2) {
            throw new PipelineFormatUnsupportedException("unsupported pipeline formatVersion " + formatVersion);
        }
        if (formatVersion == 2 && (!orchestration || !dag)) {
            throw new PipelineDagDisabledException("pipeline DAG orchestration is disabled");
        }
    }

    public void requireChains() {
        if (!chains) {
            throw new PipelineChainsDisabledException("pipeline chains are disabled");
        }
    }
}
