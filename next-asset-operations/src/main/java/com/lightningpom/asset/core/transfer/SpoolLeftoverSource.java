package com.lightningpom.asset.core.transfer;

import java.time.Instant;
import java.util.function.Predicate;

/**
 * The spool's answer to "what is on your disk that nobody is driving" (T162).
 *
 * <p>Implemented by the control plane's spool and asked once per pull entry, because this project does not
 * add a timer. The predicate is the ledger's half of the question: a leftover whose row has already ended is
 * not an orphan, and asking before the expensive digest is what keeps a published file from being re-read on
 * every pull until the age sweep takes it.
 */
public interface SpoolLeftoverSource {

    SpoolLeftovers leftovers(Instant now, Predicate<String> stillInFlight);
}
