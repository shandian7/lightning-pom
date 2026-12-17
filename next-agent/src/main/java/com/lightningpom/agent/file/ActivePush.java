package com.lightningpom.agent.file;

import com.lightningpom.protocol.FileOpen;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;

/**
 * One transfer in flight. The ack prefix comes from the spool itself, so "what have I got" has one
 * answer rather than a cursor that could drift from the bytes on disk.
 */
record ActivePush(PartialTransfer partial, FileOpen open) {

    static void closeQuietly(ActivePush transfer) {
        if (transfer == null) {
            return;
        }
        try {
            transfer.partial().close();
        } catch (IOException bestEffortFailure) {
            // Already the least important problem of a session that has ended.
            System.getLogger(ActivePush.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
