package com.lightningpom.observability.controlplane.alert;

import static com.lightningpom.core.alert.AlertChannelSender.Delivery;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import java.net.InetAddress;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * The channel-type routing and the one DNS read the sender makes.
 *
 * <p>A webhook must never be delivered by the mail transport or vice versa - the two transports have different
 * credentials, and a mis-route would hand a webhook token to an SMTP server. {@link DefaultAlertChannelSender}
 * is the switch; {@link HostResolver#system()} is the seam the outbound policy tests replace, and here it simply
 * has to answer for a name that resolves without any network.
 */
class AlertRoutingTest {

    private static final Instant AT = Instant.parse("2026-11-16T12:00:00Z");

    @Test
    void webhooksAreSentByTheWebhookTransportOnly() {
        WebhookAlertSender webhooks = mock(WebhookAlertSender.class);
        EmailAlertSender emails = mock(EmailAlertSender.class);
        DefaultAlertChannelSender sender = new DefaultAlertChannelSender(webhooks, emails);
        AlertChannel channel = mock(AlertChannel.class);
        AlertChannelConfig.Webhook config = mock(AlertChannelConfig.Webhook.class);
        Delivery delivery = mock(Delivery.class);
        when(webhooks.send(channel, config, "subject", "body", AT)).thenReturn(delivery);

        assertSame(delivery, sender.send(channel, config, "subject", "body", AT));
        verifyNoInteractions(emails);
    }

    @Test
    void emailsAreSentByTheMailTransportOnly() {
        WebhookAlertSender webhooks = mock(WebhookAlertSender.class);
        EmailAlertSender emails = mock(EmailAlertSender.class);
        DefaultAlertChannelSender sender = new DefaultAlertChannelSender(webhooks, emails);
        AlertChannel channel = mock(AlertChannel.class);
        AlertChannelConfig.Email config = mock(AlertChannelConfig.Email.class);
        Delivery delivery = mock(Delivery.class);
        when(emails.send(channel, config, "subject", "body", AT)).thenReturn(delivery);

        assertSame(delivery, sender.send(channel, config, "subject", "body", AT));
        verifyNoInteractions(webhooks);
    }

    @Test
    void theSystemResolverAnswersForLocalhost() throws Exception {
        InetAddress[] addresses = HostResolver.system().resolve("localhost");

        assertNotNull(addresses);
        assertTrue(addresses.length >= 1, "localhost resolves");
        for (InetAddress address : addresses) {
            assertTrue(address.isLoopbackAddress(), "every answer for localhost is loopback");
        }
    }
}
