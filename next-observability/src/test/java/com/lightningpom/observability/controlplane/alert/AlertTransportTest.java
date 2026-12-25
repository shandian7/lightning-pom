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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelSender;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

/**
 * The alert transports against real sockets on loopback.
 *
 * <p>{@code AlertChannelAdaptersTest} already proves the wire shapes with a capturing fake. What it cannot
 * prove is the part that talks to a peer: the raw HTTP/1.1 client's request line and framing, and the bare
 * SMTP conversation including AUTH LOGIN and the base64 DATA block. Both are small, dependency-free
 * clients, so a local {@link HttpServer} and a scripted {@link ServerSocket} exercise them for real.
 *
 * <p>The SMTP sender asks the outbound policy before it opens a socket, and the deployment's policy refuses
 * loopback - that refusal is the point of it, and {@code AlertOutboundPolicyTest} is where it is proved. This
 * test talks to a mail server on loopback on purpose, so it grants that destination itself; the production
 * path is not the one that grants it.
 */
class AlertTransportTest {

    private static final Instant AT = Instant.parse("2026-11-16T12:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void theSocketClientPostsTheExactRequestAndReadsTheReply() throws Exception {
        Captured captured = new Captured();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            captured.method = exchange.getRequestMethod();
            captured.path = exchange.getRequestURI().getRawPath();
            captured.query = exchange.getRequestURI().getRawQuery();
            captured.headers.putAll(exchange.getRequestHeaders());
            captured.body = exchange.getRequestBody().readAllBytes();
            byte[] reply = "accepted".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, reply.length);
            exchange.getResponseBody().write(reply);
            exchange.close();
        });
        server.start();
        try {
            SocketWebhookHttpClient client = new SocketWebhookHttpClient();
            WebhookHttpClient.Response response = client.post(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/alert?token=abc"),
                    InetAddress.getByName("127.0.0.1"),
                    Map.of("X-LightningPom-Signature", "sha256=deadbeef"),
                    "{\"event\":\"test\"}".getBytes(StandardCharsets.UTF_8),
                    5_000);

            assertEquals("POST", captured.method);
            assertEquals("/alert", captured.path);
            assertEquals("token=abc", captured.query);
            assertEquals("sha256=deadbeef", header(captured, "X-LightningPom-Signature"));
            assertEquals("LightningPom-Next-Alert/1", header(captured, "User-Agent"));
            assertEquals("{\"event\":\"test\"}", new String(captured.body, StandardCharsets.UTF_8));
            assertEquals(200, response.status());
            assertEquals("accepted", response.body());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void aRefusedOrNonHttpWebhookIsReportedAsAFailureNotThrown() {
        SocketWebhookHttpClient client = new SocketWebhookHttpClient();
        assertThrows(
                IllegalStateException.class,
                () -> client.post(
                        URI.create("http://127.0.0.1:1/alert"),
                        InetAddress.getLoopbackAddress(),
                        Map.of(),
                        new byte[0],
                        2_000));

        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread peer = Thread.ofPlatform().name("non-http-peer").daemon().start(() -> {
                try (Socket socket = server.accept()) {
                    socket.getOutputStream().write("not-http\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                } catch (IOException _) {
                    // The client hangs up first.
                }
            });
            assertThrows(
                    IllegalStateException.class,
                    () -> client.post(
                            URI.create("http://127.0.0.1:" + server.getLocalPort() + "/alert"),
                            InetAddress.getByName("127.0.0.1"),
                            Map.of(),
                            "{}".getBytes(StandardCharsets.UTF_8),
                            2_000));
            peer.join(5_000);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void theEmailSenderCompletesAPlainAuthenticatedConversation() throws Exception {
        FakeSmtp smtp = FakeSmtp.start(false);
        try {
            EmailAlertSender sender = new EmailAlertSender(loopbackDestination(), HostResolver.system());
            AlertChannel channel = channel();
            AlertChannelConfig.Email config = email(smtp.port());

            AlertChannelSender.Delivery delivery = sender.send(channel, config, "磁盘水位过高", "这是一条告警。", AT);

            assertTrue(delivery.sent(), delivery.detail());
            assertEquals("smtp accepted", delivery.detail());
            assertFalse(delivery.retryable());
            assertEquals(
                    List.of(
                            "EHLO lightningpom",
                            "AUTH LOGIN",
                            "MAIL FROM:<alerts@example.com>",
                            "RCPT TO:<oncall@example.com>",
                            "DATA",
                            "QUIT"),
                    smtp.scripted());
            String message = smtp.data();
            assertTrue(message.contains("To: oncall@example.com"), message);
            assertTrue(message.contains("Subject: =?UTF-8?B?"), message);
            int bodyStart = message.indexOf("\n\n");
            assertTrue(bodyStart > 0, "the message has a header/body separator: " + message);
            String encoded =
                    message.substring(bodyStart + 2).replace("\r\n", "").replace("\n", "");
            assertEquals("这是一条告警。", new String(Base64.getMimeDecoder().decode(encoded), StandardCharsets.UTF_8));
        } finally {
            smtp.close();
        }
    }

    @Test
    void aRejectedCredentialFailsTheDeliveryAsRetryable() throws Exception {
        FakeSmtp smtp = FakeSmtp.start(true);
        try {
            EmailAlertSender sender = new EmailAlertSender(loopbackDestination(), HostResolver.system());
            AlertChannelSender.Delivery delivery = sender.send(channel(), email(smtp.port()), "subject", "body", AT);

            assertFalse(delivery.sent());
            assertTrue(delivery.retryable(), "a credential refusal should be retried later");
        } finally {
            smtp.close();
        }
    }

    private static AlertChannel channel() {
        return new AlertChannel(
                UUID.randomUUID(),
                TENANT,
                "ops",
                com.lightningpom.core.alert.AlertChannelKind.WEBHOOK,
                AlertChannelProvider.GENERIC,
                "example.com",
                new com.lightningpom.core.asset.SealedSecret("sealed", 1),
                true,
                "operator",
                AT,
                "operator",
                AT);
    }

    /**
     * A destination policy that grants whatever the name resolves to, which for this test is the loopback
     * address the scripted server listens on.
     */
    private static OutboundDestinationPolicy loopbackDestination() {
        return (host, resolver) -> {
            try {
                InetAddress[] addresses = resolver.resolve(host);
                if (addresses.length == 0) {
                    throw new IllegalArgumentException("the test host resolves to no address");
                }
                return addresses[0];
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("the test host does not resolve", e);
            }
        };
    }

    private static AlertChannelConfig.Email email(int port) {
        return new AlertChannelConfig.Email(
                "127.0.0.1",
                port,
                "user",
                "password",
                "alerts@example.com",
                "LightningPom",
                "oncall@example.com",
                AlertChannelConfig.Security.NONE,
                5_000);
    }

    /** Header lookup that does not care which case the peer or the server chose. */
    private static String header(Captured captured, String name) {
        for (Map.Entry<String, List<String>> entry : captured.headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue().isEmpty() ? null : entry.getValue().get(0);
            }
        }
        return null;
    }

    private static final class Captured {
        private String method;
        private String path;
        private String query;
        private final Map<String, List<String>> headers = new LinkedHashMap<>();
        private byte[] body;
    }

    /** A one-conversation SMTP peer: enough of ESMTP to drive the client's AUTH LOGIN + DATA flow. */
    private static final class FakeSmtp implements AutoCloseable {

        private final ServerSocket server;
        private final boolean rejectAuth;
        private final List<String> scripted = new CopyOnWriteArrayList<>();
        private volatile String data = "";

        private FakeSmtp(ServerSocket server, boolean rejectAuth) {
            this.server = server;
            this.rejectAuth = rejectAuth;
        }

        static FakeSmtp start(boolean rejectAuth) throws IOException {
            FakeSmtp smtp = new FakeSmtp(new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")), rejectAuth);
            Thread peer = Thread.ofPlatform().name("fake-smtp").daemon().start(smtp::conversation);
            return smtp;
        }

        int port() {
            return server.getLocalPort();
        }

        List<String> scripted() {
            return scripted;
        }

        String data() {
            return data;
        }

        private void conversation() {
            try (Socket socket = server.accept()) {
                BufferedReader in =
                        new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
                OutputStream out = socket.getOutputStream();
                out.write("220 fake ESMTP\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                int credentials = 0;
                while (true) {
                    String line = in.readLine();
                    if (line == null) {
                        return;
                    }
                    String upper = line.toUpperCase(Locale.ROOT);
                    if (upper.startsWith("EHLO")) {
                        scripted.add("EHLO lightningpom");
                        out.write("250-fake\r\n250 AUTH LOGIN\r\n".getBytes(StandardCharsets.US_ASCII));
                    } else if (upper.equals("AUTH LOGIN")) {
                        scripted.add("AUTH LOGIN");
                        out.write("334 VXNlcm5hbWU6\r\n".getBytes(StandardCharsets.US_ASCII));
                    } else if (credentials == 0) {
                        credentials++;
                        out.write("334 UGFzc3dvcmQ6\r\n".getBytes(StandardCharsets.US_ASCII));
                    } else if (credentials == 1) {
                        credentials++;
                        out.write((rejectAuth ? "535 credentials rejected\r\n" : "235 authenticated\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                    } else if (upper.startsWith("MAIL FROM")) {
                        scripted.add(line);
                        out.write("250 ok\r\n".getBytes(StandardCharsets.US_ASCII));
                    } else if (upper.startsWith("RCPT TO")) {
                        scripted.add(line);
                        out.write("250 ok\r\n".getBytes(StandardCharsets.US_ASCII));
                    } else if (upper.equals("DATA")) {
                        scripted.add("DATA");
                        out.write("354 end with .\r\n".getBytes(StandardCharsets.US_ASCII));
                        String messageLine;
                        while ((messageLine = in.readLine()) != null && !messageLine.equals(".")) {
                            data += messageLine + "\n";
                        }
                        out.write("250 accepted\r\n".getBytes(StandardCharsets.US_ASCII));
                    } else if (upper.equals("QUIT")) {
                        scripted.add("QUIT");
                        out.write("221 bye\r\n".getBytes(StandardCharsets.US_ASCII));
                        return;
                    } else {
                        out.write("500 unrecognized\r\n".getBytes(StandardCharsets.US_ASCII));
                    }
                    out.flush();
                }
            } catch (IOException _) {
                // The client closed after QUIT or failed mid-conversation; the assertions read what was seen.
            }
        }

        @Override
        public void close() {
            try {
                server.close();
            } catch (IOException _) {
                // Test cleanup only.
            }
        }
    }
}
