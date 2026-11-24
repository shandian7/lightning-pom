package com.lightningpom.protocol;

/** Which of a build command's two output pipes a log chunk carries. */
public enum BuildLogStream {
    STDOUT,
    STDERR
}
