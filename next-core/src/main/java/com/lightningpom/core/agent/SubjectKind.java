package com.lightningpom.core.agent;

/**
 * Which kind of machine a roster row is. Both kinds enroll with a code, sign the session handshake with an
 * Ed25519 key and live in the same table, because identity is one mechanism; they part ways at the frames -
 * an AGENT is dispatchable, a RUNNER takes build sessions and answers nothing else (roadmap M7-2).
 */
public enum SubjectKind {
    AGENT,
    RUNNER
}
