package com.lightningpom.identity.client;

import com.lightningpom.core.script.ScriptTrigger;

/**
 * A freshly minted public door into a script: the row, and the plaintext token.
 *
 * <p>The token exists in this answer and nowhere else. The row keeps only its SHA-256 and an eight-character
 * prefix, so a later read can name the trigger without being able to use it.
 */
public record CreatedTrigger(ScriptTrigger trigger, String token) {}
