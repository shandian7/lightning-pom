package com.lightningpom.controlplane.mcp.client;

import com.lightningpom.controlplane.mcp.client.McpHttpTransport.Exchange;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.JsonNode;

/**
 * Streamable HTTP MCP client for the initialize/tools subset. One instance represents one server
 * endpoint and its current session. It is safe to cancel the single active call from another thread;
 * concurrent calls are supported at the HTTP layer but session rebuild is synchronized.
 */
public final class RemoteMcpClient implements AutoCloseable {

    public static final String PREFERRED_PROTOCOL = "2025-11-25";
    public static final String FALLBACK_PROTOCOL = "2025-06-18";
    public static final String CLIENT_VERSION = "1.0.0";
    private static final Set<String> SUPPORTED = Set.of(PREFERRED_PROTOCOL, FALLBACK_PROTOCOL);

    private final RemoteMcpEndpoint endpoint;
    private final McpClientProperties properties;
    private final McpHttpTransport transport;
    private final boolean ownsTransport;
    private final McpToolResultMapper resultMapper;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final Clock clock;
    private volatile String sessionId;
    private volatile String protocolVersion;
    private final AtomicReference<RemoteMcpCall> currentCall = new AtomicReference<>();

    public RemoteMcpClient(RemoteMcpEndpoint endpoint, McpClientProperties properties) {
        this(endpoint, properties, new McpHttpTransport(properties), true, Clock.systemUTC());
    }

    public RemoteMcpClient(RemoteMcpEndpoint endpoint, McpClientProperties properties, Clock clock) {
        this(endpoint, properties, new McpHttpTransport(properties), true, clock);
    }

    public RemoteMcpClient(RemoteMcpEndpoint endpoint, McpHttpTransport transport) {
        this(endpoint, transport.properties(), transport, false, Clock.systemUTC());
    }

    public RemoteMcpClient(
            RemoteMcpEndpoint endpoint,
            McpClientProperties properties,
            McpNetworkGuard guard,
            McpHttpTransport transport) {
        this(validate(endpoint, guard), properties, transport, false, Clock.systemUTC());
    }

    private RemoteMcpClient(
            RemoteMcpEndpoint endpoint,
            McpClientProperties properties,
            McpHttpTransport transport,
            boolean ownsTransport,
            Clock clock) {
        this.endpoint =
                validate(endpoint, new McpNetworkGuard(AddressPolicy.from(properties), properties.maxUrlLength()));
        this.properties = properties;
        this.transport = transport;
        this.ownsTransport = ownsTransport;
        this.resultMapper = new McpToolResultMapper(properties);
        this.clock = clock;
        if (!properties.enabled()) {
            throw new McpTransportException(McpTransportException.Category.DISABLED);
        }
    }

    private static RemoteMcpEndpoint validate(RemoteMcpEndpoint endpoint, McpNetworkGuard guard) {
        guard.validateUrl(endpoint.url().toString());
        return endpoint;
    }

    public String sessionId() {
        return sessionId;
    }

    public String negotiatedProtocolVersion() {
        return protocolVersion;
    }

