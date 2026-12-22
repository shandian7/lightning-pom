package com.lightningpom.asset.controlplane.transfer;

/**
 * An upload larger than this deployment allows, said out loud rather than cut off.
 *
 * <p>A separate type exists for one reason: the servlet container has its own limit
 * ({@code spring.servlet.multipart.max-file-size}, wired to the same number in {@code application.yml}) and
 * reports it as {@code MaxUploadSizeExceededException}. Both answers mean the same thing to the person
 * uploading, so both have to arrive as the same HTTP status — which is only possible if the platform's own
 * ceiling is expressible on its own.
 */
public class UploadTooLargeException extends RuntimeException {

    public UploadTooLargeException(String reason) {
        super(reason);
    }
}
