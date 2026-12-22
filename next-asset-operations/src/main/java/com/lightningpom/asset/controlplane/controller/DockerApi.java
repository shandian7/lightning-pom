package com.lightningpom.asset.controlplane.controller;

import java.util.List;
import java.util.UUID;

record PullRequest(String image, String registryHost) {}

record PullAccepted(UUID pullId) {}

record ExecRequest(List<String> command, String user) {

    public ExecRequest {
        if (command == null) {
            throw new IllegalArgumentException("command must name at least one argument");
        }
        for (int index = 0; index < command.size(); index++) {
            if (command.get(index) == null) {
                throw new IllegalArgumentException("command[" + index + "] must not be null");
            }
        }
        command = List.copyOf(command);
    }
}

record ExecAccepted(UUID execId) {}

record ExecInputRequest(String text) {}

record RemoveImageRequest(String image, boolean force) {}

record ContainerView(String id, String name, String image, String state, String status) {}

record ImageView(String id, List<String> repoTags, long sizeBytes, long createdEpochSeconds) {}

record NetworkView(String id, String name, String driver, String scope) {}

record VolumeView(String name, String driver, String mountpoint) {}
