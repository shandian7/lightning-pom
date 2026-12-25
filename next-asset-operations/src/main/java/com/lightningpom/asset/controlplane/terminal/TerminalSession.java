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
package com.lightningpom.asset.controlplane.terminal;

import com.lightningpom.asset.controlplane.asset.MinaSshConnection;
import com.lightningpom.asset.core.asset.AssetUnreachableException;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetCredentials;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.EnumSet;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.channel.ClientChannelEvent;

/**
 * A PTY shell on an authenticated connection. The transport is MINA SSHD; this class only owns the shell
 * channel and the four things a terminal needs from it: input, output, resize and close.
 */
public final class TerminalSession implements AutoCloseable {

    private static final Duration OPEN_TIMEOUT = Duration.ofSeconds(10);

    private final MinaSshConnection connection;
    private final ChannelShell channel;

    private TerminalSession(MinaSshConnection connection, ChannelShell channel) {
        this.connection = connection;
        this.channel = channel;
    }

    public static TerminalSession open(Asset asset, AssetCredentials credentials, int columns, int rows) {
        MinaSshConnection connection = MinaSshConnection.open(asset, credentials);
        ChannelShell channel = null;
        try {
            channel = connection.session().createShellChannel();
            channel.setPtyType("xterm-256color");
            channel.setPtyColumns(columns);
            channel.setPtyLines(rows);
            channel.open().verify(OPEN_TIMEOUT);
            return new TerminalSession(connection, channel);
        } catch (IOException e) {
            if (channel != null) {
                channel.close(true);
            }
            connection.close();
            throw new AssetUnreachableException("cannot open a shell on " + asset.host() + ":" + asset.port(), e);
        }
    }

    public OutputStream input() throws IOException {
        return channel.getInvertedIn();
    }

    public InputStream output() {
        return channel.getInvertedOut();
    }

    public InputStream errors() {
        return channel.getInvertedErr();
    }

    public void resize(int columns, int rows) throws IOException {
        channel.sendWindowChange(columns, rows);
    }

    /** Waits up to the timeout for the remote shell to close. */
    public boolean waitForClose(Duration timeout) {
        return channel.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), timeout).contains(ClientChannelEvent.CLOSED);
    }

    public Integer exitCode() {
        return channel.getExitStatus();
    }

    @Override
    public void close() {
        channel.close(true);
        connection.close();
    }
}