    /** Performs initialize + notifications/initialized and stores the optional session header. */
    public synchronized InitializeInfo initialize() {
        ensureOpen();
        long id = transport.nextRequestId();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("protocolVersion", PREFERRED_PROTOCOL);
        params.put("capabilities", Map.of());
        params.put("clientInfo", Map.of("name", "lightningpom", "version", CLIENT_VERSION));
        JsonNode result = request(id, "initialize", params, null, properties.initializeTimeout(), true);
        String negotiated = result.path("protocolVersion").asText("");
        if (!SUPPORTED.contains(negotiated)) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL_UNSUPPORTED);
        }
        protocolVersion = negotiated;
        // The session header was captured by request() before the response body was parsed.
        notifyInitialized();
        started.set(true);
        return new InitializeInfo(protocolVersion, sessionId);
    }

    private void notifyInitialized() {
        long id = transport.nextRequestId();
        request(id, "notifications/initialized", Map.of(), null, properties.requestTimeout(), true);
    }

    /** Lists every cursor page and enforces the 200-tool ceiling across the whole catalogue. */
    public List<RemoteMcpTool> listTools() {
        ensureOpen();
        try {
            return listAllPages();
        } catch (McpTransportException failure) {
            // Only a session that actually had an id may be rebuilt. Exactly one retry, and only
            // for tools/list; callTool has no equivalent catch/retry.
            if (failure.categoryKind() == McpTransportException.Category.SESSION_EXPIRED && sessionId != null) {
                sessionId = null;
                initialize();
                return listAllPages();
            }
            throw failure;
        }
    }

    private List<RemoteMcpTool> listAllPages() {
        List<RemoteMcpTool> tools = new ArrayList<>();
        String cursor = null;
        Set<String> seenCursors = new HashSet<>();
        int pages = 0;
        do {
            if (++pages > properties.maxToolsPerServer() + 1) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL);
            }
            Map<String, Object> params = new LinkedHashMap<>();
            if (cursor != null) {
                params.put("cursor", cursor);
            }
            JsonNode result = request(transport.nextRequestId(), "tools/list", params, null, timeoutForRequest(), true);
            JsonNode page = result.get("tools");
            if (page == null || !page.isArray()) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL);
            }
            for (JsonNode node : page) {
                if (tools.size() >= properties.maxToolsPerServer()) {
                    throw new McpTransportException(McpTransportException.Category.TOOL_BUDGET_EXCEEDED);
                }
                tools.add(parseTool(node));
            }
            JsonNode next = result.get("nextCursor");
            if (next == null || next.isNull()) {
                cursor = null;
            } else if (!next.isTextual()
                    || next.asText().isBlank()
                    || next.asText().length() > 4_096
                    || !seenCursors.add(next.asText())) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL);
            } else {
                cursor = next.asText();
            }
        } while (cursor != null);
        return List.copyOf(tools);
    }

    private RemoteMcpTool parseTool(JsonNode node) {
        if (!node.isObject()) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        String name = node.path("name").asText("");
        if (name.isEmpty() || name.length() > 200 || !name.matches("[A-Za-z0-9_.:-]+")) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        JsonNode schema = node.get("inputSchema");
        if (schema == null || !schema.isObject()) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        if (McpClientJson.writeBytes(node).length > properties.maxToolDefinitionBytes()) {
            throw new McpTransportException(McpTransportException.Category.TOOL_BUDGET_EXCEEDED);
        }
        Map<String, Object> definition = McpClientJson.map(node);
        Map<String, Object> input = McpClientJson.map(schema);
        JsonNode annotations = node.get("annotations");
        Map<String, Object> annotationMap =
                annotations != null && annotations.isObject() ? McpClientJson.map(annotations) : Map.of();
        return new RemoteMcpTool(name, node.path("description").asText(""), input, annotationMap, definition);
    }

    public McpToolResult callTool(String name, Map<String, Object> arguments) {
        RemoteMcpCall call = newCall(name, arguments);
        return callTool(call);
    }

    /** Creates a handle whose cancel() may be invoked from another thread before or during execution. */
    public RemoteMcpCall newCall(String name, Map<String, Object> arguments) {
        if (name == null || name.isBlank() || arguments == null) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", name);
        params.put("arguments", arguments);
        return new RemoteMcpCall(transport.nextRequestId(), "tools/call", params, clock);
    }

    public McpToolResult callTool(RemoteMcpCall call) {
        ensureOpen();
        if (call == null || !call.method().equals("tools/call") || !started.get()) {
            throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED);
        }
        currentCall.set(call);
        call.attach(Thread.currentThread());
        call.onCancelNotify(() -> sendCancelledNotification(call));
        try {
            JsonNode result = request(call.id(), call.method(), call.params(), call, timeoutForRequest(), false);
            if (call.cancelled()) {
                throw new McpTransportException(McpTransportException.Category.CANCELLED);
            }
            return resultMapper.map(result);
        } catch (McpTransportException failure) {
            // A cancel can land while the SSE parser is still deciding that the truncated stream is a
            // protocol error. The cancellation always wins: the call did not produce a usable answer.
            if (call.cancelled()) {
                throw new McpTransportException(McpTransportException.Category.CANCELLED);
            }
            throw failure;
        } finally {
            call.finish();
            currentCall.compareAndSet(call, null);
        }
    }

    private Duration timeoutForRequest() {
        return properties.capRequestTimeout(endpoint.requestTimeout());
    }

    private JsonNode request(
            long id,
            String method,
            Map<String, Object> params,
            RemoteMcpCall owner,
            Duration timeout,
            boolean requestResponse) {
        ensureOpen();
        boolean notification = method.startsWith("notifications/");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        if (!notification) {
            body.put("id", id);
        }
        body.put("method", method);
        body.put("params", params == null ? Map.of() : params);
        Exchange exchange = null;
        try {
            exchange = transport.open(id, owner, endpoint, body, sessionId, protocolVersion, timeout, notification);
            int status = exchange.status();
            if (status >= 300 && status < 400) {
                throw new McpTransportException(McpTransportException.Category.REDIRECT_BLOCKED, status);
            }
            if (status == 401 || status == 403) {
                throw new McpTransportException(McpTransportException.Category.AUTH, status);
            }
            if (status == 404) {
                throw new McpTransportException(McpTransportException.Category.SESSION_EXPIRED, status);
            }
            if (status == 408 || status == 504) {
                throw new McpTransportException(McpTransportException.Category.TIMEOUT, status);
            }
            if (status == 429 || status >= 500) {
                throw new McpTransportException(McpTransportException.Category.UNAVAILABLE, status);
            }
            if (status < 200 || status >= 300) {
                throw new McpTransportException(McpTransportException.Category.REQUEST_REJECTED, status);
            }
            String newSession = exchange.sessionHeader();
            if (newSession != null) {
                sessionId = newSession;
            }
            if (status == 202) {
                if (!notification) {
                    throw new McpTransportException(McpTransportException.Category.PROTOCOL, status);
                }
                return null;
            }
            if (status != 200) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL, status);
            }
            String contentType = exchange.contentType();
            if (contentType.contains("text/event-stream")) {
                return readSse(exchange, id);
            }
            if (contentType.contains("application/json")) {
                byte[] bytes = exchange.readBoundedBody();
                JsonNode response = McpClientJson.read(bytes);
                return validateResponse(response, id);
            }
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        } catch (IOException failure) {
            if (isTooLarge(failure)) {
                throw new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
            }
            if (owner != null && owner.cancelled()) {
                throw new McpTransportException(McpTransportException.Category.CANCELLED);
            }
            if (exchange != null && exchange.activeCall().timedOut()) {
                throw new McpTransportException(McpTransportException.Category.TIMEOUT);
            }
            for (Throwable current = failure; current != null; current = current.getCause()) {
                if (current instanceof java.net.SocketTimeoutException) {
                    throw new McpTransportException(McpTransportException.Category.TIMEOUT);
                }
            }
            throw new McpTransportException(McpTransportException.Category.UNAVAILABLE);
        } finally {
            if (exchange != null) {
                exchange.close();
            }
        }
    }

    private boolean isTooLarge(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof ResponseTooLargeException) {
                return true;
            }
        }
        return false;
    }

    private JsonNode readSse(Exchange exchange, long expectedId) throws IOException {
        int events = 0;
        int lines = 0;
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(exchange.openBoundedStream(), StandardCharsets.UTF_8))) {
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (++lines > properties.maxSseLines()) {
                    throw new McpTransportException(McpTransportException.Category.PROTOCOL);
                }
                if (line.length() > properties.maxSseLineBytes()) {
                    throw new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
                }
                if (line.isEmpty()) {
                    if (!data.isEmpty()) {
                        if (++events > properties.maxSseEvents()) {
                            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
                        }
                        JsonNode response = McpClientJson.read(data.toString());
                        data.setLength(0);
                        if (isMatchingResponse(response, expectedId)) {
                            return validateResponse(response, expectedId);
                        }
                    }
                    continue;
                }
                if (line.startsWith(":")) {
                    continue;
                }
                if (line.startsWith("data:")) {
                    String value = line.substring(5);
                    if (value.startsWith(" ")) {
                        value = value.substring(1);
                    }
                    if (!data.isEmpty()) {
                        data.append('\n');
                    }
                    data.append(value);
                }
                // event:, id:, retry: and unknown fields do not carry the JSON payload we need.
            }
            if (!data.isEmpty() && ++events <= properties.maxSseEvents()) {
                JsonNode response = McpClientJson.read(data.toString());
                if (isMatchingResponse(response, expectedId)) {
                    return validateResponse(response, expectedId);
                }
            }
        } catch (ResponseTooLargeException failure) {
            throw new McpTransportException(McpTransportException.Category.RESPONSE_TOO_LARGE);
        }
        throw new McpTransportException(McpTransportException.Category.PROTOCOL);
    }

    private boolean isMatchingResponse(JsonNode response, long expectedId) {
        return response != null
                && response.isObject()
                && response.has("id")
                && response.get("id").isNumber()
                && response.get("id").asLong() == expectedId;
    }

    private JsonNode validateResponse(JsonNode response, long expectedId) {
        if (response == null
                || !response.isObject()
                || !"2.0".equals(response.path("jsonrpc").asText(null))
                || !response.has("id")
                || !response.get("id").isNumber()
                || response.get("id").asLong() != expectedId
                || response.has("result") == response.has("error")) {
            throw new McpTransportException(McpTransportException.Category.PROTOCOL);
        }
        if (response.has("error")) {
            JsonNode error = response.get("error");
            if (error == null || !error.isObject() || !error.path("code").isNumber()) {
                throw new McpTransportException(McpTransportException.Category.PROTOCOL);
            }
            throw McpTransportException.rpc(error.path("code").asInt());
        }
        return response.get("result");
    }

    private void sendCancelledNotification(RemoteMcpCall call) {
        if (!started.get() || closed.get()) {
            return;
        }
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("requestId", call.id());
        params.put("reason", "client cancelled");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("method", "notifications/cancelled");
        body.put("params", params);
        transport.scheduleCancellation(
                () -> {
                    try {
                        // Best effort and bounded independently of the interrupted worker thread.
                        transport
                                .open(
                                        transport.nextRequestId(),
                                        null,
                                        endpoint,
                                        body,
                                        sessionId,
                                        protocolVersion,
                                        properties.cancellationTimeout(),
                                        true)
                                .close();
                    } catch (McpTransportException ignored) {
                        // Cancellation notification never changes the caller's CANCELLED outcome.

                        System.getLogger(RemoteMcpClient.class.getName())
                                .log(System.Logger.Level.WARNING, "best-effort operation failed", ignored);
                    }
                },
                Duration.ZERO);
    }

    private void ensureOpen() {
        if (closed.get()) {
            throw new McpTransportException(McpTransportException.Category.CANCELLED);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        RemoteMcpCall active = currentCall.getAndSet(null);
        if (active != null) {
            active.cancel();
        }
        if (ownsTransport) {
            try {
                transport.close();
            } catch (IOException ignored) {
                // close is idempotent and has no safe remote detail to report.

                System.getLogger(RemoteMcpClient.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", ignored);
            }
        }
    }

    public record InitializeInfo(String protocolVersion, String sessionId) {}
}
