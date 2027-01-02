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

import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.observability.core.alert.AgentResourceSource;
import com.lightningpom.observability.core.alert.AlertSnapshot;
import com.lightningpom.observability.core.monitor.MonitorItem;
import com.lightningpom.observability.core.monitor.MonitorProbe;
import com.lightningpom.observability.core.monitor.MonitorProbeResult;
import com.lightningpom.observability.core.monitor.MonitorTargets;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceHealth;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Executes one check of one monitor item and turns the outcome into a status, a numeric reading for the trend
 * and one display sentence. Every failure mode is an answer (DOWN plus a message), never an exception escaping
 * to the scheduler: a probe that throws must not stop the remaining items of the pass.
 */
public final class MonitorProber implements MonitorProbe {

    private static final int TIMEOUT_MILLIS = 5_000;

    private final MonitorProbePolicy policy;
    private final AgentResourceSource resources;
    private final ServiceRuntimeStore services;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofMillis(TIMEOUT_MILLIS))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    public MonitorProber(MonitorProbePolicy policy, AgentResourceSource resources, ServiceRuntimeStore services) {
        this.policy = policy;
        this.resources = resources;
        this.services = services;
    }

    @Override
    public MonitorProbeResult probe(MonitorItem item, Instant now) {
        try {
            return switch (item.config().kind()) {
                case HTTP -> http(item);
                case SSL -> ssl(item, now);
                case PORT -> port(item);
                case NODE_THRESHOLD -> node(item);
                case SERVICE_STATUS -> service(item);
            };
        } catch (IllegalArgumentException | IllegalStateException refused) {
            return MonitorProbeResult.down(null, bounded(refused.getMessage() == null ? "探测失败" : refused.getMessage()));
        }
    }

    private MonitorProbeResult http(MonitorItem item) {
        URI uri = URI.create(item.config().target());
        policy.requireAllowed(uri.getHost());
        long start = System.nanoTime();
        try {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMillis(TIMEOUT_MILLIS))
                    .GET()
                    .build();
            HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());
            double millis = elapsedMillis(start);
            int code = response.statusCode();
            if (code < 400) {
                return MonitorProbeResult.up(millis, "HTTP " + code + "，耗时 " + Math.round(millis) + " ms");
            }
            return MonitorProbeResult.down(millis, "HTTP " + code + "，耗时 " + Math.round(millis) + " ms");
        } catch (HttpTimeoutException _) {
            return MonitorProbeResult.down(null, "请求超时（超过 " + (TIMEOUT_MILLIS / 1000) + " 秒）");
        } catch (IOException failed) {
            return MonitorProbeResult.down(null, "无法访问：" + failed.getClass().getSimpleName());
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return MonitorProbeResult.down(null, "探测被中断");
        }
    }

    private MonitorProbeResult ssl(MonitorItem item, Instant now) {
        MonitorTargets.HostPort target =
                MonitorTargets.splitHostPort(item.config().target());
        policy.requireAllowed(target.host());
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(target.host(), target.port()), TIMEOUT_MILLIS);
            plain.setSoTimeout(TIMEOUT_MILLIS);
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket tls = (SSLSocket) factory.createSocket(plain, target.host(), target.port(), true)) {
                SSLParameters parameters = tls.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                tls.setSSLParameters(parameters);
                tls.setSoTimeout(TIMEOUT_MILLIS);
                tls.startHandshake();
                Certificate[] chain = tls.getSession().getPeerCertificates();
                if (chain.length == 0 || !(chain[0] instanceof X509Certificate leaf)) {
                    return MonitorProbeResult.down(null, "证书链为空或首证书不是 X.509 证书");
                }
                long daysLeft = (leaf.getNotAfter().getTime() - now.toEpochMilli()) / 86_400_000L;
                int warnDays =
                        item.config().threshold() == null ? 14 : item.config().threshold();
                if (daysLeft > warnDays) {
                    return MonitorProbeResult.up((double) daysLeft, "证书有效，剩余 " + daysLeft + " 天");
                }
                return MonitorProbeResult.down(
                        (double) daysLeft, "证书将于 " + daysLeft + " 天后到期（提前 " + warnDays + " 天告警）");
            }
        } catch (IOException failed) {
            return MonitorProbeResult.down(null, "证书握手失败（已过期、链不可信或主机名不匹配）");
        }
    }

    private MonitorProbeResult port(MonitorItem item) {
        MonitorTargets.HostPort target =
                MonitorTargets.splitHostPort(item.config().target());
        policy.requireAllowed(target.host());
        long start = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(target.host(), target.port()), TIMEOUT_MILLIS);
            double millis = elapsedMillis(start);
            return MonitorProbeResult.up(millis, "端口可连接，耗时 " + Math.round(millis) + " ms");
        } catch (IOException failed) {
            String reason = failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
            return MonitorProbeResult.down(null, bounded("连接失败：" + reason));
        }
    }

    private MonitorProbeResult node(MonitorItem item) {
        UUID agentId = UUID.fromString(item.config().target());
        List<AlertSnapshot.AgentResource> samples = resources.samples(item.tenant(), List.of(agentId));
        if (samples.isEmpty()) {
            return MonitorProbeResult.down(null, "暂无该节点的指标样本");
        }
        AlertSnapshot.AgentResource sample = samples.get(0);
        String metric = item.config().metric() == null ? "CPU" : item.config().metric();
        double value = switch (metric) {
            case "MEMORY" -> sample.memoryUsedRatio() * 100.0;
            case "DISK" -> sample.diskUsedRatio() * 100.0;
            default -> sample.cpuPercent();
        };
        int threshold = item.config().threshold() == null ? 80 : item.config().threshold();
        String label = switch (metric) {
            case "MEMORY" -> "内存使用率";
            case "DISK" -> "磁盘使用率";
            default -> "CPU 使用率";
        };
        String text = String.format(Locale.ROOT, "%s %.1f%%（阈值 %d%%）", label, value, threshold);
        return value <= threshold ? MonitorProbeResult.up(value, text) : MonitorProbeResult.down(value, text);
    }

    private MonitorProbeResult service(MonitorItem item) {
        UUID serviceId;
        try {
            serviceId = UUID.fromString(item.config().target());
        } catch (IllegalArgumentException _) {
            return MonitorProbeResult.down(null, "服务标识不是有效的 UUID");
        }
        Optional<ServiceRuntime> runtime = services.list(item.tenant()).stream()
                .filter(row -> serviceId.equals(row.serviceId()))
                .findFirst();
        if (runtime.isEmpty()) {
            return MonitorProbeResult.down(null, "未找到该服务的运行记录");
        }
        ServiceRuntime row = runtime.get();
        boolean healthy = row.actualState() == ServiceActualState.RUNNING && row.health() != ServiceHealth.UNHEALTHY;
        String detail = "服务状态 " + row.actualState()
                + (row.health() == ServiceHealth.UNKNOWN || row.health() == null ? "" : "，健康检查 " + row.health());
        return healthy ? MonitorProbeResult.up(null, detail) : MonitorProbeResult.down(null, detail);
    }

    private static double elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000.0;
    }

    private static String bounded(String message) {
        return message.length() > 280 ? message.substring(0, 280) : message;
    }
}
