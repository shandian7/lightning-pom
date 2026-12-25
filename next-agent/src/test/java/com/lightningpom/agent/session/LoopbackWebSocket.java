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
package com.lightningpom.agent.session;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/**
 * A minimal WebSocket server that runs in the test's own process, speaking just enough of RFC 6455
 * for one agent client: the opening handshake, unmasked server-to-client text frames (fragmented or
 * not), and masked client frames read back in. The contract tests prove the session against the real
 * control plane; this harness exists so the session client's own frame plumbing can be driven frame
 * by frame, including deliveries the real peer would never order that way — a fragment split across
 * two socket writes, or a tail from a socket that has already been replaced.
 */
final class LoopbackWebSocket implements AutoCloseable {

    private final ServerSocket server;

    LoopbackWebSocket() throws IOException {
        this.server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
    }

    URI endpoint() {
        return URI.create("ws://127.0.0.1:" + server.getLocalPort() + "/api/v1/agent/session");
    }

    /**
     * Blocks until a client dials in and completes the opening handshake. The caller submits this on
     * its own thread, because the JDK client's {@code buildAsync} cannot finish the handshake until a
     * server answers, and {@code accept} cannot return until that client dials.
     */
    Connection accept() throws IOException {
        return new Connection(server.accept());
    }

    @Override
    public void close() throws IOException {
        server.close();
    }

    static final class Connection implements AutoCloseable {

        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;
        /** True while a server message is mid-flight: continuation frames carry opcode 0, not 1. */
        private boolean fragmentOpen;

        Connection(Socket raw) throws IOException {
            this.socket = raw;
            this.in = raw.getInputStream();
            this.out = raw.getOutputStream();
            handshake();
        }

        private void handshake() throws IOException {
            String key = secWebSocketKey(readUntilBlankLine());
            // RFC 6455 pins this digest to SHA-1; it is the handshake's own wire rule, not a cipher choice.
            byte[] accept;
            try {
                accept = MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.ISO_8859_1));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("every JDK ships SHA-1", e);
            }
            String response = "HTTP/1.1 101 Switching Protocols\r\n"
                    + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + Base64.getEncoder().encodeToString(accept) + "\r\n\r\n";
            out.write(response.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }

        private String readUntilBlankLine() throws IOException {
            socket.setSoTimeout(10_000);
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
                int b = in.read();
                if (b < 0) {
                    throw new IOException("peer closed during the opening handshake");
                }
                head.write(b);
            }
            return head.toString(StandardCharsets.ISO_8859_1);
        }

        private static String secWebSocketKey(String request) {
            for (String line : request.split("\r\n")) {
                int colon = line.indexOf(':');
                if (colon > 0
                        && "sec-websocket-key"
                                .equals(line.substring(0, colon).strip().toLowerCase())) {
                    return line.substring(colon + 1).strip();
                }
            }
            throw new IllegalStateException("the client offered no Sec-WebSocket-Key: " + request);
        }

        /** Sends one text message, in one frame when {@code last}, or as a fragment when not. */
        void sendText(String payload, boolean last) throws IOException {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write((last ? 0x80 : 0x00) | (fragmentOpen ? 0x0 : 0x1));
            fragmentOpen = !last;
            if (bytes.length <= 125) {
                frame.write(bytes.length);
            } else {
                frame.write(126);
                frame.write((bytes.length >> 8) & 0xFF);
                frame.write(bytes.length & 0xFF);
            }
            frame.writeBytes(bytes);
            out.write(frame.toByteArray());
            out.flush();
        }

        /**
         * Reads back one complete client message (the JDK client sends it masked, possibly
         * fragmented), returning its payload. Returns {@code null} on a clean close instead of
         * pretending an empty message arrived. Throws {@link SocketTimeoutException} when the
         * deadline passes first, so a test that waits for a frame that never comes fails fast.
         */
        String receiveText(int timeoutMillis) throws IOException {
            socket.setSoTimeout(timeoutMillis);
            StringBuilder assembled = new StringBuilder();
            while (true) {
                int first = in.read();
                if (first < 0) {
                    return assembled.isEmpty() ? null : assembled.toString();
                }
                int second = in.read();
                if (second < 0) {
                    return assembled.isEmpty() ? null : assembled.toString();
                }
                int opcode = first & 0x0F;
                long length = second & 0x7F;
                if (length == 126) {
                    length = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
                } else if (length == 127) {
                    length = 0;
                    for (int i = 0; i < 8; i++) {
                        length = (length << 8) | (in.read() & 0xFF);
                    }
                }
                byte[] mask = new byte[4];
                if ((second & 0x80) != 0) {
                    readFully(mask);
                }
                byte[] payload = new byte[Math.toIntExact(length)];
                readFully(payload);
                if ((second & 0x80) != 0) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i % 4];
                    }
                }
                if (opcode == 1 || opcode == 0) {
                    assembled.append(new String(payload, StandardCharsets.UTF_8));
                }
                if ((first & 0x80) != 0) {
                    return assembled.toString();
                }
            }
        }

        private void readFully(byte[] target) throws IOException {
            int filled = 0;
            while (filled < target.length) {
                int read = in.read(target, filled, target.length - filled);
                if (read < 0) {
                    throw new IOException("peer closed mid-frame");
                }
                filled += read;
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
