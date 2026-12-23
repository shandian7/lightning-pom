package com.lightningpom.asset.client;

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseInfo;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The release channel, reached over system-config's internal door. */
public final class RemoteReleaseChannel implements ReleaseChannel {

    private final RestClient http;

    public RemoteReleaseChannel(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public Optional<ReleaseInfo> latest(String component) {
        ReleaseInfo answer = RemoteCall.call(
                "system-config",
                "ReleaseChannel.latest",
                () -> http.post()
                        .uri("/internal/release-channel/latest")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ChannelRequest(component, null))
                        .retrieve()
                        .body(ReleaseInfo.class));
        return Optional.ofNullable(answer);
    }

    @Override
    public Optional<ReleaseInfo> byVersion(String component, String version) {
        ReleaseInfo answer = RemoteCall.call(
                "system-config",
                "ReleaseChannel.byVersion",
                () -> http.post()
                        .uri("/internal/release-channel/by-version")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ChannelRequest(component, version))
                        .retrieve()
                        .body(ReleaseInfo.class));
        return Optional.ofNullable(answer);
    }

    public record ChannelRequest(String component, String version) {}
}
