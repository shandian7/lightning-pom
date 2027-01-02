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
package com.lightningpom.observability.controlplane.monitor;

import com.lightningpom.core.geo.IpAddresses;
import com.lightningpom.core.geo.IpScope;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * What the control plane's probes may connect to.
 *
 * <p>Probing a target is an outbound connection the control plane makes on an operator's behalf, so it needs
 * an explicit rule rather than an open socket. The cloud instance-metadata addresses are never targets, and a
 * deployment that has not opted in to private targets (loopback, RFC1918, CGNAT, link-local, ULA) refuses
 * them: an operator who can create a monitor must not silently gain a port scanner for the platform's own
 * network. Self-hosted operations commonly do watch internal hosts, so
 * {@code lightningpom.monitor.probe.allow-private} turns that on for deployments whose monitor operators are
 * trusted with it.
 */
public final class MonitorProbePolicy {

    private static final String[] METADATA_HOSTS = {
        "169.254.169.254", "metadata.google.internal", "metadata.goog", "fd00:ec2::254"
    };

    private final boolean allowPrivate;

    public MonitorProbePolicy(boolean allowPrivate) {
        this.allowPrivate = allowPrivate;
    }

    public void requireAllowed(String host) {
        String normalized = normalizeHost(host);
        if (isMetadata(normalized)) {
            throw new IllegalArgumentException("实例元数据地址不允许作为监控目标");
        }
        if (allowPrivate) {
            return;
        }
        requirePublicTarget(normalized);
    }

    private static String normalizeHost(String host) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("检查目标缺少主机名");
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        return normalized.startsWith("[") && normalized.endsWith("]")
                ? normalized.substring(1, normalized.length() - 1)
                : normalized;
    }

    private static boolean isMetadata(String normalized) {
        for (String metadata : METADATA_HOSTS) {
            if (normalized.equals(metadata)) {
                return true;
            }
        }
        return false;
    }

    private void requirePublicTarget(String normalized) {
        if (normalized.equals("localhost")) {
            throw new IllegalArgumentException("当前部署未允许探测内网或本机地址");
        }
        byte[] literal = IpAddresses.parse(normalized);
        if (literal != null) {
            requirePublicScope(IpAddresses.scopeOf(literal));
            return;
        }
        if (normalized.matches("[0-9.]+")) {
            throw new IllegalArgumentException("主机名格式不合法");
        }
        requireResolvedPublic(normalized);
    }

    private void requireResolvedPublic(String normalized) {
        try {
            for (InetAddress address : InetAddress.getAllByName(normalized)) {
                requirePublicScope(IpAddresses.scopeOf(address.getAddress()));
            }
        } catch (UnknownHostException unresolved) {
            // Not resolvable now: the probe itself reports the failure; no private address was named.
            return;
        }
    }

    private void requirePublicScope(IpScope scope) {
        if (scope == IpScope.LOCAL || scope == IpScope.PRIVATE) {
            throw new IllegalArgumentException("当前部署未允许探测内网或本机地址");
        }
    }
}
