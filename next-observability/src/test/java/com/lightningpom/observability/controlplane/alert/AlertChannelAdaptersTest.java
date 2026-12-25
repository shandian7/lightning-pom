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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.controlplane.crypto.AesGcmAlertChannelCipher;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class AlertChannelAdaptersTest {

    private static final Instant AT = Instant.parse("2026-11-16T12:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void theCipherRoundTripsBothConfigsAndFailsClosed() {
        CredentialKeyring keys = new CredentialKeyring(Map.of(1, key(1), 2, key(2)), 2);
        AesGcmAlertChannelCipher cipher = new AesGcmAlertChannelCipher(keys);

        AlertChannelConfig.Webhook webhook = new AlertChannelConfig.Webhook(
                "https://hooks.example.com/path?token=abc", AlertChannelProvider.DINGTALK, "secret", 5_000);
        AlertChannelConfig.Email email = new AlertChannelConfig.Email(
                "smtp.example.com",
                587,
                "user",
                "password",
                "alerts@example.com",
                "LightningPom",
                "oncall@example.com",
                AlertChannelConfig.Security.STARTTLS,
                5_000);

        AlertChannelConfig.Webhook readWebhook = (AlertChannelConfig.Webhook) cipher.open(cipher.seal(webhook));
        assertEquals(webhook.url(), readWebhook.url());
        assertEquals(webhook.provider(), readWebhook.provider());
        assertEquals(webhook.signingSecret(), readWebhook.signingSecret());
        AlertChannelConfig.Email readEmail = (AlertChannelConfig.Email) cipher.open(cipher.seal(email));
        assertEquals(email, readEmail);
        assertEquals("smtp.example.com:587", readEmail.endpointHint());

        assertThrows(IllegalStateException.class, () -> cipher.open(new SealedSecret("not-an-envelope", 2)));
    }

    @Test
    void theOutboundPolicyRefusesLoopbackAndMixedAnswers() throws Exception {
        AlertOutboundPolicy strict = AlertOutboundPolicy.strict();
        HostResolver loopback = host -> new InetAddress[] {InetAddress.getByName("127.0.0.1")};
        assertThrows(
                IllegalArgumentException.class,
                () -> strict.requireAllowed(URI.create("https://hooks.example.com/x"), loopback));

        HostResolver mixed =
                host -> new InetAddress[] {InetAddress.getByName("203.0.113.10"), InetAddress.getByName("10.0.0.1")};
        assertThrows(
                IllegalArgumentException.class,
                () -> strict.requireAllowed(URI.create("https://hooks.example.com/x"), mixed));

        HostResolver publicOnly = host -> new InetAddress[] {InetAddress.getByName("203.0.113.10")};
        assertEquals(
                "203.0.113.10",
                strict.requireAllowed(URI.create("https://hooks.example.com/x"), publicOnly)
                        .getHostAddress());
        assertThrows(
                IllegalArgumentException.class,
                () -> strict.requireAllowed(URI.create("http://hooks.example.com/x"), publicOnly),
                "plain http is refused unless the deployment says otherwise");

        AlertOutboundPolicy privateAllowed = new AlertOutboundPolicy(false, true, Set.of());
        assertEquals(
                "10.0.0.1",
                privateAllowed
                        .requireAllowed(URI.create("https://internal.example.com/x"), host ->
                                new InetAddress[] {InetAddress.getByName("10.0.0.1")})
                        .getHostAddress());
    }

    @Test
    void aGenericWebhookCarriesItsSignatureAndTestBody() throws Exception {
        CapturingHttp http = new CapturingHttp();
        HostResolver resolver = host -> new InetAddress[] {InetAddress.getByName("203.0.113.10")};
        WebhookAlertSender sender = new WebhookAlertSender(AlertOutboundPolicy.strict(), resolver, http);

        AlertChannelSender.Delivery delivery = sender.send(
                channel(AlertChannelProvider.GENERIC, "https://hooks.example.com/alert"),
                new AlertChannelConfig.Webhook(
                        "https://hooks.example.com/alert", AlertChannelProvider.GENERIC, "top-secret", 5_000),
                "LightningPom 测试通知",
                "这是一条测试通知。",
                AT);

        assertTrue(delivery.sent());
        assertEquals("203.0.113.10", http.address);
        assertTrue(http.body.contains("\"test\":true"));
        assertEquals(Long.toString(AT.getEpochSecond()), http.headers.get("X-LightningPom-Timestamp"));
        String expected = "sha256=" + hex(hmac("top-secret", AT.getEpochSecond() + "." + http.body));
        assertEquals(expected, http.headers.get("X-LightningPom-Signature"));
    }

    @Test
    void dingTalkGetsItsOwnSignatureAndNon2xxIsNotSent() throws Exception {
        CapturingHttp http = new CapturingHttp();
        HostResolver resolver = host -> new InetAddress[] {InetAddress.getByName("203.0.113.10")};
        WebhookAlertSender sender = new WebhookAlertSender(AlertOutboundPolicy.strict(), resolver, http);

        sender.send(
                channel(AlertChannelProvider.DINGTALK, "https://oapi.dingtalk.com/robot/send?access_token=t"),
                new AlertChannelConfig.Webhook(
                        "https://oapi.dingtalk.com/robot/send?access_token=t",
                        AlertChannelProvider.DINGTALK,
                        "ding-secret",
                        5_000),
                "subject",
                "body",
                AT);

        assertTrue(http.uri.getRawQuery().contains("timestamp="));
        assertTrue(http.uri.getRawQuery().contains("sign="));
        assertTrue(http.body.contains("\"msgtype\":\"text\""));

        http.status = 500;
        AlertChannelSender.Delivery failed = sender.send(
                channel(AlertChannelProvider.GENERIC, "https://hooks.example.com/alert"),
                new AlertChannelConfig.Webhook(
                        "https://hooks.example.com/alert", AlertChannelProvider.GENERIC, "top-secret", 5_000),
                "subject",
                "body",
                AT);
        assertFalse(failed.sent());
        assertEquals("HTTP 500", failed.detail());
    }

    private static AlertChannel channel(AlertChannelProvider provider, String url) {
        return new AlertChannel(
                UUID.randomUUID(),
                TENANT,
                "ops",
                AlertChannelKind.WEBHOOK,
                provider,
                URI.create(url).getHost(),
                new SealedSecret("sealed", 1),
                true,
                "operator",
                AT,
                "operator",
                AT);
    }

    private static byte[] key(int seed) {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (seed * 31 + i);
        }
        return key;
    }

    private static byte[] hmac(String secret, String value) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }

    private static final class CapturingHttp implements WebhookHttpClient {

        private URI uri;
        private String address;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private String body;
        private int status = 200;

        @Override
        public Response post(URI uri, InetAddress address, Map<String, String> headers, byte[] body, int timeout) {
            this.uri = uri;
            this.address = address.getHostAddress();
            this.headers.putAll(headers);
            this.body = new String(body, StandardCharsets.UTF_8);
            return new Response(status, "");
        }
    }
}
