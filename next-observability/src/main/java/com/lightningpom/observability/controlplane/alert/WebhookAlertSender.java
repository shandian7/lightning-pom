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
package com.lightningpom.observability.controlplane.alert;

import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelSender;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * One webhook POST. The body is platform-shaped (a test notice today, an alert event in the next slice), and the
 * signature is over {@code timestamp + "." + body} so a receiver can reject a replay and a body swap with one
 * check.
 */
public final class WebhookAlertSender {

    private final AlertOutboundPolicy policy;
    private final HostResolver resolver;
    private final WebhookHttpClient http;

    public WebhookAlertSender(AlertOutboundPolicy policy, HostResolver resolver, WebhookHttpClient http) {
        this.policy = policy;
        this.resolver = resolver;
        this.http = http;
    }

    public AlertChannelSender.Delivery send(
            AlertChannel channel, AlertChannelConfig.Webhook config, String subject, String body, Instant now) {
        URI uri;
        try {
            uri = URI.create(config.url());
            var address = policy.requireAllowed(uri, resolver);
            Map<String, String> headers = new LinkedHashMap<>();
            String payload = payload(config, subject, body, now, headers);
            if (config.provider() == AlertChannelProvider.DINGTALK
                    && config.signingSecret() != null
                    && !config.signingSecret().isEmpty()) {
                uri = dingTalkSigned(uri, config.signingSecret(), now);
            }
            WebhookHttpClient.Response response =
                    http.post(uri, address, headers, payload.getBytes(StandardCharsets.UTF_8), config.timeoutMillis());
            if (response.status() >= 200 && response.status() < 300) {
                if (config.provider() == AlertChannelProvider.FEISHU && !feishuAccepted(response.body())) {
                    // Feishu answers HTTP 200 for a refused message and carries the refusal in the body's code.
                    return new AlertChannelSender.Delivery(false, "feishu rejected the message", false);
                }
                return new AlertChannelSender.Delivery(true, "HTTP " + response.status(), false);
            }
            boolean retryable = response.status() == 429 || response.status() >= 500;
            return new AlertChannelSender.Delivery(false, "HTTP " + response.status(), retryable);
        } catch (IllegalArgumentException refused) {
            return new AlertChannelSender.Delivery(false, refused.getMessage(), false);
        } catch (RuntimeException failed) {
            return new AlertChannelSender.Delivery(
                    false, "the webhook request failed: " + AlertChannelSender.boundedCause(failed), true);
        }
    }

    private static String payload(
            AlertChannelConfig.Webhook config, String subject, String body, Instant now, Map<String, String> headers) {
        if (config.provider() == AlertChannelProvider.DINGTALK || config.provider() == AlertChannelProvider.WECOM) {
            return "{\"msgtype\":\"text\",\"text\":{\"content\":\"" + escape(subject + "\n" + body) + "\"}}";
        }
        if (config.provider() == AlertChannelProvider.FEISHU) {
            StringBuilder out = new StringBuilder("{\"msg_type\":\"text\",\"content\":{\"text\":\"")
                    .append(escape(subject + "\n" + body))
                    .append("\"}");
            String secret = config.signingSecret();
            if (secret != null && !secret.isEmpty()) {
                long timestamp = now.getEpochSecond();
                out.append(",\"timestamp\":\"")
                        .append(timestamp)
                        .append("\",\"sign\":\"")
                        .append(feishuSign(secret, timestamp))
                        .append("\"");
            }
            return out.append("}").toString();
        }
        String payload = "{\"version\":1,\"test\":true,\"subject\":\"" + escape(subject) + "\",\"body\":\""
                + escape(body) + "\",\"sentAt\":\"" + now + "\"}";
        if (config.signingSecret() != null && !config.signingSecret().isEmpty()) {
            long timestamp = now.getEpochSecond();
            headers.put("X-LightningPom-Timestamp", Long.toString(timestamp));
            headers.put(
                    "X-LightningPom-Signature",
                    "sha256=" + hex(hmac(config.signingSecret(), timestamp + "." + payload)));
        }
        return payload;
    }

    private static URI dingTalkSigned(URI uri, String secret, Instant now) {
        long timestamp = now.toEpochMilli();
        String sign = Base64.getEncoder().encodeToString(hmac(secret, timestamp + "\n" + secret));
        String separator = uri.getRawQuery() == null ? "?" : "&";
        return URI.create(uri + separator + "timestamp=" + timestamp + "&sign="
                + URLEncoder.encode(sign, StandardCharsets.UTF_8));
    }

    private static byte[] hmac(String secret, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    /**
     * Feishu custom-bot signature: HMAC-SHA256 over an empty string, keyed with {@code timestamp + "\n" + secret},
     * Base64-encoded. The timestamp and sign travel inside the JSON body rather than in headers.
     */
    private static String feishuSign(String secret, long timestamp) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec((timestamp + "\n" + secret).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    /** Feishu's body-level verdict: code 0 accepts, any other code refuses the message. */
    private static boolean feishuAccepted(String responseBody) {
        if (responseBody == null) {
            return false;
        }
        String compact = responseBody.replace(" ", "");
        return compact.contains("\"code\":0") || compact.contains("\"StatusCode\":0");
    }

    private static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append("\\u").append(HexFormat.of().toHexDigits(c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
