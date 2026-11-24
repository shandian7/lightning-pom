package com.lightningpom.agent.file;

import com.lightningpom.protocol.MsgType;

/**
 * Where a file frame goes once the protocol says it must be sent.
 *
 * <p>Both directions answer with frames, and what a reply <em>is</em> belongs to the protocol while how it
 * is <em>sent</em> belongs to the session. Handing the file code this instead of a session object is what
 * lets the state machines be tested without a network, and it keeps the pull server from depending on a
 * push receiver just to get a word for "write this out".
 */
@FunctionalInterface
public interface TransferSink {

    void send(MsgType type, Object body);
}
