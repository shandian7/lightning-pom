package com.lightningpom.observability.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelSender.Delivery;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.observability.controlplane.alert.DefaultAlertChannelSender;
import java.time.Clock;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * One outbound alert, sent by the service that owns the transports.
 *
 * <p>Whoever triggers a notification - a pipeline stage above all - knows which channel it named, not how to
 * reach it: the endpoint, the provider and the sealed credentials live here. The caller therefore names the
 * channel and the message; this side opens the envelope with its own key and hands the fixed body to the sender,
 * answering only the verdict.
 */
@RestController
@RequestMapping("/internal/alerts")
public class AlertDeliveryInternalController {

    private final AlertChannelStore channels;
    private final AlertChannelCipher cipher;
    private final DefaultAlertChannelSender sender;
    private final Clock clock;

    public AlertDeliveryInternalController(
            AlertChannelStore channels, AlertChannelCipher cipher, DefaultAlertChannelSender sender, Clock clock) {
        this.channels = channels;
        this.cipher = cipher;
        this.sender = sender;
        this.clock = clock;
    }

    @PostMapping("/send")
    public DeliveryView send(@RequestBody SendRequest request) {
        AlertChannel channel = channels.find(TenantId.parse(request.tenant()), UUID.fromString(request.channelId()))
                .orElseThrow();
        AlertChannelConfig config = cipher.open(channel.config());
        Delivery delivery = sender.send(channel, config, request.subject(), request.body(), clock.instant());
        return new DeliveryView(delivery.sent(), delivery.detail(), delivery.retryable());
    }

    /** Which channel, and the two lines every transport needs; no plaintext credential ever travels. */
    public record SendRequest(String tenant, String channelId, String subject, String body) {}

    public record DeliveryView(boolean sent, String detail, boolean retryable) {}
}
