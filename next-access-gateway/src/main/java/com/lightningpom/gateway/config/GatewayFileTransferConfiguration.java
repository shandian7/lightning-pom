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
package com.lightningpom.gateway.config;

import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.CancelWatch;
import com.lightningpom.gateway.controlplane.session.TransferSpool;
import com.lightningpom.gateway.controlplane.session.WebSocketFileBrowseGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFileDeleteGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFilePullGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFilePushGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketFileTransfers;
import com.lightningpom.gateway.controlplane.session.WebSocketFileWriteGateway;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.observation.MeteredFilePullGateway;
import com.lightningpom.platform.controlplane.observation.MeteredFilePushGateway;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.session.transfer.PartialTransfer;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class GatewayFileTransferConfiguration {

    @Bean
    CancelWatch cancelWatch(TransferLedger ledger) {
        // Both deliveries wire this, and only cluster needs it: a standalone box drives every transfer it
        // has recorded an instruction for, so the read always finds nothing and costs one tick. Sharing the
        // driver code is worth the idle read — the alternative is two gateway implementations that differ
        // exactly where a cancel is concerned.
        return new CancelWatch(ledger);
    }

    /**
     * The push sender's block size is bounded by the protocol: anything larger could not fit one frame, so
     * a mistyped property is a startup failure rather than a transfer that dies on its third block.
     */
    @Bean
    FilePushGateway filePushGateway(
            AgentSessionHandler handler,
            CancelWatch cancels,
            ProgressWatch progress,
            @Value("${lightningpom.transfer.chunk-bytes:131072}") int chunkBytes,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours,
            ControlPlaneMetrics metrics) {
        if (chunkBytes < PartialTransfer.MIN_CHUNK_BYTES || chunkBytes > FileOpen.MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("lightningpom.transfer.chunk-bytes must be between "
                    + PartialTransfer.MIN_CHUNK_BYTES + " and "
                    + FileOpen.MAX_CHUNK_BYTES + ", got " + chunkBytes);
        }
        if (expiryHours <= 0) {
            throw new IllegalArgumentException("lightningpom.transfer.expiry-hours must be positive");
        }
        return new MeteredFilePushGateway(
                new WebSocketFilePushGateway(handler, cancels, progress, chunkBytes, Duration.ofHours(expiryHours)),
                metrics);
    }

    /**
     * A pull is received on the control plane, so it needs somewhere to hold the blocks until the whole
     * file verifies. That directory is machine state, not user data, and it defaults out of the way of the
     * SQLite file and the deployment directory.
     */
    @Bean
    TransferSpool transferSpool(@Value("${lightningpom.transfer.spool-directory:}") String spool) {
        return new TransferSpool(spoolDirectory(spool));
    }

    private static java.nio.file.Path spoolDirectory(String configured) {
        return configured == null || configured.isBlank()
                ? java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-file-spool")
                : java.nio.file.Path.of(configured);
    }

    @Bean
    FilePullGateway filePullGateway(
            AgentSessionHandler handler,
            TransferSpool spool,
            CancelWatch cancels,
            ProgressWatch progress,
            @Value("${lightningpom.transfer.chunk-bytes:131072}") int chunkBytes,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours,
            @Value("${lightningpom.transfer.reply-timeout-millis:30000}") long replyTimeoutMillis,
            @Value("${lightningpom.transfer.max-file-bytes:268435456}") long maxFileBytes,
            ControlPlaneMetrics metrics) {
        // The spool object rather than its path: the gateway now also has to be able to take back what an
        // interrupted download left in it, and that rule belongs to the spool, not to the session driver.
        // The byte ceiling is passed as well as owned by the spool: a pull's size is not known until the agent
        // answers with its own declaration, so only this driver can refuse it before a partial exists.
        return new MeteredFilePullGateway(
                new WebSocketFilePullGateway(
                        handler,
                        spool,
                        cancels,
                        progress,
                        chunkBytes,
                        Duration.ofHours(expiryHours),
                        Duration.ofMillis(replyTimeoutMillis),
                        maxFileBytes),
                metrics);
    }

    /**
     * The third door of the file channel: taking a file back off a machine.
     *
     * <p>A release can put a file on a machine and a rollback has to be able to take it away again, so the
     * deletion travels over the same session the transfer did. It carries no meters of its own: one unlink
     * is not a byte flow, and the audit the rollback writes is the record that matters.
     */
    @Bean
    FileDeleteGateway fileDeleteGateway(AgentSessionHandler handler) {
        return new WebSocketFileDeleteGateway(handler);
    }

    /** Read-only browsing of an agent's roots; it has its own deadline because no bytes stream. */
    @Bean
    FileBrowseGateway fileBrowseGateway(AgentSessionHandler handler) {
        return new WebSocketFileBrowseGateway(handler);
    }

    @Bean
    FileWriteGateway fileWriteGateway(AgentSessionHandler handler) {
        return new WebSocketFileWriteGateway(handler);
    }

    /**
     * The cancel travels on the same session the transfer is using, which is why it can only reach a transfer
     * this instance is driving: there is no second channel, and no pretending one instance can stop a socket
     * it does not hold.
     */
    @Bean
    FileTransferControl fileTransferControl(AgentSessionHandler handler) {
        return new WebSocketFileTransfers(handler);
    }
}
