package com.lightningpom.observability.controlplane.alert;

import java.net.InetAddress;
import java.net.URI;
import java.util.Map;

/** One HTTP/1.1 POST to a validated address. The address is already chosen; this layer must not resolve again. */
public interface WebhookHttpClient {

    Response post(URI uri, InetAddress address, Map<String, String> headers, byte[] body, int timeoutMillis);

    /** The status and a bounded slice of the body; the caller never needs the whole reply. */
    record Response(int status, String body) {}
}
