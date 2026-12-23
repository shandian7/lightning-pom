package com.lightningpom.core.build;

import com.lightningpom.core.AgentId;
import java.util.UUID;

/** Where one release target lands: agent, root/path, replace flag and guard scripts. */
public record BuildReleasePlacement(
        AgentId targetAgentId,
        String rootId,
        String targetPath,
        boolean replaceExisting,
        UUID preScriptId,
        UUID postScriptId) {}
