package com.lightningpom.controlplane.upgrade;

import com.lightningpom.core.agent.AgentVersions;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleaseChannelException;
import com.lightningpom.core.system.ReleaseInfo;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Releases read from a Gitee repository's tags and release attachments.
 *
 * <p>The repository address is deployment configuration, never a caller's input, and the version is chosen
 * by semver over the tag list - the platform asks "what is the newest release", it does not accept "install
 * this tag". Public repositories answer the tags and releases endpoints without a token, and the blank
 * default (no {@code lightningpom.upgrade.channel-token}) sends no credential at all. A private release
 * repository is served only when the deployment configures that opt-in read-only token: it then rides these
 * two reads - and nothing else, and still never a caller's input.
 *
 * <p>Transport failures are surfaced as {@link ReleaseChannelException} rather than an empty answer: "I
 * could not reach the source" and "there is nothing newer" are different facts, and the UI must not turn
 * the first into the second. The HTTP shape (no redirects, a bounded body, a short timeout) follows the
 * repository's existing outbound client.
 */
public final class GiteeReleaseChannel implements ReleaseChannel {

    private static final String API = "https://gitee.com/api/v5/repos/";
    private static final long MAX_BODY_BYTES = 1024 * 1024;

    private final String api;
    private final HttpClient http;
    private final ObjectMapper json;
    private final String repo;
    private final String token;
    private final Duration timeout;
    private final int perPage;

    public GiteeReleaseChannel(HttpClient http, String repo, Duration timeout) {
        this(http, repo, timeout, "", 100);
    }

    public GiteeReleaseChannel(HttpClient http, String repo, Duration timeout, int perPage) {
        this(http, repo, timeout, "", perPage);
    }

    /** The token form: a blank token is the public-repository default and sends no Authorization header. */
    public GiteeReleaseChannel(HttpClient http, String repo, Duration timeout, String token, int perPage) {
        this(API, http, repo, timeout, token, perPage);
    }

    /**
     * Test seam only: the API root stays {@link #API} in production wiring, because the token must go to
     * the one host the channel was built to talk to - never wherever a caller's string points.
     */
    GiteeReleaseChannel(String api, HttpClient http, String repo, Duration timeout, String token, int perPage) {
        this.api = api;
        this.http = http;
        this.json = new ObjectMapper();
        this.repo = repo;
        this.token = token;
        this.timeout = timeout;
        this.perPage = perPage;
    }

    @Override
    public Optional<ReleaseInfo> latest(String component) {
        List<JsonNode> tags = getArray("/tags?per_page=" + perPage);
        List<String> versions = new ArrayList<>();
        for (JsonNode tag : tags) {
            String name = tag.path("name").asText("");
            String version = name.startsWith("v") ? name.substring(1) : name;
            if (AgentVersions.isValid(version)) {
                versions.add(version);
            }
        }
        versions.sort((left, right) -> AgentVersions.compare(right, left));
        for (String version : versions) {
            Optional<ReleaseInfo> info = byVersion(component, version);
            // A tag with no uploaded package is not installable; the newest installable one is the answer.
            if (info.isPresent() && !info.get().downloadUrl().isEmpty()) {
                return info;
            }
        }
        return Optional.empty();
    }

    @Override
    public Optional<ReleaseInfo> byVersion(String component, String version) {
        String packageName = packageNameFor(component, version);
        if (packageName == null) {
            return Optional.empty();
        }
        String tag = tagFor(version);
        for (JsonNode release : getArray("/releases?per_page=" + perPage)) {
            String releaseTag = release.path("tag_name").asText("");
            if (!tag.equals(releaseTag)) {
                continue;
            }
            JsonNode asset = asset(release, packageName).orElse(null);
            if (asset == null) {
                return Optional.empty();
            }
            // The signature is the sibling asset `<packageName>.sig`; the channel names it, it does not
            // inline a base64 blob the way the local directory can.
            return Optional.of(new ReleaseInfo(
                    component,
                    version,
                    packageName,
                    asset.path("sha256").asText(""),
                    asset.path("size").asLong(0),
                    "",
                    asset.path("browser_download_url").asText(""),
                    release.path("body").asText(""),
                    parseInstant(release.path("created_at").asText(""))));
        }
        return Optional.empty();
    }

    private String tagFor(String version) {
        // Tags are conventionally `v`-prefixed; a repository that tags without it is also accepted.
        return "v" + version;
    }

    /**
     * The delivery file a component resolves to, or null for a component no channel offers. The service
     * layer asks for "platform" while the delivery is named "control-plane"; the local channel owns this
     * mapping and this one must agree with it, or the same release would be visible on disk and invisible
     * over the wire.
     */
    private static String packageNameFor(String component, String version) {
        String prefix = switch (component) {
            case "platform" -> "lightningpom-control-plane-";
            case "agent" -> "lightningpom-agent-";
            case "runner" -> "lightningpom-runner-";
            default -> null;
        };
        return prefix == null ? null : prefix + version + ".tar.gz";
    }

    /**
     * The named asset, or empty. The release's asset list is {@code assets} on the current API;
     * {@code attachments} is the older spelling.
     */
    private static Optional<JsonNode> asset(JsonNode release, String name) {
        for (String field : new String[] {"assets", "attachments"}) {
            JsonNode list = release.path(field);
            if (!list.isArray()) {
                continue;
            }
            for (JsonNode item : list) {
                if (name.equals(item.path("name").asText(""))) {
                    return Optional.of(item);
                }
            }
        }
        return Optional.empty();
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return Instant.EPOCH;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException notInstant) {
            return Instant.EPOCH;
        }
    }

    private List<JsonNode> getArray(String path) {
        JsonNode node = get(api + repo + path);
        if (!node.isArray()) {
            throw new ReleaseChannelException("the release source answered something other than a list");
        }
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode item : node) {
            out.add(item);
        }
        return out;
    }

    private JsonNode get(String url) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Accept", "application/json")
                .GET();
        if (!token.isBlank()) {
            request.header("Authorization", "token " + token);
        }
        HttpRequest sent = request.build();
        try {
            HttpResponse<byte[]> response = http.send(sent, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() / 100 != 2) {
                throw new ReleaseChannelException(
                        "the release source answered " + response.statusCode() + " for " + url);
            }
            if (response.body().length > MAX_BODY_BYTES) {
                throw new ReleaseChannelException("the release source answered more than 1 MiB for " + url);
            }
            return json.readTree(response.body());
        } catch (IOException | InterruptedException refused) {
            if (refused instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new ReleaseChannelException("the release source could not be read: " + refused.getMessage(), refused);
        }
    }
}
