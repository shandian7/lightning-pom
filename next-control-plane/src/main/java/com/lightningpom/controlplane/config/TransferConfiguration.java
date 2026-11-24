package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.controlplane.observation.MeteredFilePullGateway;
import com.lightningpom.controlplane.observation.MeteredFilePushGateway;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.controlplane.session.CancelWatch;
import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.controlplane.session.WebSocketFileBrowseGateway;
import com.lightningpom.controlplane.session.WebSocketFileDeleteGateway;
import com.lightningpom.controlplane.session.WebSocketFilePullGateway;
import com.lightningpom.controlplane.session.WebSocketFilePushGateway;
import com.lightningpom.controlplane.session.WebSocketFileTransfers;
import com.lightningpom.controlplane.session.WebSocketFileWriteGateway;
import com.lightningpom.controlplane.transfer.SpoolReleaseBackupStore;
import com.lightningpom.controlplane.transfer.TransferSpool;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.transfer.PullSpoolReconciler;
import com.lightningpom.core.usecase.BrowseAgentFilesUseCase;
import com.lightningpom.core.usecase.CancelTransferUseCase;
import com.lightningpom.core.usecase.ListTransfersUseCase;
import com.lightningpom.core.usecase.PullFileUseCase;
import com.lightningpom.core.usecase.PushFileUseCase;
import com.lightningpom.core.usecase.WriteAgentFileUseCase;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.session.transfer.PartialTransfer;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Moving bytes between an operator and a machine: the two watches that keep a stalled transfer
 * honest, the gateways that drive the socket, the spool that holds what arrived before it verified,
 * and the use cases that open, list and cancel a transfer.
 */
@Configuration(proxyBeanMethods = false)
public class TransferConfiguration {

    @Bean
    CancelWatch cancelWatch(TransferLedger ledger) {
        // Both deliveries wire this, and only cluster needs it: a standalone box drives every transfer it
        // has recorded an instruction for, so the read always finds nothing and costs one tick. Sharing the
        // driver code is worth the idle read — the alternative is two gateway implementations that differ
        // exactly where a cancel is concerned.
        return new CancelWatch(ledger);
    }

    @Bean
    ProgressWatch progressWatch(TransferLedger ledger) {
        // Same reasoning as the watch above, and the same reason for it to exist once: both directions drive
        // transfers, both owe the row the same "these bytes arrived" statement, and the floor they write on
        // must not be a second implementation of the answer to "is this stuck".
        return new ProgressWatch(ledger);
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
     * SQLite file and the deployment directory. The same ground holds an upload long enough to measure it.
     */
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

    /**
     * The ground the rollback backups are kept on.
     *
     * <p>It is the spool that holds them: the spool is already the answer to "where does this control plane
     * keep the bytes it is holding", and a second ground would be a second answer to the same question.
     */
    @Bean
    ReleaseBackupStore releaseBackupStore(TransferSpool spool) {
        return new SpoolReleaseBackupStore(spool);
    }

    /**
     * One directory, two users: the receiving spool and the place an upload lands before it is declared.
     * Splitting them would mean a deployment has to know which of the two a leftover file came from.
     */
    @Bean
    TransferSpool transferSpool(
            @Value("${lightningpom.transfer.spool-directory:}") String spool,
            @Value("${lightningpom.transfer.max-file-bytes:268435456}") long maxFileBytes) {
        if (maxFileBytes <= 0) {
            throw new IllegalArgumentException("lightningpom.transfer.max-file-bytes must be positive");
        }
        return new TransferSpool(spoolDirectory(spool), maxFileBytes);
    }

    private static Path spoolDirectory(String configured) {
        return configured.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-file-spool")
                : Path.of(configured);
    }

    @Bean
    PushFileUseCase pushFileUseCase(
            AgentStore agents,
            FilePushGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours) {
        // The table's keep window is the transfer's own expiry, on purpose: one knob decides how long a
        // partial survives on a customer machine and how long its row stays in the operational table, and a
        // deployment that changes one cannot forget the other.
        return new PushFileUseCase(
                agents, transfers, audit, ledger, unitOfWork, Duration.ofHours(expiryHours), auditGaps);
    }

    /** Read-only browsing of an agent's roots (M15-6); it has its own deadline because no bytes stream. */
    @Bean
    FileBrowseGateway fileBrowseGateway(AgentSessionHandler handler) {
        return new WebSocketFileBrowseGateway(handler);
    }

    @Bean
    BrowseAgentFilesUseCase browseAgentFilesUseCase(AgentStore agents, FileBrowseGateway browse) {
        return new BrowseAgentFilesUseCase(agents, browse);
    }

    @Bean
    FileWriteGateway fileWriteGateway(AgentSessionHandler handler) {
        return new WebSocketFileWriteGateway(handler);
    }

    @Bean
    WriteAgentFileUseCase writeAgentFileUseCase(
            AgentStore agents,
            FileWriteGateway writes,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter gaps) {
        return new WriteAgentFileUseCase(agents, writes, audit, unitOfWork, gaps);
    }

    @Bean
    PullFileUseCase pullFileUseCase(
            AgentStore agents,
            FilePullGateway transfers,
            AuditRecorder audit,
            TransferLedger ledger,
            UnitOfWork unitOfWork,
            TransferSpool spool,
            PullSpoolReconciler reconciler,
            AuditGapCounter auditGaps,
            @Value("${lightningpom.transfer.expiry-hours:4}") long expiryHours) {
        return new PullFileUseCase(
                agents,
                transfers,
                audit,
                ledger,
                unitOfWork,
                spool,
                reconciler,
                Duration.ofHours(expiryHours),
                auditGaps);
    }

    /**
     * The pull half of the orphan question (T162): the spool knows a published file and an expired partial,
     * the ledger knows whose chain the row belongs to, and a pull entry is the only moment this project is
     * willing to look.
     */
    @Bean
    PullSpoolReconciler pullSpoolReconciler(TransferLedger ledger, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new PullSpoolReconciler(ledger, audit, unitOfWork);
    }

    @Bean
    ListTransfersUseCase listTransfersUseCase(TransferLedger ledger) {
        return new ListTransfersUseCase(ledger);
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

    @Bean
    CancelTransferUseCase cancelTransferUseCase(
            AgentStore agents,
            TransferLedger ledger,
            FileTransferControl control,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new CancelTransferUseCase(agents, ledger, control, audit, unitOfWork);
    }
}
