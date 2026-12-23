package com.lightningpom.pipeline.client;

import java.nio.file.Path;

/**
 * The control plane's own ground for files that are crossing it.
 *
 * <p>The spool belongs to the asset-operations service: a release reads its manifest out of the spool and
 * then hands the same ground back, so the copy does not outlive the request. This port is the pipeline
 * service's way of taking part in that.
 */
public interface TransferSpool {

    /** Where one transfer's file is published before it is read. */
    Path allocateDownload(String transferId);

    /** Takes back one file that has been read. */
    void discard(Path file);
}
