package com.lightningpom.runner;

import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.build.BuildJob;
import com.lightningpom.core.build.SvnBuildJob;

/**
 * The workspace-name rule both build frames share: a UUID configuration directory and a positive build number,
 * checked before the daemon touches the workspace.
 */
final class BuildJobValidation {

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private BuildJobValidation() {}

    static void requireWorkspaceNames(BuildJob job) {
        if (!job.configId().matches(UUID_SHAPE) || job.buildNo() < 1) {
            throw new BuildFailedException(
                    "WORKSPACE_ERROR", "the workspace names are not a UUID and a positive number");
        }
    }

    static void requireWorkspaceNames(SvnBuildJob job) {
        if (!job.configId().matches(UUID_SHAPE) || job.buildNo() < 1) {
            throw new BuildFailedException(
                    "WORKSPACE_ERROR", "the workspace names are not a UUID and a positive number");
        }
    }
}
