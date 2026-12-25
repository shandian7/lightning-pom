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
package com.lightningpom.agent.session;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Decides when a repeatedly failing agent handshake deserves a line in the log.
 *
 * <p>The retry loop in {@link AgentSessionClient} runs with {@code Integer.MAX_VALUE} attempts, so there is
 * no final exception an operator can read: a machine whose control plane is down, or whose {@code --server}
 * points at the wrong port, stays quiet forever while it backs off. This class turns that silence into two
 * bounded sentences: the first after a short run of failures, and one summary per backoff window after that.
 *
 * <p>The endpoint is written into every sentence on purpose. Measured on the shipped jar, a refused
 * connection arrives as {@code ConnectException -> ConnectException -> ClosedChannelException} with a null
 * message at every level, so the exception chain alone cannot tell anybody which host was mis-typed.
 * The failure summary is capped for the same reason the audit detail is: a long chain is not more useful.
 *
 * <p>Purely a decision over counts and durations - no clock, no timer, no thread. The caller supplies the
 * backoff each attempt is about to wait, which makes the throttle exactly as long as the retry loop's own
 * window and keeps the whole shape testable without sleeping.
 */
public final class HandshakeFailureNotice {

    /** Three consecutive failures separate a transient blip from a control plane that is not there. */
    static final int FIRST_REPORT_AFTER = 3;

    private static final int MAX_CAUSE_CHARS = 160;

    private final URI endpoint;
    private final Duration window;
    private final Consumer<String> warning;
    private final Consumer<String> recovered;
    private final StringBuilder causeText = new StringBuilder();

    private int failures;
    private Duration sinceReport = Duration.ZERO;
    private boolean reported;

    public HandshakeFailureNotice(URI endpoint, Duration window, Consumer<String> warning, Consumer<String> recovered) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.window = Objects.requireNonNull(window, "window");
        this.warning = Objects.requireNonNull(warning, "warning");
        this.recovered = Objects.requireNonNull(recovered, "recovered");
    }

    /** One failed attempt, with the backoff this attempt is about to wait. */
    public void failed(Throwable cause, Duration backoff) {
        failures++;
        sinceReport = sinceReport.plus(backoff);
        boolean first = failures == FIRST_REPORT_AFTER;
        boolean windowElapsed =
                failures > FIRST_REPORT_AFTER && !sinceReport.minus(window).isNegative();
        if (first || windowElapsed) {
            say(
                    warning,
                    "cannot open agent session at " + endpoint + " after " + failures
                            + " failed attempts; last failure: " + describe(cause) + "; still retrying (next wait "
                            + backoff.toMillis() + " ms)");
            sinceReport = Duration.ZERO;
            reported = true;
        }
    }

    /** The session was acknowledged: reset the run and say so once, if anything had been reported. */
    public void succeeded() {
        if (reported) {
            say(recovered, "agent session at " + endpoint + " opened after " + failures + " failed attempts");
        }
        failures = 0;
        sinceReport = Duration.ZERO;
        reported = false;
    }

    /**
     * A notice is a log line, so a sink that throws must not decide the session's fate: from the retry loop
     * it would read as a transport failure and re-dial an acknowledged session, and from the recovery path it
     * would hand the caller an exception for a session that is live.
     */
    private static void say(Consumer<String> sink, String message) {
        try {
            sink.accept(message);
        } catch (RuntimeException brokenSink) {
            // swallow: nothing to report to - the sink is the reporting channel.

            System.getLogger(HandshakeFailureNotice.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", brokenSink);
        }
    }

    private String describe(Throwable cause) {
        causeText.setLength(0);
        Throwable current = cause;
        while (current != null && causeText.length() < MAX_CAUSE_CHARS) {
            if (causeText.length() > 0) {
                causeText.append(" <- ");
            }
            causeText.append(current.getClass().getSimpleName());
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                causeText.append(": ").append(message);
            }
            current = current.getCause();
        }
        if (causeText.length() == 0) {
            return "no detail from the transport";
        }
        return causeText.length() <= MAX_CAUSE_CHARS ? causeText.toString() : causeText.substring(0, MAX_CAUSE_CHARS);
    }
}
