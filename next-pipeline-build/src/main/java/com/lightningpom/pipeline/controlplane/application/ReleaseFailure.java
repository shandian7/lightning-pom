package com.lightningpom.pipeline.controlplane.application;

/** A failure with the code the rows will carry; unwinds {@code ship} to the shared failure handler. */
final class ReleaseFailure extends RuntimeException {

    final String code;

    ReleaseFailure(String code, String detail) {
        super(detail);
        this.code = code;
    }
}
