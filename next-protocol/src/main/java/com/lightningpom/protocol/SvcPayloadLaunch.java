package com.lightningpom.protocol;

/** Launch fields of one service definition payload. */
public record SvcPayloadLaunch(
        String mainClass, String jvmArgs, String args, String command, String scriptId, String workingDirectory) {}
