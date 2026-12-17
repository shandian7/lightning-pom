package com.lightningpom.agent;

/** File-root and execution-policy settings of one agent process. */
public record AgentFiles(
        String fileRootSpec,
        long maxFileBytes,
        String execRootSpec,
        String execPolicyMode,
        String execPolicyShadowUntil) {}
