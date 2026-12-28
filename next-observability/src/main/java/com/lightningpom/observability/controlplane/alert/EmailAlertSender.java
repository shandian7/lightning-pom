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

import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelConfig;
import com.lightningpom.core.alert.AlertChannelSender;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A small SMTP client: one recipient, plain text, optional STARTTLS/TLS and AUTH LOGIN. It exists instead of a
 * mail starter because the platform needs exactly this much SMTP and nothing about it is tenant-tunable beyond
 * the channel row.
 *
 * <p>The destination is decided by the deployment's outbound policy before a socket exists, and the socket is
 * opened to the address that policy approved rather than to the name it was given. A tenant-supplied host is
 * otherwise a way to point the control plane at a machine inside the deployment - the same shape the webhook
 * sender already refuses, and the reason this sender used to be the odd one out.
 */
public final class EmailAlertSender {

    private static final System.Logger LOG = System.getLogger(EmailAlertSender.class.getName());

    private final OutboundDestinationPolicy policy;
    private final HostResolver resolver;

    public EmailAlertSender(OutboundDestinationPolicy policy, HostResolver resolver) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.resolver = Objects.requireNonNull(resolver, "resolver");
    }

    public AlertChannelSender.Delivery send(
            AlertChannel channel, AlertChannelConfig.Email config, String subject, String body, Instant now) {
        InetAddress address;
        try {
            address = policy.requireAllowedHost(config.host(), resolver);
        } catch (IllegalArgumentException refused) {
            // A refusal is not a transient failure: the same host is refused next time too, so the delivery is
            // not retryable and the reason is named rather than folded into "the conversation failed".
            return new AlertChannelSender.Delivery(
                    false,
                    "the smtp destination was refused by the outbound policy: "
                            + AlertChannelSender.boundedCause(refused),
                    false);
        }
        if (config.security() == AlertChannelConfig.Security.NONE) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the smtp channel for tenant " + channel.tenant() + " names no transport security, so its"
                            + " credentials travel in clear text");
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(address, config.port()), config.timeoutMillis());
            socket.setSoTimeout(config.timeoutMillis());
            try (BufferedReader in = new BufferedReader(
                            new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    OutputStream out = socket.getOutputStream()) {
                require(in, 220);
                if (config.security() == AlertChannelConfig.Security.TLS) {
                    try (Socket secure = tls(socket, config)) {
                        return converse(secure, config, subject, body, now);
                    }
                }
                hello(in, out);
                if (config.security() == AlertChannelConfig.Security.STARTTLS) {
                    command(in, out, "STARTTLS", 220);
                    try (Socket secure = tls(socket, config)) {
                        return converse(secure, config, subject, body, now);
                    }
                }
                return finish(in, out, config, subject, body, now);
            }
        } catch (IOException e) {
            return new AlertChannelSender.Delivery(
                    false, "the smtp conversation failed: " + AlertChannelSender.boundedCause(e), true);
        } catch (RuntimeException e) {
            return new AlertChannelSender.Delivery(
                    false, "the smtp conversation failed: " + AlertChannelSender.boundedCause(e), true);
        }
    }

    private static AlertChannelSender.Delivery converse(
            Socket socket, AlertChannelConfig.Email config, String subject, String body, Instant now)
            throws IOException {
        try (BufferedReader in =
                        new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                OutputStream out = socket.getOutputStream()) {
            hello(in, out);
            return finish(in, out, config, subject, body, now);
        }
    }

    private static AlertChannelSender.Delivery finish(
            BufferedReader in,
            OutputStream out,
            AlertChannelConfig.Email config,
            String subject,
            String body,
            Instant now)
            throws IOException {
        if (config.username() != null && !config.username().isEmpty()) {
            command(in, out, "AUTH LOGIN", 334);
            command(
                    in,
                    out,
                    Base64.getEncoder().encodeToString(config.username().getBytes(StandardCharsets.UTF_8)),
                    334);
            command(
                    in,
                    out,
                    Base64.getEncoder()
                            .encodeToString((config.password() == null ? "" : config.password())
                                    .getBytes(StandardCharsets.UTF_8)),
                    235);
        }
        command(in, out, "MAIL FROM:<" + config.fromAddress() + ">", 250);
        command(in, out, "RCPT TO:<" + config.toAddress() + ">", 250, 251);
        command(in, out, "DATA", 354);
        writeMessage(out, config, subject, body, now);
        require(in, 250);
        command(in, out, "QUIT", 221);
        return new AlertChannelSender.Delivery(true, "smtp accepted", false);
    }

    private static Socket tls(Socket plain, AlertChannelConfig.Email config) throws IOException {
        Socket created = ((SSLSocketFactory) SSLSocketFactory.getDefault())
                .createSocket(plain, config.host(), config.port(), true);
        if (!(created instanceof SSLSocket ssl)) {
            created.close();
            plain.close();
            throw new IOException("the default SSLSocketFactory returned a plain socket");
        }
        SSLParameters parameters = ssl.getSSLParameters();
        parameters.setServerNames(List.of(new SNIHostName(config.host())));
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        ssl.setSSLParameters(parameters);
        ssl.startHandshake();
        return ssl;
    }

    private static void hello(BufferedReader in, OutputStream out) throws IOException {
        command(in, out, "EHLO lightningpom", 250);
    }

    private static void writeMessage(
            OutputStream out, AlertChannelConfig.Email config, String subject, String body, Instant now)
            throws IOException {
        String from = config.fromName() == null || config.fromName().isBlank()
                ? config.fromAddress()
                : encodeHeader(config.fromName()) + " <" + config.fromAddress() + ">";
        StringBuilder message = new StringBuilder();
        message.append("From: ").append(from).append("\r\n");
        message.append("To: ").append(config.toAddress()).append("\r\n");
        message.append("Subject: ").append(encodeHeader(subject)).append("\r\n");
        message.append("Date: ")
                .append(DateTimeFormatter.RFC_1123_DATE_TIME.format(now.atZone(ZoneOffset.UTC)))
                .append("\r\n");
        message.append("MIME-Version: 1.0\r\n");
        message.append("Content-Type: text/plain; charset=UTF-8\r\n");
        message.append("Content-Transfer-Encoding: base64\r\n\r\n");
        String encoded = Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(body.getBytes(StandardCharsets.UTF_8));
        message.append(encoded).append("\r\n");
        commandRaw(out, message.toString() + ".");
    }

    private static String encodeHeader(String value) {
        return "=?UTF-8?B?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    private static void command(BufferedReader in, OutputStream out, String command, int... expected)
            throws IOException {
        commandRaw(out, command);
        int code = read(in);
        for (int allowed : expected) {
            if (code == allowed) {
                return;
            }
        }
        throw new IOException("unexpected smtp status " + code);
    }

    private static void commandRaw(OutputStream out, String line) throws IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static void require(BufferedReader in, int expected) throws IOException {
        int code = read(in);
        if (code != expected) {
            throw new IOException("unexpected smtp status " + code);
        }
    }

    private static int read(BufferedReader in) throws IOException {
        String line = in.readLine();
        if (line == null || line.length() < 3) {
            throw new IOException("smtp closed the conversation");
        }
        int code = Integer.parseInt(line.substring(0, 3));
        while (line.length() > 3 && line.charAt(3) == '-') {
            line = in.readLine();
            if (line == null) {
                throw new IOException("smtp closed the conversation");
            }
        }
        return code;
    }
}
