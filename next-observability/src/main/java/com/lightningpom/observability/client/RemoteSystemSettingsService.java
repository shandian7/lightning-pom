package com.lightningpom.observability.client;

import com.lightningpom.core.observation.MetricRetention;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * The metric retention windows, read from the service that owns the settings.
 *
 * <p>A cleanup pass cannot act on a table it does not own: it asks, so the window it enforces is the one an operator
 * set rather than a second copy that drifts the first time the schema changes.
 */
@Component
public final class RemoteSystemSettingsService implements SystemSettingsService {

    private static final String SERVICE = "system-config";

    private final RestClient http;

    public RemoteSystemSettingsService(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.system-config.url:http://system-config:8080}") String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public MetricRetention retention() {
        RetentionView answer = http.post()
                .uri("/internal/system-settings/retention")
                .contentType(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(RetentionView.class);
        if (answer == null) {
            throw new IllegalStateException(SERVICE + " answered a retention read with nothing");
        }
        return new MetricRetention(Duration.ofMillis(answer.rawMillis()), Duration.ofMillis(answer.rollupMillis()));
    }

    public record RetentionView(long rawMillis, long rollupMillis) {}
}
