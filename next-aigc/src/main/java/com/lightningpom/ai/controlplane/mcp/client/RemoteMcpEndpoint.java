package com.lightningpom.ai.controlplane.mcp.client;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

/**
 * Connection-side projection of a remote MCP server. It deliberately does not reference the WP1
 * McpServer record; the future adapter can pass decrypted headers and a tightened timeout directly.
 *
 * <p>{@code protocolInfo}, when present, carries a previously negotiated version and session for
 * diagnostics/resume. It is not trusted: {@code initialize()} always negotiates a fresh session.
 */
public record RemoteMcpEndpoint(
        URI url, Map<String, String> headers, Duration requestTimeout, ProtocolInfo protocolInfo) {

    public RemoteMcpEndpoint {
        if (url == null) {
            throw new IllegalArgumentException("url is required");
        }
        headers = McpHeaderPolicy.validate(headers == null ? Map.of() : headers);
        if (requestTimeout != null && (requestTimeout.isZero() || requestTimeout.isNegative())) {
            throw new IllegalArgumentException("requestTimeout must be positive");
        }
    }

    public RemoteMcpEndpoint(String url, Map<String, String> headers, Duration requestTimeout) {
        this(URI.create(url), headers, requestTimeout, null);
    }

    public RemoteMcpEndpoint(URI url, Map<String, String> headers, Duration requestTimeout) {
        this(url, headers, requestTimeout, null);
    }

    public RemoteMcpEndpoint(URI url, Map<String, String> headers) {
        this(url, headers, null, null);
    }

    public String protocolVersion() {
        return protocolInfo == null ? null : protocolInfo.version();
    }

    public String sessionId() {
        return protocolInfo == null ? null : protocolInfo.sessionId();
    }

    /** Optional previously negotiated state; values are never included in this record's URL-safe output. */
    public record ProtocolInfo(String version, String sessionId) {
        public ProtocolInfo {
            if (version != null && version.isBlank()) {
                version = null;
            }
            if (sessionId != null) {
                if (sessionId.isBlank()
                        || sessionId.length() > 512
                        || sessionId.indexOf('\r') >= 0
                        || sessionId.indexOf('\n') >= 0) {
                    throw new IllegalArgumentException("invalid MCP session id");
                }
            }
        }
    }

    @Override
    public String toString() {
        // Never generate a record dump containing header values or endpoint path/query details.
        return "RemoteMcpEndpoint[host=" + url.getHost() + ", headers=" + headers.size() + "]";
    }
}
