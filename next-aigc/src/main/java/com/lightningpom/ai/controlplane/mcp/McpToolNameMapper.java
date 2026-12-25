/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.ai.controlplane.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** Maps remote tool names to short, deterministic, collision-resistant names for one chat run. */
public final class McpToolNameMapper {

    private final Map<String, RemoteTool> byInternalName = new HashMap<>();
    private final Map<RemoteTool, String> byRemote = new HashMap<>();

    public String register(int serverIndex, String serverId, String remoteName) {
        if (serverIndex < 1 || serverIndex > 99 || remoteName == null || remoteName.isBlank()) {
            throw new IllegalArgumentException("invalid MCP tool mapping input");
        }
        String prefix = remoteName.replaceAll("[^A-Za-z0-9_-]", "_");
        if (prefix.length() > 40) {
            prefix = prefix.substring(0, 40);
        }
        if (prefix.isBlank()) {
            prefix = "tool";
        }
        String digest = sha256(serverId + "\0" + remoteName).substring(0, 16);
        String base = "mcp_s" + serverIndex + "_" + prefix + "_" + digest;
        String candidate = base;
        int suffix = 1;
        while (byInternalName.containsKey(candidate)
                && !byInternalName.get(candidate).equals(new RemoteTool(serverId, remoteName))) {
            String tail = "_" + (suffix++);
            candidate = base.substring(0, Math.min(base.length(), 128 - tail.length())) + tail;
        }
        if (candidate.length() > 128) {
            throw new IllegalStateException("MCP tool name is too long");
        }
        RemoteTool remote = new RemoteTool(serverId, remoteName);
        byInternalName.put(candidate, remote);
        byRemote.put(remote, candidate);
        return candidate;
    }

    public RemoteTool resolve(String internalName) {
        RemoteTool remote = byInternalName.get(internalName);
        if (remote == null) {
            throw new IllegalArgumentException("the model requested a tool outside this run's allowlist");
        }
        return remote;
    }

    public String internalName(String serverId, String remoteName) {
        String name = byRemote.get(new RemoteTool(serverId, remoteName));
        if (name == null) {
            throw new IllegalArgumentException("tool is not part of this run");
        }
        return name;
    }

    public int size() {
        return byInternalName.size();
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public record RemoteTool(String serverId, String name) {}
}
