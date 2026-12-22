package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.protocol.SwarmServiceSpec;
import java.util.List;

record NodeView(String id, String name, String address, String state, String role, String availability) {}

record ServiceView(
        String id, String name, String image, String mode, int replicas, SwarmServiceSpec spec, Long version) {}

record TaskView(String id, String name, String serviceId, String nodeId, String desiredState, String state) {}

record RemoveRequest(String confirmName) {}

record ImageRequest(String image, long version) {}

record UpsertRequest(long version, SwarmServiceSpec spec) {}

record ServiceUpsertedView(String id, boolean created) {}

record InitRequest(Boolean confirmInit, String listenAddr, String advertiseAddr, Boolean force) {}

record JoinRequest(
        Boolean confirmJoin, List<String> remoteAddrs, String joinToken, String listenAddr, String advertiseAddr) {}

record LeaveRequest(String confirmSwarmId, Boolean force) {}

record NodeRemoveRequest(String confirmNodeId) {}

record NodeUpdateRequest(String availability, String role) {}
