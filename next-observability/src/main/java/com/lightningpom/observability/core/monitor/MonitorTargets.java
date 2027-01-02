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
package com.lightningpom.observability.core.monitor;

import com.lightningpom.core.geo.IpAddresses;
import java.net.URI;
import java.util.Locale;
import java.util.UUID;

/**
 * Target validation per monitoring kind. Every refusal names the offending part in plain Chinese, because the
 * console shows the message verbatim beside the field (acceptance B2: a save with a bad target is rejected and
 * says which part is wrong).
 */
public final class MonitorTargets {

    /** Normalized values ready to store. {@code metric} and {@code threshold} stay null when the kind has none. */
    public record Spec(String target, String metric, Integer threshold) {}

    private MonitorTargets() {}

    public static Spec normalize(MonitorKind kind, String target, String metric, Integer threshold) {
        if (kind == null) {
            throw new IllegalArgumentException("监控类型不能为空");
        }
        String text = target == null ? "" : target.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("检查目标不能为空");
        }
        if (text.length() > 512) {
            throw new IllegalArgumentException("检查目标过长（最多 512 个字符）");
        }
        return switch (kind) {
            case HTTP -> new Spec(normalizeUrl(text), null, null);
            case SSL -> new Spec(normalizeHostPort(text, "证书"), null, requireThreshold(threshold, 1, 365, "到期提前天数"));
            case PORT -> new Spec(normalizeHostPort(text, "端口"), null, null);
            case NODE_THRESHOLD ->
                new Spec(
                        normalizeUuid(text, "节点标识"),
                        normalizeMetric(metric),
                        requireThreshold(threshold, 1, 100, "告警阈值"));
            case SERVICE_STATUS -> new Spec(normalizeUuid(text, "服务标识"), null, null);
        };
    }

    private static String normalizeUrl(String text) {
        if (text.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("网址不能包含空白字符");
        }
        URI uri;
        try {
            uri = URI.create(text);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("网址格式不合法，应为 http:// 或 https:// 开头的完整地址");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("网址必须以 http:// 或 https:// 开头");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("网址缺少主机名");
        }
        return text;
    }

    private static final String HOST_PATTERN = "[A-Za-z0-9]([A-Za-z0-9.\\-]*[A-Za-z0-9])?";

    private static String normalizeHostPort(String text, String what) {
        if (text.contains("://")) {
            throw new IllegalArgumentException(what + "目标只填 主机:端口，不要带 http:// 等前缀");
        }
        if (text.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException(what + "目标不能包含空白字符");
        }
        int colon = text.lastIndexOf(':');
        if (colon <= 0 || colon == text.length() - 1) {
            throw new IllegalArgumentException(what + "目标格式应为 主机:端口");
        }
        String host = normalizeHost(text.substring(0, colon).trim(), what);
        int port = parsePort(text.substring(colon + 1).trim());
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
    }

    private static String normalizeHost(String raw, String what) {
        String host =
                raw.startsWith("[") && raw.endsWith("]") && raw.length() > 2 ? raw.substring(1, raw.length() - 1) : raw;
        if (host.isEmpty() || host.length() > 253) {
            throw new IllegalArgumentException(what + "目标的主机名不合法");
        }
        if (host.contains(":")) {
            if (IpAddresses.parse(host) == null) {
                throw new IllegalArgumentException(what + "目标的 IPv6 地址不合法");
            }
            return host;
        }
        if (!host.matches(HOST_PATTERN)) {
            throw new IllegalArgumentException(what + "目标的主机名不合法");
        }
        return host;
    }

    private static int parsePort(String portText) {
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException("端口必须是 1 到 65535 之间的数字");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("端口必须是 1 到 65535 之间的数字");
        }
        return port;
    }

    private static String normalizeUuid(String text, String what) {
        try {
            return UUID.fromString(text).toString();
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException(what + "必须是有效的 UUID");
        }
    }

    private static String normalizeMetric(String metric) {
        if (metric == null || metric.isBlank()) {
            throw new IllegalArgumentException("节点阈值监控必须选择指标（cpu / memory / disk）");
        }
        String normalized = metric.trim().toUpperCase(Locale.ROOT);
        if (!normalized.equals("CPU") && !normalized.equals("MEMORY") && !normalized.equals("DISK")) {
            throw new IllegalArgumentException("节点阈值指标只能是 cpu、memory 或 disk");
        }
        return normalized;
    }

    private static int requireThreshold(Integer threshold, int min, int max, String what) {
        if (threshold == null) {
            throw new IllegalArgumentException(what + "不能为空");
        }
        if (threshold < min || threshold > max) {
            throw new IllegalArgumentException(what + "必须在 " + min + " 到 " + max + " 之间");
        }
        return threshold;
    }

    /** Splits a stored {@code host:port} back into host and port; callers pass a value that passed normalize. */
    public static HostPort splitHostPort(String target) {
        int colon = target.lastIndexOf(':');
        String host = target.substring(0, colon);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        return new HostPort(host, Integer.parseInt(target.substring(colon + 1)));
    }

    public record HostPort(String host, int port) {}
}
