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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.asset.SealedSecret;
import java.net.InetAddress;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * What an outbound alert may reach, and the SMTP sender's refusal to reach anything else.
 *
 * <p>The webhook sender has always asked this question; the SMTP sender did not, which left a tenant-supplied
 * host pointing the control plane at any machine inside the deployment. These cases are the answer to that:
 * the destinations a deployment refuses, the ones it can be told to allow, and the delivery a refusal produces.
 */
class AlertOutboundPolicyTest {

    private static final Instant AT = Instant.parse("2026-11-16T12:00:00Z");

    @Test
    void loopbackIsRefused() {
        assertRefused("127.0.0.1");
    }

    @Test
    void theWholeLoopbackRangeIsRefused() {
        assertRefused("127.1.2.3");
    }

    @Test
    void theUnspecifiedAddressIsRefused() {
        assertRefused("0.0.0.0");
    }

    @Test
    void linkLocalIsRefused() {
        assertRefused("169.254.169.254");
    }

    @Test
    void multicastIsRefused() {
        assertRefused("224.0.0.1");
    }

    @Test
    void privateIsRefusedUntilTheDeploymentSaysOtherwise() {
        assertRefused("10.1.2.3");
        assertRefused("192.168.1.10");
        assertRefused("172.16.0.9");
    }

    @Test
    void carrierGradeNatIsRefusedUntilTheDeploymentSaysOtherwise() {
        assertRefused("100.64.0.1");
    }

    @Test
    void theIpv6UniqueLocalRangeIsRefusedUntilTheDeploymentSaysOtherwise() {
        assertRefused("fd00::1");
    }

    @Test
    void aDeploymentThatNamesItsPrivateNetworkMayReachIt() {
        AlertOutboundPolicy policy = new AlertOutboundPolicy(false, true, java.util.Set.of());

        InetAddress address = policy.requireAllowedHost("10.1.2.3", resolving("10.1.2.3"));

        assertEquals("10.1.2.3", address.getHostAddress());
    }

    @Test
    void aPublicAddressIsAllowed() {
        AlertOutboundPolicy policy = AlertOutboundPolicy.strict();

        InetAddress address = policy.requireAllowedHost("93.184.216.34", resolving("93.184.216.34"));

        assertEquals("93.184.216.34", address.getHostAddress());
    }

    @Test
    void aHostOutsideTheDeploymentAllowlistIsRefused() {
        AlertOutboundPolicy policy = new AlertOutboundPolicy(false, false, java.util.Set.of("hooks.example.com"));

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> policy.requireAllowedHost("smtp.example.net", resolving("93.184.216.34")));

        assertTrue(refused.getMessage().contains("allowlist"), refused.getMessage());
    }

    @Test
    void aHostThatDoesNotResolveIsRefused() {
        AlertOutboundPolicy policy = AlertOutboundPolicy.strict();

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> policy.requireAllowedHost("nowhere.invalid", host -> {
                    throw new java.net.UnknownHostException("nowhere.invalid");
                }));

        assertTrue(refused.getMessage().contains("does not resolve"), refused.getMessage());
    }

    @Test
    void onePrivateAnswerRefusesTheWholeHost() {
        AlertOutboundPolicy policy = AlertOutboundPolicy.strict();

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> policy.requireAllowedHost("mixed.example.com", host ->
                        new InetAddress[] {InetAddress.getByName("93.184.216.34"), InetAddress.getByName("10.0.0.1")}));

        assertTrue(refused.getMessage().contains("non-public"), refused.getMessage());
    }

    @Test
    void theSmtpSenderRefusesADestinationInsideTheDeploymentAndOpensNoSocket() {
        EmailAlertSender sender = new EmailAlertSender(AlertOutboundPolicy.strict(), resolving("10.1.2.3"));

        AlertChannelSender.Delivery delivery = sender.send(channel(), email("10.1.2.3", 25), "subject", "body", AT);

        assertFalse(delivery.sent(), "a refused destination is not a delivery");
        assertFalse(delivery.retryable(), "the same host will be refused next time too");
        assertTrue(delivery.detail().contains("outbound policy"), delivery.detail());
    }

    @Test
    void theSmtpSenderAcceptsADeploymentThatAllowsThePrivateNetwork() {
        EmailAlertSender sender =
                new EmailAlertSender(new AlertOutboundPolicy(false, true, java.util.Set.of()), resolving("10.1.2.3"));

        AlertChannelSender.Delivery delivery = sender.send(channel(), email("10.1.2.3", 25), "subject", "body", AT);

        // Nothing is listening on 10.1.2.3:25, so the conversation fails rather than being refused. The
        // distinction the delivery carries is the point - a refusal names the policy, a failure names the
        // conversation.
        assertFalse(delivery.sent());
        assertTrue(delivery.retryable(), "a transport failure is worth another attempt: " + delivery.detail());
        assertFalse(delivery.detail().contains("outbound policy"), delivery.detail());
    }

    private static void assertRefused(String address) {
        AlertOutboundPolicy policy = AlertOutboundPolicy.strict();

        IllegalArgumentException refused = assertThrows(
                IllegalArgumentException.class,
                () -> policy.requireAllowedHost(address, resolving(address)),
                address + " must not be reachable");

        assertTrue(refused.getMessage().contains("non-public"), refused.getMessage());
    }

    private static HostResolver resolving(String address) {
        return host -> new InetAddress[] {InetAddress.getByName(address)};
    }

    private static AlertChannel channel() {
        return new AlertChannel(
                UUID.randomUUID(),
                TenantId.STANDALONE,
                "ops",
                AlertChannelKind.EMAIL,
                null,
                "smtp.example.com",
                new SealedSecret("sealed", 1),
                true,
                "operator",
                AT,
                "operator",
                AT);
    }

    private static AlertChannelConfig.Email email(String host, int port) {
        return new AlertChannelConfig.Email(
                host,
                port,
                "user",
                "password",
                "alerts@example.com",
                "LightningPom",
                "oncall@example.com",
                AlertChannelConfig.Security.STARTTLS,
                2_000);
    }
}
