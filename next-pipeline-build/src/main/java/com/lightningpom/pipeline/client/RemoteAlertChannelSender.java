package com.lightningpom.pipeline.client;

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelSender;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Sending one alert, answered by the service that owns the transports.
 *
 * <p>Only the channel's id and the message cross: the endpoint, the provider and the sealed credential stay with
 * observability, which opens them under its own key. A stage therefore cannot read - or leak - an SMTP password
 * it only ever needed to name a channel.
 */
final class RemoteAlertChannelSender implements AlertChannelSender {

    private static final String SERVICE = "observability";

    private final RestClient http;

    RemoteAlertChannelSender(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Delivery send(AlertChannel channel, AlertChannelConfig config, String subject, String body, Instant now) {
        DeliveryView answer = RemoteCall.call(
                SERVICE,
                "AlertChannelSender.send",
                () -> http.post()
                        .uri("/internal/alerts/send")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new SendRequest(
                                channel.tenant().value().toString(),
                                channel.id().toString(),
                                subject,
                                body))
                        .retrieve()
                        .body(DeliveryView.class));
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered an alert send with no verdict");
        }
        return new Delivery(answer.sent(), answer.detail(), answer.retryable());
    }

    /** Which channel and the two lines; the envelope never leaves the owning service. */
    public record SendRequest(String tenant, String channelId, String subject, String body) {}

    public record DeliveryView(boolean sent, String detail, boolean retryable) {}
}
