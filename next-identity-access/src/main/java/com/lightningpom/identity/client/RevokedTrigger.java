package com.lightningpom.identity.client;

import java.util.UUID;

/**
 * The answer to closing one public door: which row, and whether this call was the one that closed it.
 *
 * <p>A revoked row stays as the evidence that the door existed; a late delivery that used it answers 401
 * rather than 404, so a closed door cannot be told apart from one that never existed.
 */
public record RevokedTrigger(UUID id, boolean revoked) {}
