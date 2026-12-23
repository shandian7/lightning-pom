package com.lightningpom.asset.client;

import com.lightningpom.core.system.UpgradeStage;
import java.util.UUID;

/**
 * The body of one upgrade progress report: the job, the stage it reached, how far along it is and what the
 * executor wants a reader to know about it.
 */
public record UpgradeProgressRequest(UUID jobId, UpgradeStage stage, int percent, String detail) {}
