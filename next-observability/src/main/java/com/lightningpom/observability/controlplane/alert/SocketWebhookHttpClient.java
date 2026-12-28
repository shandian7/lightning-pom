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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A deliberately small HTTP/1.1 client: one POST, no redirects, no proxy, and a connection made to the exact
 * address the policy validated. TLS uses the original host for SNI and endpoint identification, so a name that
 * changed its DNS answer between the check and the connect cannot redirect the connection.
 */
public final class SocketWebhookHttpClient implements WebhookHttpClient {

    private static final int MAX_BODY = 4096;

    @Override
    public Response post(URI uri, InetAddress address, Map<String, String> headers, byte[] body, int timeoutMillis) {
        boolean tls = "https".equalsIgnoreCase(uri.getScheme());
        int port = uri.getPort() == -1 ? (tls ? 443 : 80) : uri.getPort();
        String host = uri.getHost();
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(address, port), timeoutMillis);
            plain.setSoTimeout(timeoutMillis);
            if (tls) {
                try (Socket secure = tls(plain, host, port)) {
                    return exchange(secure, uri, host, headers, body);
                }
            }
            return exchange(plain, uri, host, headers, body);
        } catch (IOException e) {
            throw new IllegalStateException("the webhook request failed: " + e.getMessage(), e);
        }
    }

    private static Socket tls(Socket plain, String host, int port) throws IOException {
        Socket created = ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(plain, host, port, true);
        if (!(created instanceof SSLSocket ssl)) {
            created.close();
            throw new IOException("the default SSLSocketFactory returned a plain socket");
        }
        try {
            SSLParameters parameters = ssl.getSSLParameters();
            parameters.setServerNames(List.of(new SNIHostName(host)));
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            ssl.setSSLParameters(parameters);
            ssl.startHandshake();
            return ssl;
        } catch (IOException | RuntimeException e) {
            ssl.close();
            throw e;
        }
    }

    private static Response exchange(Socket socket, URI uri, String host, Map<String, String> headers, byte[] body)
            throws IOException {
        try (OutputStream out = socket.getOutputStream();
                InputStream in = socket.getInputStream()) {
            StringBuilder request = new StringBuilder();
            request.append("POST ").append(pathAndQuery(uri)).append(" HTTP/1.1\r\n");
            request.append("Host: ").append(host);
            if (uri.getPort() != -1 && uri.getPort() != ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80)) {
                request.append(':').append(uri.getPort());
            }
            request.append("\r\n");
            request.append("User-Agent: LightningPom-Next-Alert/1\r\n");
            request.append("Connection: close\r\n");
            request.append("Content-Type: application/json; charset=utf-8\r\n");
            request.append("Content-Length: ").append(body.length).append("\r\n");
            for (Map.Entry<String, String> header : headers.entrySet()) {
                request.append(header.getKey())
                        .append(": ")
                        .append(header.getValue())
                        .append("\r\n");
            }
            request.append("\r\n");
            out.write(request.toString().getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();

            int status = readStatus(in);
            long length = readHeaders(in);
            String responseBody = readBody(in, length);
            return new Response(status, responseBody);
        }
    }

    private static String pathAndQuery(URI uri) {
        String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        return uri.getRawQuery() == null ? path : path + "?" + uri.getRawQuery();
    }

    private static int readStatus(InputStream in) throws IOException {
        String line = readLine(in);
        String[] parts = line.split(" ", 3);
        if (parts.length < 2 || !parts[0].startsWith("HTTP/")) {
            throw new IOException("not an HTTP response");
        }
        try {
            return Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            throw new IOException("the status line has no status", e);
        }
    }

    private static long readHeaders(InputStream in) throws IOException {
        long length = -1;
        for (; ; ) {
            String line = readLine(in);
            if (line.isEmpty()) {
                return length;
            }
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (name.equals("content-length")) {
                try {
                    length = Long.parseLong(value);
                } catch (NumberFormatException _) {
                    length = -1;
                }
            }
        }
    }

    private static String readBody(InputStream in, long length) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        if (length >= 0) {
            byte[] chunk = new byte[512];
            long remaining = Math.min(length, MAX_BODY);
            while (remaining > 0) {
                int read = in.read(chunk, 0, (int) Math.min(chunk.length, remaining));
                if (read < 0) {
                    break;
                }
                buffer.write(chunk, 0, read);
                remaining -= read;
            }
        } else {
            byte[] chunk = new byte[512];
            int read;
            while (buffer.size() < MAX_BODY && (read = in.read(chunk)) >= 0) {
                buffer.write(chunk, 0, Math.min(read, MAX_BODY - buffer.size()));
            }
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') {
                break;
            }
            if (c != '\r') {
                line.append((char) c);
            }
            if (line.length() > 8192) {
                throw new IOException("the response line is too long");
            }
        }
        if (c < 0 && line.length() == 0) {
            throw new IOException("the connection closed before a response");
        }
        return line.toString();
    }
}
