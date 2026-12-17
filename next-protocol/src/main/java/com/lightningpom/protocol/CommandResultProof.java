package com.lightningpom.protocol;

import java.util.List;

/** Execution-policy proof fields of one command result. */
public record CommandResultProof(
        String policyId,
        String cwdRootId,
        String cwdRelative,
        List<String> envNames,
        String envSha256,
        String refusalCode,
        String refusalField) {}
