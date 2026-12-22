package com.lightningpom.core.command;

import java.util.List;

/** Execution-policy proof fields a machine reports for one command run. */
public record CommandRunProof(
        boolean environmentDropped,
        String policyId,
        String cwdRootId,
        String cwdRelative,
        List<String> envNames,
        String envSha256,
        String refusalCode,
        String refusalField) {}
